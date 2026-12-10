// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.server.channel;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import com.mirth.connect.donkey.model.channel.ConnectorProperties;
import com.mirth.connect.donkey.model.channel.DeployedState;
import com.mirth.connect.donkey.model.channel.DestinationConnectorProperties;
import com.mirth.connect.donkey.model.event.ErrorEventType;
import com.mirth.connect.donkey.model.event.Event;
import com.mirth.connect.donkey.model.message.ConnectorMessage;
import com.mirth.connect.donkey.model.message.ContentType;
import com.mirth.connect.donkey.model.message.MessageContent;
import com.mirth.connect.donkey.model.message.Response;
import com.mirth.connect.donkey.model.message.Status;
import com.mirth.connect.donkey.server.channel.DestinationConnector.DestinationQueueThread;
import com.mirth.connect.donkey.server.data.DonkeyDao;
import com.mirth.connect.donkey.server.data.DonkeyDaoFactory;
import com.mirth.connect.donkey.server.event.ErrorEvent;
import com.mirth.connect.donkey.server.event.EventDispatcher;
import com.mirth.connect.donkey.server.message.DataType;
import com.mirth.connect.donkey.server.queue.DestinationQueue;
import com.mirth.connect.donkey.test.util.TestConnectorProperties;
import com.mirth.connect.donkey.test.util.TestDispatcherProperties;
import com.mirth.connect.donkey.util.Serializer;

public class DestinationConnectorQueueThreadTest {

    private static final String CHANNEL_ID = "queue-thread-channel";
    private static final long JOIN_MILLIS = 10000;

    private static class StubDestinationConnector extends DestinationConnector {
        final Queue<Object> results = new ConcurrentLinkedQueue<Object>();
        final List<ConnectorMessage> sentMessages = new CopyOnWriteArrayList<ConnectorMessage>();
        final List<ConnectorProperties> sentProperties = new CopyOnWriteArrayList<ConnectorProperties>();
        final List<Boolean> attemptedFirstAtSend = new CopyOnWriteArrayList<Boolean>();
        final List<ConnectorMessage> replacedFor = new CopyOnWriteArrayList<ConnectorMessage>();

        @Override
        public void onDeploy() {}

        @Override
        public void onUndeploy() {}

        @Override
        public void onStart() {}

        @Override
        public void onStop() {}

        @Override
        public void onHalt() {}

        @Override
        public void replaceConnectorProperties(ConnectorProperties connectorProperties, ConnectorMessage message) {
            replacedFor.add(message);
        }

        @Override
        public Response send(ConnectorProperties connectorProperties, ConnectorMessage message) throws InterruptedException {
            sentMessages.add(message);
            sentProperties.add(connectorProperties);
            attemptedFirstAtSend.add(message.isAttemptedFirst());

            Object next = results.poll();
            if (next == null) {
                return new Response(Status.SENT, "ok");
            }
            if (next instanceof InterruptedException) {
                throw (InterruptedException) next;
            }
            if (next instanceof RuntimeException) {
                throw (RuntimeException) next;
            }
            if (next instanceof Error) {
                throw (Error) next;
            }
            return (Response) next;
        }
    }

    private Channel channel;
    private Serializer serializer;
    private EventDispatcher eventDispatcher;
    private DonkeyDao dao;
    private DonkeyDaoFactory daoFactory;
    private DestinationQueue queue;
    private ReentrantLock statusUpdateLock;
    private FilterTransformerExecutor filterTransformerExecutor;
    private StubDestinationConnector connector;
    private DestinationConnectorProperties destinationProperties;
    private DestinationQueueThread thread;

    @Before
    public void setUp() throws Exception {
        channel = mock(Channel.class);
        serializer = mock(Serializer.class);
        eventDispatcher = mock(EventDispatcher.class);
        when(serializer.serialize(any())).thenReturn("<p/>");
        when(serializer.deserialize(anyString(), eq(ConnectorProperties.class))).thenAnswer(invocation -> new TestDispatcherProperties());
        when(channel.getSerializer()).thenReturn(serializer);
        when(channel.getEventDispatcher()).thenReturn(eventDispatcher);
        when(channel.getName()).thenReturn("Test Channel");
        when(channel.getChannelId()).thenReturn(CHANNEL_ID);
        when(channel.getMetaDataColumns()).thenReturn(Collections.emptyList());
        when(channel.getProcessingThreads()).thenReturn(1);

        SourceConnector sourceConnector = mock(SourceConnector.class);
        when(sourceConnector.getMetaDataReplacer()).thenReturn(mock(MetaDataReplacer.class));
        when(channel.getSourceConnector()).thenReturn(sourceConnector);

        dao = mock(DonkeyDao.class);
        daoFactory = mock(DonkeyDaoFactory.class);
        when(daoFactory.getDao()).thenReturn(dao);

        statusUpdateLock = new ReentrantLock();
        queue = mock(DestinationQueue.class);
        when(queue.getStatusUpdateLock()).thenReturn(statusUpdateLock);

        DataType responseDataType = mock(DataType.class);
        when(responseDataType.getType()).thenReturn("RAW");
        ResponseTransformerExecutor responseTransformerExecutor = mock(ResponseTransformerExecutor.class);
        when(responseTransformerExecutor.getInbound()).thenReturn(responseDataType);

        filterTransformerExecutor = mock(FilterTransformerExecutor.class);

        TestDispatcherProperties properties = new TestDispatcherProperties();
        destinationProperties = properties.getDestinationConnectorProperties();
        destinationProperties.setQueueEnabled(true);
        destinationProperties.setRetryIntervalMillis(0);

        connector = new StubDestinationConnector();
        connector.setChannel(channel);
        connector.setChannelId(CHANNEL_ID);
        connector.setMetaDataId(1);
        connector.setDestinationName("Destination 1");
        connector.setConnectorProperties(properties);
        connector.setDaoFactory(daoFactory);
        connector.setStorageSettings(new StorageSettings());
        connector.setQueue(queue);
        connector.setQueueEmptySleepTime(0);
        connector.setResponseTransformerExecutor(responseTransformerExecutor);
        connector.setFilterTransformerExecutor(filterTransformerExecutor);
        connector.setMetaDataReplacer(mock(MetaDataReplacer.class));
        connector.setMetaDataColumns(Collections.emptyList());
        connector.setCurrentState(DeployedState.STARTED);
    }

    @After
    public void stopThread() throws Exception {
        if (thread != null && thread.isAlive()) {
            thread.interrupt();
            thread.join(JOIN_MILLIS);
            assertFalse("queue thread survived interrupt", thread.isAlive());
        }
    }

    private ConnectorMessage queuedMessage(long messageId) {
        return new ConnectorMessage(CHANNEL_ID, "Test Channel", messageId, 1, "server", Calendar.getInstance(), Status.QUEUED);
    }

    private ConnectorMessage queuedMessageWithSent(long messageId) {
        ConnectorMessage message = queuedMessage(messageId);
        message.setSent(new MessageContent(CHANNEL_ID, messageId, 1, ContentType.SENT, "<sent/>", null, false));
        return message;
    }

    /** Serves the messages in order, then stops the connector so run() ends after the next empty acquire. */
    private void queueHolds(ConnectorMessage... messages) {
        Deque<ConnectorMessage> pending = new ConcurrentLinkedDeque<ConnectorMessage>(Arrays.asList(messages));
        when(queue.acquire()).thenAnswer(invocation -> {
            ConnectorMessage next = pending.poll();
            if (next == null) {
                connector.setCurrentState(DeployedState.STOPPED);
            }
            return next;
        });
    }

    private void runToCompletion() throws Exception {
        startThread();
        joinThread();
    }

    private void startThread() {
        thread = new DestinationQueueThread(connector);
        thread.start();
    }

    private void joinThread() throws Exception {
        thread.join(JOIN_MILLIS);
        assertFalse("queue thread did not finish", thread.isAlive());
    }

    private void awaitWaitingRetryInterval() {
        long deadline = System.nanoTime() + JOIN_MILLIS * 1_000_000L;
        while (!thread.getWaitingRetryInterval().get() && System.nanoTime() < deadline) {
            LockSupport.parkNanos(1_000_000L);
        }
        assertTrue("queue thread never reached the retry wait", thread.getWaitingRetryInterval().get());
    }

    private void verifyFailureCleanup(DonkeyDao failedDao, ConnectorMessage message) {
        InOrder inOrder = inOrder(failedDao, queue);
        inOrder.verify(failedDao).rollback();
        inOrder.verify(failedDao).close();
        inOrder.verify(queue).release(message, true);
        inOrder.verify(queue).invalidate(true, false);
        verify(failedDao, never()).commit(anyBoolean());
    }

    @Test
    public void stopQueueEndsTheLoopWhileTheConnectorIsStarted() throws Exception {
        connector.setQueueEmptySleepTime(1);
        when(queue.acquire()).thenReturn(null);
        startThread();

        connector.stopQueue();

        joinThread();
    }

    @Test
    public void queuedResponseWithoutRotateWaitsRetryIntervalBeforeResending() throws Exception {
        destinationProperties.setRetryIntervalMillis(60_000);
        ConnectorMessage message = queuedMessageWithSent(1);
        queueHolds(message);
        connector.results.add(new Response(Status.QUEUED, "later"));
        startThread();

        awaitWaitingRetryInterval();
        thread.interruptIfWaitingRetryInterval();
        joinThread();

        assertEquals(Arrays.asList(message), connector.sentMessages);
    }

    @Test
    public void rotatedQueueWaitsRetryIntervalWhenItReturnsToAnOlderMessage() throws Exception {
        destinationProperties.setRetryIntervalMillis(60_000);
        destinationProperties.setRotate(true);
        when(queue.isRotate()).thenReturn(true);
        when(queue.hasBeenRotated()).thenReturn(true);
        ConnectorMessage newer = queuedMessageWithSent(2);
        ConnectorMessage older = queuedMessageWithSent(1);
        queueHolds(newer, older);
        connector.results.add(new Response(Status.QUEUED, "later"));
        startThread();

        awaitWaitingRetryInterval();
        thread.interruptIfWaitingRetryInterval();
        joinThread();

        assertEquals(Arrays.asList(newer), connector.sentMessages);
        verify(queue).release(newer, false);
    }

    @Test
    public void rotatedQueueDoesNotWaitRetryIntervalBeforeItHasRotated() throws Exception {
        destinationProperties.setRetryIntervalMillis(60_000);
        destinationProperties.setRotate(true);
        when(queue.isRotate()).thenReturn(true);
        when(queue.hasBeenRotated()).thenReturn(false);
        ConnectorMessage newer = queuedMessageWithSent(2);
        ConnectorMessage older = queuedMessageWithSent(1);
        queueHolds(newer, older);
        connector.results.add(new Response(Status.QUEUED, "later"));

        runToCompletion();

        assertEquals(Arrays.asList(newer, older), connector.sentMessages);
    }

    @Test
    public void olderMessageWithoutQueueRotationDoesNotWaitRetryInterval() throws Exception {
        destinationProperties.setRetryIntervalMillis(60_000);
        destinationProperties.setRotate(true);
        when(queue.isRotate()).thenReturn(false);
        when(queue.hasBeenRotated()).thenReturn(true);
        ConnectorMessage newer = queuedMessageWithSent(2);
        ConnectorMessage older = queuedMessageWithSent(1);
        queueHolds(newer, older);
        connector.results.add(new Response(Status.QUEUED, "later"));

        runToCompletion();

        assertEquals(Arrays.asList(newer, older), connector.sentMessages);
    }

    @Test
    public void emptyQueueDoesNotOpenADao() throws Exception {
        queueHolds();

        runToCompletion();

        verify(queue).registerThreadId();
        verify(queue).acquire();
        verify(daoFactory, never()).getDao();
        assertTrue(connector.sentMessages.isEmpty());
    }

    @Test
    public void sentMessageCommitsThenRemovesContentThenReleasesFinishedUnderStatusUpdateLock() throws Exception {
        ConnectorMessage message = queuedMessageWithSent(1);
        message.setSendAttempts(2);
        queueHolds(message);
        AtomicBoolean lockHeldAtRelease = new AtomicBoolean();
        doAnswer(invocation -> {
            lockHeldAtRelease.set(statusUpdateLock.isHeldByCurrentThread());
            return null;
        }).when(queue).release(message, true);

        runToCompletion();

        assertEquals(Status.SENT, message.getStatus());
        assertEquals(3, message.getSendAttempts());
        assertTrue(lockHeldAtRelease.get());
        InOrder inOrder = inOrder(dao, channel, queue);
        inOrder.verify(dao).updateSendAttempts(message);
        inOrder.verify(dao).commit(true);
        inOrder.verify(channel).removeContent(dao, null, 1L, true, true);
        inOrder.verify(queue).release(message, true);
        verify(dao).close();
        verify(dao, never()).rollback();
        assertFalse(statusUpdateLock.isLocked());
    }

    @Test
    public void removeContentFailureStillReleasesMessageAsFinishedWithoutInvalidating() throws Exception {
        ConnectorMessage message = queuedMessageWithSent(1);
        queueHolds(message);
        doThrow(new RuntimeException("removed from the queue manually")).when(channel).removeContent(any(), any(), anyLong(), anyBoolean(), anyBoolean());

        runToCompletion();

        verify(dao).commit(true);
        verify(queue).release(message, true);
        verify(queue, never()).invalidate(anyBoolean(), anyBoolean());
        verify(dao, never()).rollback();
        assertFalse(statusUpdateLock.isLocked());
    }

    @Test
    public void queuedResponseWithRotateReleasesMessageUnfinishedWithoutStatusUpdateLock() throws Exception {
        destinationProperties.setRotate(true);
        ConnectorMessage message = queuedMessageWithSent(1);
        queueHolds(message);
        connector.results.add(new Response(Status.QUEUED, "later"));

        runToCompletion();

        assertEquals(Status.QUEUED, message.getStatus());
        verify(queue).release(message, false);
        verify(queue, never()).release(message, true);
        verify(queue, never()).getStatusUpdateLock();
        verify(dao).commit(true);
        verify(channel, never()).removeContent(any(), any(), anyLong(), anyBoolean(), anyBoolean());
    }

    @Test
    public void queuedResponseWithoutRotateResendsTheSameMessageWithoutAcquiringAgain() throws Exception {
        ConnectorMessage message = queuedMessageWithSent(1);
        queueHolds(message);
        connector.results.add(new Response(Status.QUEUED, "later"));
        connector.results.add(new Response(Status.SENT, "ok"));

        runToCompletion();

        assertEquals(Arrays.asList(message, message), connector.sentMessages);
        assertEquals(Status.SENT, message.getStatus());
        verify(queue).releaseIfDeleted(message);
        verify(queue).release(message, true);
        verify(queue, times(2)).acquire();
    }

    @Test
    public void queuedResponseWithoutRotateAcquiresNextMessageWhenTheQueuedOneWasDeleted() throws Exception {
        ConnectorMessage first = queuedMessageWithSent(1);
        ConnectorMessage second = queuedMessageWithSent(2);
        queueHolds(first, second);
        connector.results.add(new Response(Status.QUEUED, "later"));
        when(queue.releaseIfDeleted(first)).thenReturn(true);

        runToCompletion();

        assertEquals(Arrays.asList(first, second), connector.sentMessages);
        assertEquals(Status.QUEUED, first.getStatus());
        assertEquals(Status.SENT, second.getStatus());
    }

    @Test
    public void attemptedFirstMessageHasTheFlagClearedBeforeSending() throws Exception {
        ConnectorMessage message = queuedMessageWithSent(1);
        message.setAttemptedFirst(true);
        queueHolds(message);

        runToCompletion();

        assertEquals(Collections.singletonList(false), connector.attemptedFirstAtSend);
    }

    @Test
    public void interruptDuringRetryWaitStopsThreadWithoutSendingOrOpeningADao() throws Exception {
        destinationProperties.setRetryIntervalMillis(60_000);
        ConnectorMessage message = queuedMessageWithSent(1);
        message.setAttemptedFirst(true);
        queueHolds(message);

        startThread();
        awaitWaitingRetryInterval();
        thread.interruptIfWaitingRetryInterval();
        joinThread();

        assertTrue(connector.sentMessages.isEmpty());
        verify(daoFactory, never()).getDao();
        assertTrue(message.isAttemptedFirst());
        assertFalse(thread.getWaitingRetryInterval().get());
    }

    @Test
    public void missingSentContentWithoutFilterTransformerInQueueErrorsTheMessageWithoutSending() throws Exception {
        ConnectorMessage message = queuedMessage(1);
        queueHolds(message);

        runToCompletion();

        assertEquals(Status.ERROR, message.getStatus());
        assertTrue(message.getProcessingError().startsWith("Queued message has not yet been transformed"));
        assertTrue(connector.sentMessages.isEmpty());
        verify(dao).updateStatus(message, Status.QUEUED);
        verify(dao).updateErrors(message);
        verify(dao).commit(true);
        verify(queue).release(message, true);
        verify(channel, never()).removeContent(any(), any(), anyLong(), anyBoolean(), anyBoolean());
        assertFalse(statusUpdateLock.isLocked());
    }

    @Test
    public void sentPropertiesOfAnotherConnectorTypeErrorsTheMessageWithoutSending() throws Exception {
        ConnectorMessage message = queuedMessageWithSent(1);
        queueHolds(message);
        when(serializer.deserialize(anyString(), eq(ConnectorProperties.class))).thenAnswer(invocation -> new TestConnectorProperties());

        runToCompletion();

        assertEquals(Status.ERROR, message.getStatus());
        assertTrue(message.getProcessingError().startsWith("Mismatched connector properties"));
        assertTrue(message.getProcessingError().contains("TestConnectorProperties"));
        assertTrue(message.getProcessingError().contains("TestDispatcherProperties"));
        assertTrue(connector.sentMessages.isEmpty());
        verify(dao).updateStatus(message, Status.QUEUED);
        verify(dao).updateErrors(message);
        verify(queue).release(message, true);
    }

    @Test
    public void cachedSentPropertiesArePassedToSendWithoutDeserializing() throws Exception {
        ConnectorMessage message = queuedMessageWithSent(1);
        ConnectorProperties cached = new TestDispatcherProperties();
        message.setSentProperties(cached);
        queueHolds(message);

        runToCompletion();

        assertEquals(1, connector.sentProperties.size());
        assertSame(cached, connector.sentProperties.get(0));
        verify(serializer, never()).deserialize(anyString(), eq(ConnectorProperties.class));
        verify(filterTransformerExecutor, never()).processConnectorMessage(any());
        assertTrue(connector.replacedFor.isEmpty());
        verify(dao, never()).storeMessageContent(any());
    }

    @Test
    public void uncachedSentPropertiesAreDeserializedFromSentContentAndCached() throws Exception {
        ConnectorMessage message = queuedMessageWithSent(1);
        ConnectorProperties deserialized = new TestDispatcherProperties();
        when(serializer.deserialize("<sent/>", ConnectorProperties.class)).thenReturn(deserialized);
        queueHolds(message);

        runToCompletion();

        assertEquals(1, connector.sentProperties.size());
        assertSame(deserialized, connector.sentProperties.get(0));
        assertSame(deserialized, message.getSentProperties());
    }

    @Test
    public void regenerateTemplateReplacesPropertiesAndStoresNewSentContent() throws Exception {
        destinationProperties.setRegenerateTemplate(true);
        ConnectorMessage message = queuedMessageWithSent(1);
        queueHolds(message);

        runToCompletion();

        assertEquals(Collections.singletonList(message), connector.replacedFor);
        verify(serializer, never()).deserialize(anyString(), eq(ConnectorProperties.class));
        ArgumentCaptor<MessageContent> stored = ArgumentCaptor.forClass(MessageContent.class);
        verify(dao).storeMessageContent(stored.capture());
        assertEquals(ContentType.SENT, stored.getValue().getContentType());
        assertEquals("<p/>", stored.getValue().getContent());
        assertSame(stored.getValue(), message.getSent());
    }

    @Test
    public void filterTransformerInQueueWithoutSentContentTransformsAsInitialAttempt() throws Exception {
        enableFilterTransformerInQueue();
        ConnectorMessage message = queuedMessage(1);
        MessageContent transformed = new MessageContent(CHANNEL_ID, 1, 1, ContentType.TRANSFORMED, "<t/>", null, false);
        transformsTo(Status.TRANSFORMED, transformed);
        queueHolds(message);

        runToCompletion();

        InOrder inOrder = inOrder(filterTransformerExecutor, dao);
        inOrder.verify(filterTransformerExecutor).processConnectorMessage(message);
        inOrder.verify(dao).insertMessageContent(transformed);
        assertEquals(1, connector.sentMessages.size());
    }

    @Test
    public void filterTransformerInQueueWithSentContentTransformsAsRepeatAttempt() throws Exception {
        enableFilterTransformerInQueue();
        ConnectorMessage message = queuedMessageWithSent(1);
        MessageContent transformed = new MessageContent(CHANNEL_ID, 1, 1, ContentType.TRANSFORMED, "<t/>", null, false);
        transformsTo(Status.TRANSFORMED, transformed);
        queueHolds(message);

        runToCompletion();

        verify(dao).storeMessageContent(transformed);
        assertEquals(1, connector.sentMessages.size());
    }

    @Test
    public void filteredInQueueDoesNotSendAndReleasesMessageAsFinished() throws Exception {
        enableFilterTransformerInQueue();
        ConnectorMessage message = queuedMessage(1);
        transformsTo(Status.FILTERED, null);
        queueHolds(message);

        runToCompletion();

        assertEquals(Status.FILTERED, message.getStatus());
        assertTrue(connector.sentMessages.isEmpty());
        verify(dao).updateStatus(message, Status.QUEUED);
        verify(dao).commit(true);
        verify(queue).release(message, true);
        assertFalse(statusUpdateLock.isLocked());
    }

    @Test
    public void runtimeExceptionFromSendRollsBackClosesReleasesFinishedThenInvalidatesQueue() throws Exception {
        ConnectorMessage message = queuedMessageWithSent(1);
        queueHolds(message);
        connector.results.add(new RuntimeException("send failed"));

        runToCompletion();

        verifyFailureCleanup(dao, message);
        verify(eventDispatcher, never()).dispatchEvent(any(Event.class));
        assertFalse(statusUpdateLock.isLocked());
    }

    @Test
    public void errorFromSendDispatchesErrorEventAndCleansUpLikeARuntimeException() throws Exception {
        ConnectorMessage message = queuedMessageWithSent(1);
        queueHolds(message);
        Error failure = new Error("fatal send failure");
        connector.results.add(failure);

        runToCompletion();

        verifyFailureCleanup(dao, message);
        ArgumentCaptor<Event> dispatched = ArgumentCaptor.forClass(Event.class);
        verify(eventDispatcher).dispatchEvent(dispatched.capture());
        ErrorEvent event = (ErrorEvent) dispatched.getValue();
        assertEquals(ErrorEventType.DESTINATION_CONNECTOR, event.getType());
        assertEquals(CHANNEL_ID, event.getChannelId());
        assertEquals(Long.valueOf(1), event.getMessageId());
        assertEquals("Destination 1", event.getConnectorName());
        assertEquals("fatal send failure", event.getCustomMessage());
        assertSame(failure, event.getThrowable());
    }

    @Test
    public void failedCommitAfterStatusUpdateReleasesStatusLockBeforeInvalidatingQueue() throws Exception {
        ConnectorMessage message = queuedMessageWithSent(1);
        queueHolds(message);
        doThrow(new RuntimeException("commit failed")).when(dao).commit(true);
        AtomicBoolean lockHeldAtInvalidate = new AtomicBoolean(true);
        doAnswer(invocation -> {
            lockHeldAtInvalidate.set(statusUpdateLock.isHeldByCurrentThread());
            return null;
        }).when(queue).invalidate(true, false);

        runToCompletion();

        InOrder inOrder = inOrder(dao, queue);
        inOrder.verify(dao).rollback();
        inOrder.verify(dao).close();
        inOrder.verify(queue).release(message, true);
        inOrder.verify(queue).invalidate(true, false);
        verify(channel, never()).removeContent(any(), any(), anyLong(), anyBoolean(), anyBoolean());
        assertFalse(lockHeldAtInvalidate.get());
        assertFalse(statusUpdateLock.isLocked());
    }

    @Test
    public void interruptedSendStopsThreadAfterRollbackWithoutAcquiringAgain() throws Exception {
        ConnectorMessage first = queuedMessageWithSent(1);
        ConnectorMessage second = queuedMessageWithSent(2);
        queueHolds(first, second);
        connector.results.add(new InterruptedException("halted"));

        runToCompletion();

        assertEquals(Collections.singletonList(first), connector.sentMessages);
        InOrder inOrder = inOrder(dao);
        inOrder.verify(dao).rollback();
        inOrder.verify(dao).close();
        verify(queue, times(1)).acquire();
        verify(queue, never()).invalidate(anyBoolean(), anyBoolean());
        verify(dao, never()).commit(anyBoolean());
    }

    @Test
    public void failureWhileAcquiringDispatchesErrorEventWithoutMessageAndKeepsRunning() throws Exception {
        ConnectorMessage message = queuedMessageWithSent(1);
        when(queue.acquire()).thenThrow(new RuntimeException("acquire failed")).thenReturn(message).thenAnswer(invocation -> {
            connector.setCurrentState(DeployedState.STOPPED);
            return null;
        });

        runToCompletion();

        ArgumentCaptor<Event> dispatched = ArgumentCaptor.forClass(Event.class);
        verify(eventDispatcher).dispatchEvent(dispatched.capture());
        ErrorEvent event = (ErrorEvent) dispatched.getValue();
        assertEquals(ErrorEventType.DESTINATION_CONNECTOR, event.getType());
        assertNull(event.getMessageId());
        assertEquals("acquire failed", event.getCustomMessage());
        assertEquals(Collections.singletonList(message), connector.sentMessages);
        verify(queue).release(message, true);
    }

    private void enableFilterTransformerInQueue() {
        destinationProperties.setRegenerateTemplate(true);
        destinationProperties.setIncludeFilterTransformer(true);
    }

    private void transformsTo(Status status, MessageContent transformed) throws Exception {
        doAnswer(invocation -> {
            ConnectorMessage message = invocation.getArgument(0);
            message.setStatus(status);
            message.setTransformed(transformed);
            return null;
        }).when(filterTransformerExecutor).processConnectorMessage(any(ConnectorMessage.class));
    }
}
