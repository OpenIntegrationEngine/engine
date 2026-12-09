// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.server.queue;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Lock;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.mirth.connect.donkey.model.event.Event;
import com.mirth.connect.donkey.model.event.MessageEventType;
import com.mirth.connect.donkey.model.message.ConnectorMessage;
import com.mirth.connect.donkey.model.message.Status;
import com.mirth.connect.donkey.server.data.DonkeyDao;
import com.mirth.connect.donkey.server.data.DonkeyDaoFactory;
import com.mirth.connect.donkey.server.event.EventDispatcher;
import com.mirth.connect.donkey.server.event.MessageEvent;
import com.mirth.connect.donkey.test.util.TestDispatcherProperties;
import com.mirth.connect.donkey.util.MessageMaps;
import com.mirth.connect.donkey.util.Serializer;

/**
 * Runs a real {@link DestinationQueue} and {@link ConnectorMessageQueueDataSource} over a fake DAO
 * whose "table" is the set of QUEUED connector messages. Like the engine does, tests remove a
 * message from the table before releasing it as finished.
 */
public class DestinationQueueTest {

    private static final String CHANNEL_ID = "channel";
    private static final String SERVER_ID = "server";
    private static final int META_DATA_ID = 2;
    private static final String GROUP_BY = "group";
    private static final long TIMEOUT_SECONDS = 30;

    private final NavigableMap<Long, ConnectorMessage> table = new ConcurrentSkipListMap<Long, ConnectorMessage>();
    private final Map<Long, String> groups = new ConcurrentHashMap<Long, String>();
    private final List<MessageEvent> events = new CopyOnWriteArrayList<MessageEvent>();
    private final List<ExecutorService> executors = new ArrayList<ExecutorService>();
    private final AtomicInteger countReads = new AtomicInteger();
    private final AtomicInteger pageReads = new AtomicInteger();
    private volatile boolean pagesHidden;

    private DonkeyDaoFactory daoFactory;
    private EventDispatcher dispatcher;
    private MessageMaps messageMaps;

    @Before
    public void setUp() {
        DonkeyDao dao = mock(DonkeyDao.class);
        when(dao.getConnectorMessageCount(anyString(), anyString(), anyInt(), any(Status.class))).thenAnswer(invocation -> {
            countReads.incrementAndGet();
            return table.size();
        });
        when(dao.getConnectorMessages(anyString(), anyString(), anyInt(), any(Status.class), anyInt(), anyInt(), nullable(Long.class), nullable(Long.class))).thenAnswer(invocation -> page(invocation.<Integer> getArgument(4), invocation.<Integer> getArgument(5), invocation.<Long> getArgument(6), invocation.<Long> getArgument(7)));
        when(dao.getConnectorMessageMaxMessageId(anyString(), anyString(), anyInt(), any(Status.class))).thenAnswer(invocation -> table.isEmpty() ? 0L : table.lastKey());

        daoFactory = mock(DonkeyDaoFactory.class);
        when(daoFactory.getDao()).thenReturn(dao);

        dispatcher = mock(EventDispatcher.class);
        doAnswer(invocation -> {
            events.add((MessageEvent) invocation.<Event> getArgument(0));
            return null;
        }).when(dispatcher).dispatchEvent(any(Event.class));

        messageMaps = mock(MessageMaps.class);
        when(messageMaps.get(eq(GROUP_BY), any(ConnectorMessage.class))).thenAnswer(invocation -> groups.get(invocation.<ConnectorMessage> getArgument(1).getMessageId()));
    }

    @After
    public void tearDown() {
        for (ExecutorService executor : executors) {
            executor.shutdownNow();
        }
    }

    /** Honours offset, limit and the inclusive min/max id range like the SQL in default.xml. */
    private List<ConnectorMessage> page(int offset, int limit, Long min, Long max) {
        pageReads.incrementAndGet();
        List<ConnectorMessage> result = new ArrayList<ConnectorMessage>();
        if (pagesHidden) {
            return result;
        }

        boolean withRange = min != null && max != null;
        int skipped = 0;
        for (ConnectorMessage connectorMessage : table.values()) {
            long id = connectorMessage.getMessageId();
            if (withRange && (id < min || id > max)) {
                continue;
            }
            if (skipped++ < offset) {
                continue;
            }
            if (result.size() >= limit) {
                break;
            }
            result.add(connectorMessage);
        }
        return result;
    }

    private ConnectorMessage addMessage(long messageId) {
        ConnectorMessage connectorMessage = new ConnectorMessage(CHANNEL_ID, "channel name", messageId, META_DATA_ID, SERVER_ID, Calendar.getInstance(), Status.QUEUED);
        table.put(messageId, connectorMessage);
        return connectorMessage;
    }

    private void addMessages(long... messageIds) {
        for (long messageId : messageIds) {
            addMessage(messageId);
        }
    }

    private void addMessage(long messageId, String group) {
        addMessage(messageId);
        groups.put(messageId, group);
    }

    private DestinationQueue newQueue(String groupBy, int threadCount, boolean rotate) {
        return newQueue(groupBy, threadCount, rotate, true);
    }

    private DestinationQueue newQueue(String groupBy, int threadCount, boolean rotate, boolean regenerateTemplate) {
        DestinationQueue queue = new DestinationQueue(groupBy, threadCount, regenerateTemplate, mock(Serializer.class), messageMaps);
        queue.eventDispatcher = dispatcher;
        queue.setRotate(rotate);
        queue.setDataSource(new ConnectorMessageQueueDataSource(CHANNEL_ID, SERVER_ID, META_DATA_ID, Status.QUEUED, rotate, daoFactory));
        return queue;
    }

    private DestinationQueue newQueue() {
        return newQueue(null, 1, false);
    }

    private ExecutorService newExecutor() {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        executors.add(executor);
        return executor;
    }

    private static <T> T on(ExecutorService executor, Callable<T> task) throws Exception {
        return executor.submit(task).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    private void finish(DestinationQueue queue, ConnectorMessage connectorMessage) {
        table.remove(connectorMessage.getMessageId());
        queue.release(connectorMessage, true);
    }

    private static Long idOf(ConnectorMessage connectorMessage) {
        return connectorMessage == null ? null : connectorMessage.getMessageId();
    }

    private static List<Long> drain(ExecutorService executor, DestinationQueue queue) throws Exception {
        return on(executor, () -> {
            List<Long> acquired = new ArrayList<Long>();
            ConnectorMessage connectorMessage;
            while ((connectorMessage = queue.acquire()) != null) {
                acquired.add(connectorMessage.getMessageId());
            }
            return acquired;
        });
    }

    private static void assertQueuedEvent(MessageEvent event, long count) {
        assertEquals(CHANNEL_ID, event.getChannelId());
        assertEquals(Integer.valueOf(META_DATA_ID), event.getMetaDataId());
        assertEquals(MessageEventType.QUEUED, event.getType());
        assertEquals(Long.valueOf(count), event.getCount());
        assertTrue(event.isStatUpdate());
    }

    @Test
    public void acquireReturnsMessagesInTheOrderOfTheDaoPage() {
        addMessages(1, 2, 3);
        DestinationQueue queue = newQueue();

        assertEquals(Long.valueOf(1), idOf(queue.acquire()));
        assertEquals(Long.valueOf(2), idOf(queue.acquire()));
        assertEquals(Long.valueOf(3), idOf(queue.acquire()));
    }

    @Test
    public void acquireReturnsNullWithoutReadingTheDaoOnceEveryQueuedMessageIsCheckedOut() {
        addMessages(1, 2);
        DestinationQueue queue = newQueue();
        queue.acquire();
        queue.acquire();
        int pageReadsBefore = pageReads.get();

        assertNull(queue.acquire());
        assertEquals(pageReadsBefore, pageReads.get());
        assertEquals(2, queue.size());
    }

    @Test
    public void acquireReturnsNullForAnEmptyQueue() {
        DestinationQueue queue = newQueue();

        assertNull(queue.acquire());
    }

    @Test
    public void acquireNeverReturnsACheckedOutMessageAfterTheQueueIsInvalidated() {
        addMessages(1, 2);
        DestinationQueue queue = newQueue();
        assertEquals(Long.valueOf(1), idOf(queue.acquire()));

        queue.invalidate(false, false);

        assertEquals(Long.valueOf(2), idOf(queue.acquire()));
        assertNull(queue.acquire());
    }

    @Test(timeout = 60000)
    public void acquireGivesUpAfterOneRefillWhenTheRefilledPageHoldsOnlyCheckedOutMessages() {
        addMessages(1, 2, 3);
        DestinationQueue queue = newQueue();
        queue.setBufferCapacity(2);
        queue.acquire();
        queue.acquire();
        assertEquals(1, pageReads.get());

        assertNull(queue.acquire());
        assertEquals(2, pageReads.get());
    }

    @Test(timeout = 60000)
    public void acquireReturnsNullWhenTheCountIsPositiveButTheDaoPageIsEmpty() {
        addMessages(1, 2);
        pagesHidden = true;
        DestinationQueue queue = newQueue();

        assertNull(queue.acquire());
    }

    @Test
    public void addWhileTheQueueIsRotatedCountsTheMessageButBuffersItOnlyForTheNextCycle() {
        addMessages(1, 2, 3);
        DestinationQueue queue = newQueue(null, 1, true);
        queue.release(queue.acquire(), false);
        ConnectorMessage added = addMessage(4);

        queue.add(added);

        assertFalse(queue.contains(added));
        assertEquals(4, queue.size());
        MessageEvent event = events.get(events.size() - 1);
        assertEquals(Long.valueOf(4), event.getCount());
        assertFalse(event.isStatUpdate());
        List<Long> acquired = new ArrayList<Long>();
        for (int i = 0; i < 4; i++) {
            acquired.add(idOf(queue.acquire()));
        }
        assertEquals(Arrays.asList(2L, 3L, 1L, 4L), acquired);
    }

    @Test
    public void releaseFinishedDecrementsTheSizeAndDispatchesTheNewQueuedCount() {
        addMessages(1, 2, 3);
        DestinationQueue queue = newQueue();
        ConnectorMessage first = queue.acquire();

        finish(queue, first);

        assertEquals(2, queue.size());
        assertEquals(1, events.size());
        assertQueuedEvent(events.get(0), 2);
    }

    @Test
    public void releaseFinishedRemovesTheMessageFromCheckedOutAndNeverHandsItOutAgain() {
        addMessages(1, 2);
        DestinationQueue queue = newQueue();
        ConnectorMessage first = queue.acquire();
        assertTrue(queue.isCheckedOut(1L));

        finish(queue, first);

        assertFalse(queue.isCheckedOut(1L));
        assertEquals(Long.valueOf(2), idOf(queue.acquire()));
        assertNull(queue.acquire());
    }

    @Test
    public void releaseFinishedDropsACheckedOutMessageThatWasRefilledIntoTheBuffer() {
        addMessages(1, 2);
        DestinationQueue queue = newQueue();
        ConnectorMessage first = queue.acquire();
        queue.invalidate(false, false);
        queue.fillBuffer();
        assertTrue(queue.contains(first));

        finish(queue, first);

        assertFalse(queue.contains(first));
        assertEquals(Long.valueOf(2), idOf(queue.acquire()));
        assertNull(queue.acquire());
    }

    @Test
    public void releaseUnfinishedKeepsTheSizeAndDispatchesNoEvent() {
        addMessages(1, 2, 3);
        DestinationQueue queue = newQueue(null, 1, true);
        ConnectorMessage first = queue.acquire();

        queue.release(first, false);

        assertEquals(3, queue.size());
        assertTrue(events.isEmpty());
        assertFalse(queue.isCheckedOut(1L));
    }

    @Test
    public void releaseUnfinishedMessageIsAcquiredAgainOnlyAfterTheNewerMessagesOfTheCycle() {
        addMessages(1, 2, 3, 4);
        DestinationQueue queue = newQueue(null, 1, true);
        queue.setBufferCapacity(2);
        ConnectorMessage first = queue.acquire();
        assertEquals(Long.valueOf(1), idOf(first));

        queue.release(first, false);

        List<Long> acquired = new ArrayList<Long>();
        for (int i = 0; i < 4; i++) {
            acquired.add(idOf(queue.acquire()));
        }
        assertEquals(Arrays.asList(2L, 3L, 4L, 1L), acquired);
    }

    @Test
    public void releaseWithAnUnknownSizeDoesNotDecrementButStillClearsCheckedOutAndDispatchesTheRecount() {
        addMessages(1, 2, 3);
        DestinationQueue queue = newQueue();
        ConnectorMessage first = queue.acquire();
        queue.invalidate(false, false);

        finish(queue, first);

        assertEquals(2, queue.size());
        assertFalse(queue.isCheckedOut(1L));
        assertEquals(1, events.size());
        assertQueuedEvent(events.get(0), 2);
    }

    @Test
    public void releaseOfNullDispatchesNoEvent() {
        addMessages(1);
        DestinationQueue queue = newQueue();

        queue.release(null, true);

        assertTrue(events.isEmpty());
    }

    @Test
    public void aDeletedMessageThatIsNotCheckedOutIsDroppedFromTheBufferAndTheSizeIsRecounted() {
        addMessages(1, 2, 3);
        DestinationQueue queue = newQueue();
        queue.acquire();
        ConnectorMessage second = table.get(2L);
        assertTrue(queue.contains(second));
        table.remove(2L);
        queue.markAsDeleted(2L);

        assertFalse(queue.isCheckedOut(2L));

        assertFalse(queue.contains(second));
        assertEquals(2, queue.size());
        assertEquals(Long.valueOf(3), idOf(queue.acquire()));
    }

    @Test
    public void aDeletedMessageIsStillCheckedOutWhileAThreadHoldsIt() {
        addMessages(1, 2);
        DestinationQueue queue = newQueue();
        queue.acquire();
        queue.markAsDeleted(1L);

        assertTrue(queue.isCheckedOut(1L));
    }

    @Test
    public void releaseIfDeletedReleasesADeletedMessageAsFinished() {
        addMessages(1, 2, 3);
        DestinationQueue queue = newQueue();
        ConnectorMessage first = queue.acquire();
        table.remove(1L);
        queue.markAsDeleted(1L);

        assertTrue(queue.releaseIfDeleted(first));

        assertEquals(2, queue.size());
        assertEquals(1, events.size());
        assertQueuedEvent(events.get(0), 2);
        assertFalse(queue.isCheckedOut(1L));
    }

    @Test
    public void releaseIfDeletedLeavesAMessageThatWasNotMarkedDeletedCheckedOut() {
        addMessages(1, 2, 3);
        DestinationQueue queue = newQueue();
        ConnectorMessage first = queue.acquire();
        queue.markAsDeleted(2L);

        assertFalse(queue.releaseIfDeleted(first));

        assertTrue(queue.isCheckedOut(1L));
        assertEquals(3, queue.size());
        assertTrue(events.isEmpty());
    }

    @Test
    public void statusUpdateLockIsSharedBetweenThreadsButBlocksTheInvalidationLock() throws Exception {
        DestinationQueue queue = newQueue();
        ExecutorService other = newExecutor();
        Lock readLock = queue.getStatusUpdateLock();
        readLock.lock();
        try {
            assertFalse(on(other, () -> queue.getInvalidationLock().tryLock()));
            assertTrue(on(other, () -> {
                Lock otherReadLock = queue.getStatusUpdateLock();
                boolean locked = otherReadLock.tryLock();
                if (locked) {
                    otherReadLock.unlock();
                }
                return locked;
            }));
        } finally {
            readLock.unlock();
        }

        assertTrue(on(other, () -> queue.getInvalidationLock().tryLock()));
    }

    @Test
    public void invalidateWithoutResetKeepsCheckedOutMessagesAndInvalidateWithResetForgetsThem() {
        addMessages(1, 2);
        DestinationQueue queue = newQueue();
        queue.acquire();

        queue.invalidate(false, false);
        assertTrue(queue.isCheckedOut(1L));

        queue.invalidate(false, true);
        assertFalse(queue.isCheckedOut(1L));
        assertEquals(Long.valueOf(1), idOf(queue.acquire()));
    }

    @Test
    public void invalidateWithResetForgetsDeletedMarks() {
        addMessages(1, 2);
        DestinationQueue queue = newQueue();
        queue.markAsDeleted(2L);
        queue.invalidate(false, true);
        int countsBefore = countReads.get();

        assertFalse(queue.isCheckedOut(2L));

        assertEquals(countsBefore, countReads.get());
    }

    @Test
    public void invalidateWithResetClearsTheRotateThreadMapAndWithoutResetKeepsIt() {
        DestinationQueue queue = newQueue(null, 1, true);
        queue.registerThreadId();
        Map<Long, Boolean> rotateThreadMap = queue.getDataSource().getRotateThreadMap();
        assertEquals(Collections.singleton(Thread.currentThread().getId()), rotateThreadMap.keySet());

        queue.invalidate(false, false);
        assertEquals(1, rotateThreadMap.size());

        queue.invalidate(false, true);
        assertTrue(rotateThreadMap.isEmpty());
    }

    @Test
    public void hasBeenRotatedFlagsEachRegisteredThreadOnceWhenTheQueueWraps() throws Exception {
        addMessages(1, 2);
        DestinationQueue queue = newQueue(null, 1, true);
        ExecutorService first = newExecutor();
        ExecutorService second = newExecutor();
        on(first, () -> {
            queue.registerThreadId();
            return null;
        });
        on(second, () -> {
            queue.registerThreadId();
            return null;
        });
        ConnectorMessage one = on(first, queue::acquire);
        queue.release(one, false);
        assertEquals(Long.valueOf(2), idOf(on(first, queue::acquire)));
        assertFalse(on(first, queue::hasBeenRotated));
        assertFalse(on(second, queue::hasBeenRotated));

        assertEquals(Long.valueOf(1), idOf(on(first, queue::acquire)));

        assertTrue(on(first, queue::hasBeenRotated));
        assertFalse(on(first, queue::hasBeenRotated));
        assertTrue(on(second, queue::hasBeenRotated));
        assertFalse(on(second, queue::hasBeenRotated));
    }

    @Test
    public void hasBeenRotatedIsFalseWhenRotationIsOff() {
        DestinationQueue queue = newQueue();
        queue.registerThreadId();

        assertFalse(queue.hasBeenRotated());
    }

    @Test
    public void messagesWithTheSameGroupValueAlwaysGoToTheSameThread() throws Exception {
        addMessage(1, "beta");
        addMessage(2, "alpha");
        addMessage(3, "beta");
        addMessage(4, "alpha");
        DestinationQueue queue = newQueue(GROUP_BY, 2, false);
        ExecutorService first = newExecutor();
        ExecutorService second = newExecutor();
        on(first, () -> {
            queue.registerThreadId();
            return null;
        });
        on(second, () -> {
            queue.registerThreadId();
            return null;
        });

        assertEquals(Arrays.asList(1L, 3L), drain(first, queue));
        assertEquals(Arrays.asList(2L, 4L), drain(second, queue));
    }

    @Test
    public void aThreadGetsNullWhileTheBufferHoldsOnlyOtherThreadsMessages() throws Exception {
        addMessage(1, "only");
        addMessage(3, "only");
        DestinationQueue queue = newQueue(GROUP_BY, 2, false);
        ExecutorService first = newExecutor();
        ExecutorService second = newExecutor();
        on(first, () -> {
            queue.registerThreadId();
            return null;
        });
        on(second, () -> {
            queue.registerThreadId();
            return null;
        });

        assertNull(on(second, queue::acquire));

        assertEquals(2, queue.getBufferSize());
        assertEquals(1, pageReads.get());
        assertEquals(Arrays.asList(1L, 3L), drain(first, queue));
    }

    @Test
    public void aThreadSkipsOtherThreadsMessagesAheadOfItsOwn() throws Exception {
        addMessage(1, "first");
        addMessage(2, "second");
        DestinationQueue queue = newQueue(GROUP_BY, 2, false);
        ExecutorService first = newExecutor();
        ExecutorService second = newExecutor();
        on(first, () -> {
            queue.registerThreadId();
            return null;
        });
        on(second, () -> {
            queue.registerThreadId();
            return null;
        });

        assertEquals(Long.valueOf(2), idOf(on(second, queue::acquire)));
        assertEquals(Long.valueOf(1), idOf(on(first, queue::acquire)));
    }

    @Test
    public void groupValuesBeyondTheThreadCountStayOnOneThreadAndEveryMessageIsHandedOutOnce() throws Exception {
        addMessage(1, "a");
        addMessage(2, "b");
        for (long id = 3; id <= 8; id++) {
            addMessage(id, "c");
        }
        DestinationQueue queue = newQueue(GROUP_BY, 2, false);
        ExecutorService first = newExecutor();
        ExecutorService second = newExecutor();
        on(first, () -> {
            queue.registerThreadId();
            return null;
        });
        on(second, () -> {
            queue.registerThreadId();
            return null;
        });

        List<Long> firstThread = drain(first, queue);
        List<Long> secondThread = drain(second, queue);

        List<Long> allC = Arrays.asList(3L, 4L, 5L, 6L, 7L, 8L);
        assertTrue(firstThread.contains(1L));
        assertTrue(secondThread.contains(2L));
        assertTrue(firstThread.containsAll(allC) || secondThread.containsAll(allC));
        List<Long> all = new ArrayList<Long>(firstThread);
        all.addAll(secondThread);
        Collections.sort(all);
        assertEquals(Arrays.asList(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L), all);
    }

    @Test
    public void withRegenerateTemplateOffTheBucketComesFromTheSentThreadAssignmentVariable() throws Exception {
        doReturn("deployed").when(messageMaps).get(eq(GROUP_BY), any(ConnectorMessage.class));
        when(messageMaps.get(eq("sent"), any(ConnectorMessage.class))).thenAnswer(invocation -> groups.get(invocation.<ConnectorMessage> getArgument(1).getMessageId()));
        TestDispatcherProperties sentProperties = new TestDispatcherProperties();
        sentProperties.getDestinationConnectorProperties().setThreadAssignmentVariable("sent");
        addMessage(1, "a");
        addMessage(2, "b");
        table.get(1L).setSentProperties(sentProperties);
        table.get(2L).setSentProperties(sentProperties);
        DestinationQueue queue = newQueue(GROUP_BY, 2, false, false);
        ExecutorService first = newExecutor();
        ExecutorService second = newExecutor();
        on(first, () -> {
            queue.registerThreadId();
            return null;
        });
        on(second, () -> {
            queue.registerThreadId();
            return null;
        });

        assertEquals(Arrays.asList(1L), drain(first, queue));
        assertEquals(Arrays.asList(2L), drain(second, queue));
    }

    @Test
    public void withRegenerateTemplateOnTheBucketIsWorkedOutAgainOnEveryAcquire() throws Exception {
        addMessage(1, "a");
        addMessage(2, "b");
        DestinationQueue queue = newQueue(GROUP_BY, 2, false);
        ExecutorService first = newExecutor();
        ExecutorService second = newExecutor();
        on(first, () -> {
            queue.registerThreadId();
            return null;
        });
        on(second, () -> {
            queue.registerThreadId();
            return null;
        });
        assertEquals(Long.valueOf(2), idOf(on(second, queue::acquire)));

        groups.put(1L, "b");

        assertEquals(Long.valueOf(1), idOf(on(second, queue::acquire)));
    }

    @Test
    public void aBlankGroupByUsesOneBucketWhateverTheThreadCount() throws Exception {
        addMessages(1, 2);
        DestinationQueue queue = newQueue("  ", 4, false);
        ExecutorService first = newExecutor();
        ExecutorService second = newExecutor();

        assertEquals(Long.valueOf(1), idOf(on(first, queue::acquire)));
        assertEquals(Long.valueOf(2), idOf(on(second, queue::acquire)));
        verifyNoInteractions(messageMaps);
    }

    @Test
    public void aSingleThreadUsesOneBucketEvenWithAGroupBy() throws Exception {
        addMessage(1, "a");
        addMessage(2, "b");
        DestinationQueue queue = newQueue(GROUP_BY, 1, false);
        ExecutorService first = newExecutor();
        ExecutorService second = newExecutor();

        assertEquals(Long.valueOf(1), idOf(on(first, queue::acquire)));
        assertEquals(Long.valueOf(2), idOf(on(second, queue::acquire)));
        verifyNoInteractions(messageMaps);
    }

    @Test
    public void concurrentAcquiresHandOutEveryMessageExactlyOnce() throws Exception {
        int messageCount = 100;
        int threadCount = 4;
        for (long id = 1; id <= messageCount; id++) {
            addMessage(id);
        }
        DestinationQueue queue = newQueue();
        queue.setBufferCapacity(10);
        ExecutorService pool = Executors.newFixedThreadPool(threadCount);
        executors.add(pool);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<List<Long>>> futures = new ArrayList<Future<List<Long>>>();
        for (int i = 0; i < threadCount; i++) {
            futures.add(pool.submit(() -> {
                assertTrue(start.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
                List<Long> mine = new ArrayList<Long>();
                ConnectorMessage connectorMessage;
                while ((connectorMessage = queue.acquire()) != null) {
                    mine.add(connectorMessage.getMessageId());
                    finish(queue, connectorMessage);
                }
                return mine;
            }));
        }
        start.countDown();

        List<Long> all = new ArrayList<Long>();
        for (Future<List<Long>> future : futures) {
            all.addAll(future.get(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        }

        List<Long> expected = new ArrayList<Long>();
        for (long id = 1; id <= messageCount; id++) {
            expected.add(id);
        }
        Collections.sort(all);
        assertEquals(expected, all);
        assertEquals(0, queue.size());
        assertTrue(table.isEmpty());
    }
}
