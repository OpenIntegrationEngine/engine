// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.server.queue;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

import com.mirth.connect.donkey.model.event.Event;
import com.mirth.connect.donkey.model.event.MessageEventType;
import com.mirth.connect.donkey.model.message.ConnectorMessage;
import com.mirth.connect.donkey.model.message.Status;
import com.mirth.connect.donkey.server.data.DonkeyDao;
import com.mirth.connect.donkey.server.data.DonkeyDaoFactory;
import com.mirth.connect.donkey.server.event.EventDispatcher;
import com.mirth.connect.donkey.server.event.MessageEvent;

/**
 * Covers SourceQueue and the buffer/size bookkeeping it inherits from ConnectorMessageQueue. The
 * "table" stands in for the queued rows of the connector message table: the engine changes a
 * message's status after it is processed, so tests remove rows themselves to model that.
 */
public class SourceQueueTest {

    private static final String CHANNEL_ID = "source-queue-test-channel";
    private static final String SERVER_ID = "source-queue-test-server";
    private static final int META_DATA_ID = 0;
    private static final long GENEROUS_TIMEOUT_SECONDS = 30;

    private static class Table {
        private final TreeMap<Long, ConnectorMessage> rows = new TreeMap<Long, ConnectorMessage>();
        final AtomicInteger countReads = new AtomicInteger();
        final AtomicInteger pageReads = new AtomicInteger();
        volatile boolean hidePages = false;

        synchronized ConnectorMessage put(long messageId) {
            ConnectorMessage message = new ConnectorMessage(CHANNEL_ID, "channel", messageId, META_DATA_ID, SERVER_ID, Calendar.getInstance(), Status.QUEUED);
            rows.put(messageId, message);
            return message;
        }

        synchronized void remove(ConnectorMessage message) {
            rows.remove(message.getMessageId());
        }

        synchronized int count() {
            countReads.incrementAndGet();
            return rows.size();
        }

        synchronized List<ConnectorMessage> page(int offset, int limit) {
            pageReads.incrementAndGet();
            List<ConnectorMessage> page = new ArrayList<ConnectorMessage>();
            if (hidePages) {
                return page;
            }
            int index = 0;
            for (ConnectorMessage message : rows.values()) {
                if (index++ >= offset && page.size() < limit) {
                    page.add(message);
                }
            }
            return page;
        }
    }

    private Table table;
    private DonkeyDao dao;
    private EventDispatcher dispatcher;
    private SourceQueue queue;
    private ExecutorService executor;

    @Before
    public void setUp() {
        table = new Table();

        dao = mock(DonkeyDao.class);
        when(dao.getConnectorMessageCount(anyString(), anyString(), anyInt(), any(Status.class))).thenAnswer(invocation -> table.count());
        when(dao.getConnectorMessages(anyString(), anyString(), anyInt(), any(Status.class), anyInt(), anyInt(), any(), any())).thenAnswer(invocation -> table.page(invocation.getArgument(4), invocation.getArgument(5)));

        DonkeyDaoFactory daoFactory = mock(DonkeyDaoFactory.class);
        when(daoFactory.getDao()).thenReturn(dao);

        dispatcher = mock(EventDispatcher.class);

        queue = new SourceQueue();
        queue.eventDispatcher = dispatcher;
        queue.setDataSource(new ConnectorMessageQueueDataSource(CHANNEL_ID, SERVER_ID, META_DATA_ID, Status.QUEUED, false, daoFactory));
    }

    @After
    public void tearDown() {
        if (executor != null) {
            executor.shutdownNow();
        }
    }

    private List<MessageEvent> dispatchedEvents() {
        ArgumentCaptor<Event> captor = ArgumentCaptor.forClass(Event.class);
        verify(dispatcher, atLeast(0)).dispatchEvent(captor.capture());
        List<MessageEvent> events = new ArrayList<MessageEvent>();
        for (Event event : captor.getAllValues()) {
            events.add((MessageEvent) event);
        }
        return events;
    }

    private MessageEvent onlyEvent() {
        List<MessageEvent> events = dispatchedEvents();
        assertEquals(1, events.size());
        return events.get(0);
    }

    private void assertQueuedEvent(MessageEvent event, long count, boolean statUpdate) {
        assertEquals(CHANNEL_ID, event.getChannelId());
        assertEquals(Integer.valueOf(META_DATA_ID), event.getMetaDataId());
        assertEquals(MessageEventType.QUEUED, event.getType());
        assertEquals(Long.valueOf(count), event.getCount());
        assertEquals(statUpdate, event.isStatUpdate());
    }

    private void awaitTrue(AtomicBoolean flag) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(GENEROUS_TIMEOUT_SECONDS);
        while (!flag.get()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("timed out waiting for the poller to start waiting");
            }
            Thread.onSpinWait();
        }
    }

    private Future<ConnectorMessage> pollInBackground(final long timeoutSeconds) {
        executor = Executors.newSingleThreadExecutor();
        return executor.submit(new Callable<ConnectorMessage>() {
            @Override
            public ConnectorMessage call() throws Exception {
                return queue.poll(timeoutSeconds, TimeUnit.SECONDS);
            }
        });
    }

    @Test
    public void pollReturnsMessagesInTheOrderTheDaoReturnsThem() {
        ConnectorMessage first = table.put(10);
        ConnectorMessage second = table.put(20);
        ConnectorMessage third = table.put(30);

        assertSame(first, queue.poll());
        assertSame(second, queue.poll());
        assertSame(third, queue.poll());
        assertNull(queue.poll());
    }

    @Test
    public void sizeIsZeroWithoutADataSource() {
        SourceQueue noDataSource = new SourceQueue();

        assertEquals(0, noDataSource.size());
    }

    @Test
    public void sizeIsCountedOnceFromTheDaoThenTracked() {
        table.put(1);
        table.put(2);
        table.put(3);

        assertEquals(3, queue.size());
        assertEquals(3, queue.size());
        queue.poll();
        assertEquals(2, queue.size());

        assertEquals(1, table.countReads.get());
    }

    @Test
    public void addToASyncedQueueBuffersTheMessageWithoutReadingFromTheDao() {
        queue.fillBuffer();
        assertEquals(1, table.pageReads.get());

        ConnectorMessage added = table.put(1);
        queue.add(added);

        assertEquals(1, table.pageReads.get());
        assertEquals(1, table.countReads.get());
        assertEquals(1, queue.getBufferSize());
        assertEquals(1, queue.size());
        assertQueuedEvent(onlyEvent(), 1, false);
        assertSame(added, queue.poll());
    }

    @Test
    public void addAfterInvalidateRefillsFromTheDaoInsteadOfJumpingTheLine() {
        ConnectorMessage first = table.put(1);
        ConnectorMessage second = table.put(2);
        queue.fillBuffer();

        queue.invalidate(false, false);
        ConnectorMessage added = table.put(3);
        queue.add(added);

        assertEquals(3, queue.getBufferSize());
        assertEquals(3, queue.size());
        assertSame(first, queue.poll());
        assertSame(second, queue.poll());
        assertSame(added, queue.poll());
    }

    @Test
    public void addAfterInvalidateIncrementsSizeOnlyWhenItWasAlreadyRecounted() {
        table.put(1);
        table.put(2);
        queue.invalidate(false, false);
        assertEquals(2, queue.size());
        assertEquals(1, table.countReads.get());

        queue.add(table.put(3));

        assertEquals(3, queue.size());
        assertEquals(1, table.countReads.get());
        assertEquals(3, queue.getBufferSize());
    }

    @Test
    public void addPastBufferCapacityIsCountedButNotBufferedAndLaterFillPicksItUp() {
        queue.setBufferCapacity(2);
        queue.fillBuffer();
        ConnectorMessage first = table.put(1);
        queue.add(first);
        ConnectorMessage second = table.put(2);
        queue.add(second);
        ConnectorMessage overflow = table.put(3);
        queue.add(overflow);

        assertEquals(2, queue.getBufferSize());
        assertEquals(3, queue.size());

        assertSame(first, queue.poll());
        table.remove(first);
        queue.finish(first);
        assertSame(second, queue.poll());
        table.remove(second);
        queue.finish(second);
        assertEquals(1, queue.size());
        assertEquals(0, queue.getBufferSize());

        assertSame(overflow, queue.poll());
    }

    @Test
    public void afterAnOverflowNewMessagesAreNotBufferedUntilAFillCatchesUp() {
        queue.setBufferCapacity(2);
        queue.fillBuffer();
        ConnectorMessage first = table.put(1);
        queue.add(first);
        ConnectorMessage second = table.put(2);
        queue.add(second);
        ConnectorMessage overflow = table.put(3);
        queue.add(overflow);
        for (ConnectorMessage processed : new ConnectorMessage[] { first, second }) {
            assertSame(processed, queue.poll());
            table.remove(processed);
            queue.finish(processed);
        }

        ConnectorMessage later = table.put(4);
        queue.add(later);
        assertEquals(0, queue.getBufferSize());
        assertSame(overflow, queue.poll());

        table.remove(overflow);
        queue.finish(overflow);
        ConnectorMessage afterCatchUp = table.put(5);
        queue.add(afterCatchUp);
        assertEquals(2, queue.getBufferSize());
        assertSame(later, queue.poll());
    }

    @Test
    public void shrinkingTheBufferCapacityClearsTheBuffer() {
        table.put(1);
        table.put(2);
        queue.fillBuffer();
        assertEquals(2, queue.getBufferSize());

        queue.setBufferCapacity(10);

        assertEquals(10, queue.getBufferCapacity());
        assertEquals(0, queue.getBufferSize());
    }

    @Test
    public void nonPositiveBufferCapacityIsIgnoredAndGrowingKeepsTheBuffer() {
        table.put(1);
        queue.fillBuffer();

        queue.setBufferCapacity(0);
        queue.setBufferCapacity(-5);

        assertEquals(1000, queue.getBufferCapacity());
        assertEquals(1, queue.getBufferSize());

        queue.setBufferCapacity(2000);

        assertEquals(2000, queue.getBufferCapacity());
        assertEquals(1, queue.getBufferSize());
    }

    @Test
    public void invalidateWithUpdateSizeDispatchesQueuedEventWithTheRecountedSize() {
        table.put(1);
        table.put(2);
        table.put(3);

        queue.invalidate(true, false);

        assertQueuedEvent(onlyEvent(), 3, true);
        assertEquals(0, queue.getBufferSize());
    }

    @Test
    public void invalidateWithoutUpdateSizeDispatchesNoEventAndForgetsTheSize() {
        table.put(1);
        assertEquals(1, queue.size());

        queue.invalidate(false, false);

        verifyNoInteractions(dispatcher);
        assertNull(queue.size);
    }

    @Test
    public void invalidateWithResetClearsTheCheckedOutSetSoTheMessageIsPolledAgain() {
        ConnectorMessage first = table.put(1);
        table.put(2);
        assertSame(first, queue.poll());

        queue.invalidate(false, true);

        assertSame(first, queue.poll());
    }

    @Test
    public void polledMessageIsSkippedAfterInvalidateWithoutReset() {
        ConnectorMessage first = table.put(1);
        ConnectorMessage second = table.put(2);
        assertSame(first, queue.poll());

        queue.invalidate(false, false);

        assertSame(second, queue.poll());
    }

    @Test
    public void finishRemovesTheMessageFromCheckedOut() {
        ConnectorMessage first = table.put(1);
        table.put(2);
        assertSame(first, queue.poll());

        queue.finish(first);
        queue.invalidate(false, false);

        assertSame(first, queue.poll());
    }

    @Test
    public void finishRemovesACheckedOutMessageThatAnInvalidateRefilledIntoTheBuffer() {
        ConnectorMessage first = table.put(1);
        table.put(2);
        assertSame(first, queue.poll());
        queue.invalidate(false, false);
        queue.fillBuffer();
        assertTrue(queue.contains(first));
        assertEquals(2, queue.getBufferSize());

        queue.finish(first);

        assertFalse(queue.contains(first));
        assertEquals(1, queue.getBufferSize());
    }

    @Test
    public void finishWithNullMessageChangesNothing() {
        table.put(1);
        queue.fillBuffer();

        queue.finish(null);

        assertEquals(1, queue.getBufferSize());
    }

    @Test
    public void containsIsTrueOnlyForMessagesInTheBuffer() {
        ConnectorMessage first = table.put(1);
        ConnectorMessage second = table.put(2);
        ConnectorMessage unqueued = new ConnectorMessage(CHANNEL_ID, "channel", 99, META_DATA_ID, SERVER_ID, Calendar.getInstance(), Status.QUEUED);
        queue.fillBuffer();

        assertTrue(queue.contains(first));
        assertTrue(queue.contains(second));
        assertFalse(queue.contains(unqueued));

        queue.poll();

        assertFalse(queue.contains(first));
        assertTrue(queue.contains(second));
    }

    @Test
    public void pollDecrementsSizeAndDispatchesAStatUpdateEvent() {
        table.put(1);
        table.put(2);

        queue.poll();

        assertEquals(1, queue.size());
        assertQueuedEvent(onlyEvent(), 1, true);
    }

    @Test
    public void pollOnAnEmptyQueueReturnsNullAndDispatchesNothing() {
        assertNull(queue.poll());

        verifyNoInteractions(dispatcher);
    }

    @Test
    public void decrementSizeWithKnownSizeLowersItAndDispatchesAStatUpdateEvent() {
        table.put(1);
        table.put(2);
        table.put(3);
        assertEquals(3, queue.size());

        queue.decrementSize();

        assertEquals(2, queue.size());
        assertQueuedEvent(onlyEvent(), 2, true);
    }

    @Test
    public void decrementSizeWithUnknownSizeRecountsFromTheDao() {
        table.put(1);
        table.put(2);
        table.put(3);
        assertNull(queue.size);

        queue.decrementSize();

        assertEquals(Integer.valueOf(3), queue.size);
        assertQueuedEvent(onlyEvent(), 3, true);
    }

    @Test
    public void pollReturnsNullWhenTheCountIsPositiveButTheDaoPageIsEmpty() {
        table.put(1);
        table.put(2);
        assertEquals(2, queue.size());
        table.hidePages = true;

        assertNull(queue.poll());

        assertEquals(2, queue.size());
        verifyNoInteractions(dispatcher);
    }

    @Test
    public void pollWithTimeoutReturnsNullAfterTheTimeoutOnAnEmptyQueue() throws Exception {
        long start = System.nanoTime();

        assertNull(queue.poll(200, TimeUnit.MILLISECONDS));

        assertTrue(System.nanoTime() - start >= TimeUnit.MILLISECONDS.toNanos(150));
    }

    @Test
    public void pollWithTimeoutWaitsWhenEveryBufferSlotIsCheckedOutAndPollsAgainAfterFinish() throws Exception {
        queue.setBufferCapacity(1);
        ConnectorMessage first = table.put(1);
        ConnectorMessage second = table.put(2);
        assertSame(first, queue.poll());
        long start = System.nanoTime();

        queue.poll(200, TimeUnit.MILLISECONDS);

        assertTrue(System.nanoTime() - start >= TimeUnit.MILLISECONDS.toNanos(150));
        table.remove(first);
        queue.finish(first);
        assertSame(second, queue.poll());
    }

    @Test
    public void pollWithTimeoutDoesNotWaitWhenAMessageIsQueued() throws Exception {
        ConnectorMessage first = table.put(1);
        assertEquals(1, queue.size());

        assertSame(first, queue.poll(GENEROUS_TIMEOUT_SECONDS, TimeUnit.SECONDS));

        assertFalse(queue.timeoutLock.get());
    }

    @Test
    public void pollWithZeroTimeoutDoesNotWaitOnAnEmptyQueue() throws Exception {
        assertNull(queue.poll(0, TimeUnit.SECONDS));

        assertFalse(queue.timeoutLock.get());
    }

    @Test
    public void pollWithTimeoutWakesEarlyWhenAnotherThreadAddsToTheBuffer() throws Exception {
        queue.fillBuffer();
        Future<ConnectorMessage> polled = pollInBackground(120);
        awaitTrue(queue.timeoutLock);

        ConnectorMessage added = table.put(1);
        queue.add(added);

        assertSame(added, polled.get(GENEROUS_TIMEOUT_SECONDS, TimeUnit.SECONDS));
        assertFalse(queue.timeoutLock.get());
    }

    @Test
    public void pollWithTimeoutWakesEarlyWhenAnAddRefillsTheBufferAfterAnInvalidate() throws Exception {
        queue.invalidate(false, false);
        Future<ConnectorMessage> polled = pollInBackground(120);
        awaitTrue(queue.timeoutLock);

        ConnectorMessage added = table.put(1);
        queue.add(added);

        assertSame(added, polled.get(GENEROUS_TIMEOUT_SECONDS, TimeUnit.SECONDS));
        assertFalse(queue.timeoutLock.get());
    }
}
