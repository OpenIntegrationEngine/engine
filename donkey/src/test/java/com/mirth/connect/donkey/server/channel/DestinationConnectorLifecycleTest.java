// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.server.channel;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

import com.mirth.connect.donkey.model.channel.ConnectorProperties;
import com.mirth.connect.donkey.model.channel.DeployedState;
import com.mirth.connect.donkey.model.channel.DestinationConnectorProperties;
import com.mirth.connect.donkey.model.channel.SourceConnectorProperties;
import com.mirth.connect.donkey.model.channel.SourceConnectorPropertiesInterface;
import com.mirth.connect.donkey.model.event.ConnectionStatusEventType;
import com.mirth.connect.donkey.model.event.DeployedStateEventType;
import com.mirth.connect.donkey.model.event.Event;
import com.mirth.connect.donkey.model.message.ConnectorMessage;
import com.mirth.connect.donkey.model.message.ContentType;
import com.mirth.connect.donkey.model.message.MessageContent;
import com.mirth.connect.donkey.model.message.Response;
import com.mirth.connect.donkey.model.message.Status;
import com.mirth.connect.donkey.server.ConnectorTaskException;
import com.mirth.connect.donkey.server.data.DonkeyDao;
import com.mirth.connect.donkey.server.data.DonkeyDaoFactory;
import com.mirth.connect.donkey.server.event.ConnectionStatusEvent;
import com.mirth.connect.donkey.server.event.DeployedStateEvent;
import com.mirth.connect.donkey.server.event.EventDispatcher;
import com.mirth.connect.donkey.server.queue.DestinationQueue;
import com.mirth.connect.donkey.test.util.TestDispatcherProperties;
import com.mirth.connect.donkey.util.Serializer;

public class DestinationConnectorLifecycleTest {

    private static final String CHANNEL_ID = "lifecycle-channel-id";
    private static final String CHANNEL_NAME = "Lifecycle Channel";
    private static final String DESTINATION_NAME = "Lifecycle Destination";
    private static final int META_DATA_ID = 1;
    private static final long AWAIT_SECONDS = 10;
    private static final long UNSET_DISPATCHER_ID = 42;

    private interface Hook {
        void run() throws ConnectorTaskException;
    }

    private interface Sender {
        Response send(ConnectorMessage message) throws InterruptedException;
    }

    private static class SendFailure extends RuntimeException {
        SendFailure() {
            super("send failed");
        }
    }

    private static class Send {
        final long threadId;
        final long dispatcherId;

        Send(long threadId, long dispatcherId) {
            this.threadId = threadId;
            this.dispatcherId = dispatcherId;
        }
    }

    private static class StubDestinationConnector extends DestinationConnector {
        volatile Hook onStartHook = () -> {};
        volatile Hook onStopHook = () -> {};
        volatile Hook onHaltHook = () -> {};
        volatile Sender sender = message -> {
            throw new SendFailure();
        };

        final List<Send> sends = new CopyOnWriteArrayList<Send>();

        @Override
        public void onDeploy() {}

        @Override
        public void onUndeploy() {}

        @Override
        public void onStart() throws ConnectorTaskException {
            onStartHook.run();
        }

        @Override
        public void onStop() throws ConnectorTaskException {
            onStopHook.run();
        }

        @Override
        public void onHalt() throws ConnectorTaskException {
            onHaltHook.run();
        }

        @Override
        public void replaceConnectorProperties(ConnectorProperties connectorProperties, ConnectorMessage message) {}

        @Override
        public Response send(ConnectorProperties connectorProperties, ConnectorMessage message) throws InterruptedException {
            sends.add(new Send(Thread.currentThread().getId(), message.getDispatcherId()));
            return sender.send(message);
        }
    }

    private Channel channel;
    private EventDispatcher eventDispatcher;
    private SourceConnectorProperties sourceProperties;
    private DestinationQueue queue;
    private TestDispatcherProperties properties;
    private DestinationConnectorProperties destinationProperties;
    private StubDestinationConnector connector;

    private final ConcurrentLinkedQueue<ConnectorMessage> pendingMessages = new ConcurrentLinkedQueue<ConnectorMessage>();
    private final List<Thread> queueThreads = new CopyOnWriteArrayList<Thread>();
    private final Semaphore registrations = new Semaphore(0);
    private final List<Thread> workers = new CopyOnWriteArrayList<Thread>();
    private final List<Throwable> unexpected = new CopyOnWriteArrayList<Throwable>();

    @Before
    public void setUp() throws Exception {
        Serializer serializer = mock(Serializer.class);
        when(serializer.serialize(any())).thenReturn("<p/>");

        eventDispatcher = mock(EventDispatcher.class);

        sourceProperties = mock(SourceConnectorProperties.class);
        when(sourceProperties.getProcessingThreads()).thenReturn(1);
        ConnectorProperties sourceConnectorProperties = mock(ConnectorProperties.class, withSettings().extraInterfaces(SourceConnectorPropertiesInterface.class));
        when(((SourceConnectorPropertiesInterface) sourceConnectorProperties).getSourceConnectorProperties()).thenReturn(sourceProperties);
        SourceConnector sourceConnector = mock(SourceConnector.class);
        when(sourceConnector.getConnectorProperties()).thenReturn(sourceConnectorProperties);

        channel = mock(Channel.class);
        when(channel.getName()).thenReturn(CHANNEL_NAME);
        when(channel.getEventDispatcher()).thenReturn(eventDispatcher);
        when(channel.getSerializer()).thenReturn(serializer);
        when(channel.getSourceConnector()).thenReturn(sourceConnector);
        when(channel.getProcessingThreads()).thenReturn(1);

        queue = mock(DestinationQueue.class);
        when(queue.acquire()).thenAnswer(invocation -> pendingMessages.poll());
        doAnswer(invocation -> {
            queueThreads.add(Thread.currentThread());
            registrations.release();
            return null;
        }).when(queue).registerThreadId();

        DonkeyDao dao = mock(DonkeyDao.class);
        DonkeyDaoFactory daoFactory = mock(DonkeyDaoFactory.class);
        when(daoFactory.getDao()).thenReturn(dao);

        properties = new TestDispatcherProperties();
        destinationProperties = properties.getDestinationConnectorProperties();
        destinationProperties.setRetryIntervalMillis(0);

        connector = new StubDestinationConnector();
        connector.setChannel(channel);
        connector.setChannelId(CHANNEL_ID);
        connector.setMetaDataId(META_DATA_ID);
        connector.setDestinationName(DESTINATION_NAME);
        connector.setConnectorProperties(properties);
        connector.setDaoFactory(daoFactory);
        connector.setStorageSettings(new StorageSettings());
        connector.setQueue(queue);
        connector.setQueueEmptySleepTime(1);
    }

    @After
    public void tearDown() throws Exception {
        List<Thread> leftovers = new ArrayList<Thread>(queueThreads);
        leftovers.addAll(workers);
        for (Thread thread : leftovers) {
            thread.interrupt();
        }
        for (Thread thread : leftovers) {
            thread.join(AWAIT_SECONDS * 1000);
            assertFalse("Leaked thread " + thread.getName(), thread.isAlive());
        }
        assertTrue("Unexpected failures on worker threads: " + unexpected, unexpected.isEmpty());
    }

    private void enableQueue(boolean sendFirst, int threadCount) {
        destinationProperties.setQueueEnabled(true);
        destinationProperties.setSendFirst(sendFirst);
        destinationProperties.setThreadCount(threadCount);
    }

    private void setProcessingThreads(int processingThreads) {
        when(channel.getProcessingThreads()).thenReturn(processingThreads);
        when(sourceProperties.getProcessingThreads()).thenReturn(processingThreads);
    }

    private ConnectorMessage message(long messageId, Status status) {
        ConnectorMessage message = new ConnectorMessage(CHANNEL_ID, CHANNEL_NAME, messageId, META_DATA_ID, "server", Calendar.getInstance(), status);
        message.setDispatcherId(UNSET_DISPATCHER_ID);
        return message;
    }

    private void queueMessage(long messageId) {
        ConnectorMessage queued = message(messageId, Status.QUEUED);
        queued.setSent(new MessageContent(CHANNEL_ID, messageId, META_DATA_ID, ContentType.SENT, "<p/>", null, false));
        queued.setSentProperties(properties);
        pendingMessages.add(queued);
    }

    private Sender parkingSender(CountDownLatch entered, CountDownLatch release) {
        return message -> {
            entered.countDown();
            if (!release.await(AWAIT_SECONDS * 3, TimeUnit.SECONDS)) {
                throw new IllegalStateException("send was never released");
            }
            throw new SendFailure();
        };
    }

    private void awaitRegistrations(int count) throws InterruptedException {
        assertTrue("Queue threads did not register", registrations.tryAcquire(count, AWAIT_SECONDS, TimeUnit.SECONDS));
    }

    private void awaitLatch(CountDownLatch latch) throws InterruptedException {
        assertTrue("Timed out waiting for latch", latch.await(AWAIT_SECONDS, TimeUnit.SECONDS));
    }

    private Thread processInBackground(ConnectorMessage message) {
        Thread worker = new Thread(() -> {
            try {
                connector.process(mock(DonkeyDao.class), message, Status.RECEIVED);
            } catch (SendFailure expected) {
            } catch (Throwable t) {
                unexpected.add(t);
            }
        });
        workers.add(worker);
        worker.start();
        return worker;
    }

    private void joinWorker(Thread worker) throws InterruptedException {
        worker.join(AWAIT_SECONDS * 1000);
        assertFalse(worker.isAlive());
    }

    private List<String> eventSequence() {
        ArgumentCaptor<Event> captor = ArgumentCaptor.forClass(Event.class);
        verify(eventDispatcher, atLeast(0)).dispatchEvent(captor.capture());

        List<String> sequence = new ArrayList<String>();
        for (Event event : captor.getAllValues()) {
            if (event instanceof DeployedStateEvent) {
                sequence.add(((DeployedStateEvent) event).getState().name());
            } else if (event instanceof ConnectionStatusEvent) {
                sequence.add("connection:" + ((ConnectionStatusEvent) event).getState().name());
            } else {
                sequence.add(event.getClass().getSimpleName());
            }
        }
        return sequence;
    }

    private List<Event> dispatchedEvents() {
        ArgumentCaptor<Event> captor = ArgumentCaptor.forClass(Event.class);
        verify(eventDispatcher, atLeast(0)).dispatchEvent(captor.capture());
        return captor.getAllValues();
    }

    @Test
    public void startDispatchesStartingThenStartedForTheConnector() throws Exception {
        connector.start();

        assertEquals(DeployedState.STARTED, connector.getCurrentState());
        assertEquals(Arrays.asList("STARTING", "STARTED"), eventSequence());

        DeployedStateEvent starting = (DeployedStateEvent) dispatchedEvents().get(0);
        assertEquals(CHANNEL_ID, starting.getChannelId());
        assertEquals(CHANNEL_NAME, starting.getChannelName());
        assertEquals(Integer.valueOf(META_DATA_ID), starting.getMetaDataId());
        assertEquals(DESTINATION_NAME, starting.getConnectorName());
        assertEquals(DeployedStateEventType.STARTING, starting.getState());
    }

    @Test
    public void startRunsOnStartWhileStarting() throws Exception {
        AtomicReference<DeployedState> stateInOnStart = new AtomicReference<DeployedState>();
        connector.onStartHook = () -> stateInOnStart.set(connector.getCurrentState());

        connector.start();

        assertEquals(DeployedState.STARTING, stateInOnStart.get());
    }

    @Test
    public void startKeepsForceQueueDuringOnStartAndClearsItAfterwards() throws Exception {
        AtomicBoolean forceQueueInOnStart = new AtomicBoolean();
        connector.onStartHook = () -> forceQueueInOnStart.set(connector.isForceQueue());
        connector.setForceQueue(true);

        connector.start();

        assertTrue(forceQueueInOnStart.get());
        assertFalse(connector.isForceQueue());
    }

    @Test
    public void startQueueWithQueueEnabledInvalidatesQueueAndStartsOneNamedThreadPerConfiguredThread() throws Exception {
        enableQueue(false, 2);
        connector.start();

        connector.startQueue();
        awaitRegistrations(2);

        verify(queue).invalidate(true, true);
        Set<String> names = new HashSet<String>();
        for (Thread thread : queueThreads) {
            names.add(thread.getName());
        }
        Set<String> expected = new HashSet<String>(Arrays.asList(
                "Destination Queue Thread 1 on " + CHANNEL_NAME + " (" + CHANNEL_ID + "), " + DESTINATION_NAME + " (" + META_DATA_ID + ")",
                "Destination Queue Thread 2 on " + CHANNEL_NAME + " (" + CHANNEL_ID + "), " + DESTINATION_NAME + " (" + META_DATA_ID + ")"));
        assertEquals(expected, names);
    }

    @Test
    public void startQueueWithQueueDisabledStartsNoThreadsAndLeavesQueueUntouched() throws Exception {
        destinationProperties.setThreadCount(2);
        connector.start();

        connector.startQueue();

        connector.stopQueue();
        verify(queue, never()).invalidate(anyBoolean(), anyBoolean());
    }

    @Test
    public void startQueueWhenQueueHandlerForbidsItStartsNoThreadsAndLeavesQueueUntouched() throws Exception {
        enableQueue(false, 2);
        QueueHandler queueHandler = mock(QueueHandler.class);
        when(queueHandler.canStartDestinationQueue(connector)).thenReturn(false);
        when(channel.getQueueHandler()).thenReturn(queueHandler);
        connector.start();

        connector.startQueue();

        verify(queueHandler).canStartDestinationQueue(connector);
        connector.stopQueue();
        verify(queue, never()).invalidate(anyBoolean(), anyBoolean());
    }

    @Test
    public void stopQueueJoinsQueueThreadsAndThenInvalidatesQueue() throws Exception {
        enableQueue(false, 2);
        AtomicBoolean allThreadsDeadAtInvalidate = new AtomicBoolean();
        doAnswer(invocation -> {
            boolean anyAlive = false;
            for (Thread thread : queueThreads) {
                anyAlive |= thread.isAlive();
            }
            allThreadsDeadAtInvalidate.set(!anyAlive);
            return null;
        }).when(queue).invalidate(false, true);
        connector.start();
        connector.startQueue();
        awaitRegistrations(2);

        connector.stopQueue();

        assertTrue(allThreadsDeadAtInvalidate.get());
        verify(queue).invalidate(false, true);
    }

    @Test
    public void stopQueueWithoutQueueThreadsDoesNotInvalidateQueue() throws Exception {
        connector.start();

        connector.stopQueue();

        verify(queue, never()).invalidate(anyBoolean(), anyBoolean());
    }

    @Test
    public void stopQueueWaitsForQueueThreadInSendWithoutInterruptingIt() throws Exception {
        enableQueue(false, 1);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean();
        Sender parked = parkingSender(entered, release);
        connector.sender = message -> {
            try {
                return parked.send(message);
            } catch (InterruptedException e) {
                interrupted.set(true);
                throw e;
            }
        };
        connector.start();
        connector.startQueue();
        queueMessage(1);
        awaitLatch(entered);

        Thread stopper = new Thread(() -> {
            try {
                connector.stopQueue();
            } catch (Throwable t) {
                unexpected.add(t);
            }
        });
        workers.add(stopper);
        stopper.start();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_SECONDS);
        while (stopper.getState() != Thread.State.WAITING && System.nanoTime() < deadline) {
            LockSupport.parkNanos(1_000_000L);
        }
        assertEquals(Thread.State.WAITING, stopper.getState());
        verify(queue, never()).invalidate(false, true);
        release.countDown();
        joinWorker(stopper);

        assertFalse(interrupted.get());
        verify(queue).invalidate(false, true);
    }

    @Test
    public void stopDispatchesStoppingThenStoppedAndRunsOnStopWhileStopping() throws Exception {
        AtomicReference<DeployedState> stateInOnStop = new AtomicReference<DeployedState>();
        connector.onStopHook = () -> stateInOnStop.set(connector.getCurrentState());

        connector.stop();

        assertEquals(DeployedState.STOPPING, stateInOnStop.get());
        assertEquals(DeployedState.STOPPED, connector.getCurrentState());
        assertEquals(Arrays.asList("STOPPING", "STOPPED"), eventSequence());
    }

    @Test
    public void stopStopsQueueThreadsBeforeCallingOnStop() throws Exception {
        enableQueue(false, 2);
        AtomicBoolean queueThreadAliveInOnStop = new AtomicBoolean(true);
        connector.onStopHook = () -> {
            boolean anyAlive = false;
            for (Thread thread : queueThreads) {
                anyAlive |= thread.isAlive();
            }
            queueThreadAliveInOnStop.set(anyAlive);
        };
        connector.start();
        connector.startQueue();
        awaitRegistrations(2);

        connector.stop();

        assertFalse(queueThreadAliveInOnStop.get());
    }

    @Test
    public void stopWhenOnStopThrowsRuntimeExceptionEndsStoppedAndThrowsConnectorTaskExceptionWrappingIt() throws Exception {
        IllegalStateException failure = new IllegalStateException("onStop failed");
        connector.onStopHook = () -> {
            throw failure;
        };

        ConnectorTaskException thrown = assertThrows(ConnectorTaskException.class, () -> connector.stop());

        assertSame(failure, thrown.getCause());
        assertEquals(DeployedState.STOPPED, connector.getCurrentState());
        assertEquals(Arrays.asList("STOPPING", "STOPPED"), eventSequence());
    }

    @Test
    public void stopWhenOnStopThrowsConnectorTaskExceptionEndsStoppedAndRethrowsTheSameException() throws Exception {
        ConnectorTaskException failure = new ConnectorTaskException("onStop failed");
        connector.onStopHook = () -> {
            throw failure;
        };

        ConnectorTaskException thrown = assertThrows(ConnectorTaskException.class, () -> connector.stop());

        assertSame(failure, thrown);
        assertEquals(DeployedState.STOPPED, connector.getCurrentState());
    }

    @Test
    public void stopWhenOnStopThrowsConnectorTaskExceptionWrappingAnInterruptRethrowsTheInterrupt() throws Exception {
        InterruptedException interrupt = new InterruptedException();
        connector.onStopHook = () -> {
            throw new ConnectorTaskException(interrupt);
        };

        InterruptedException thrown = assertThrows(InterruptedException.class, () -> connector.stop());

        assertSame(interrupt, thrown);
    }

    @Test
    public void stopInterruptsQueueThreadWaitingOutTheRetryInterval() throws Exception {
        enableQueue(false, 1);
        destinationProperties.setRetryIntervalMillis((int) TimeUnit.SECONDS.toMillis(AWAIT_SECONDS * 3));
        queueMessage(1);
        pendingMessages.peek().setAttemptedFirst(true);
        connector.start();
        connector.startQueue();
        awaitRegistrations(1);
        AtomicBoolean waiting = ((DestinationConnector.DestinationQueueThread) queueThreads.get(0)).getWaitingRetryInterval();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_SECONDS);
        while (!waiting.get() && System.nanoTime() < deadline) {
            LockSupport.parkNanos(1_000_000L);
        }
        assertTrue(waiting.get());

        Thread stopper = new Thread(() -> {
            try {
                connector.stop();
            } catch (Throwable t) {
                unexpected.add(t);
            }
        });
        workers.add(stopper);
        stopper.start();
        joinWorker(stopper);

        assertFalse(queueThreads.get(0).isAlive());
        assertTrue(connector.sends.isEmpty());
        assertEquals(DeployedState.STOPPED, connector.getCurrentState());
    }

    @Test
    public void haltInterruptsQueueThreadsBlockedInSendJoinsThemAndEndsStopped() throws Exception {
        enableQueue(false, 2);
        CountDownLatch entered = new CountDownLatch(2);
        AtomicInteger interruptedSends = new AtomicInteger();
        connector.sender = message -> {
            entered.countDown();
            try {
                new CountDownLatch(1).await(AWAIT_SECONDS * 3, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                interruptedSends.incrementAndGet();
                throw e;
            }
            throw new SendFailure();
        };
        connector.start();
        connector.startQueue();
        queueMessage(1);
        queueMessage(2);
        awaitLatch(entered);
        clearInvocations(eventDispatcher);

        connector.halt();

        assertEquals(2, interruptedSends.get());
        assertEquals(2, queueThreads.size());
        for (Thread thread : queueThreads) {
            assertFalse(thread.isAlive());
        }
        verify(queue).invalidate(false, true);
        assertEquals(DeployedState.STOPPED, connector.getCurrentState());
        assertEquals(Arrays.asList("STOPPING", "connection:IDLE", "STOPPED"), eventSequence());

        ConnectionStatusEvent idle = (ConnectionStatusEvent) dispatchedEvents().get(1);
        assertEquals(CHANNEL_ID, idle.getChannelId());
        assertEquals(Integer.valueOf(META_DATA_ID), idle.getMetaDataId());
        assertEquals(DESTINATION_NAME, idle.getConnectorName());
        assertEquals(ConnectionStatusEventType.IDLE, idle.getState());
    }

    @Test
    public void startQueueAfterStopQueueKeepsTheNewQueueThreadPolling() throws Exception {
        enableQueue(false, 1);
        connector.start();
        connector.startQueue();
        awaitRegistrations(1);
        connector.stopQueue();
        Semaphore polls = new Semaphore(0);
        when(queue.acquire()).thenAnswer(invocation -> {
            polls.release();
            return pendingMessages.poll();
        });

        connector.startQueue();

        assertTrue("Restarted queue thread stopped polling", polls.tryAcquire(2, AWAIT_SECONDS, TimeUnit.SECONDS));
    }

    @Test
    public void haltWhenOnHaltThrowsStillJoinsQueueThreadsAndEndsStopped() throws Exception {
        enableQueue(false, 1);
        CountDownLatch entered = new CountDownLatch(1);
        connector.sender = parkingSender(entered, new CountDownLatch(1));
        IllegalStateException failure = new IllegalStateException("onHalt failed");
        connector.onHaltHook = () -> {
            throw failure;
        };
        connector.start();
        connector.startQueue();
        queueMessage(1);
        awaitLatch(entered);
        clearInvocations(eventDispatcher);

        IllegalStateException thrown = assertThrows(IllegalStateException.class, () -> connector.halt());

        assertSame(failure, thrown);
        assertEquals(1, queueThreads.size());
        for (Thread thread : queueThreads) {
            assertFalse(thread.isAlive());
        }
        verify(queue).invalidate(false, true);
        assertEquals(DeployedState.STOPPED, connector.getCurrentState());
        assertEquals(Arrays.asList("STOPPING", "connection:IDLE", "STOPPED"), eventSequence());
    }

    @Test
    public void haltWithoutQueueThreadsDispatchesIdleAndStopsWithoutInvalidatingQueue() throws Exception {
        connector.halt();

        verify(queue, never()).invalidate(anyBoolean(), anyBoolean());
        assertEquals(DeployedState.STOPPED, connector.getCurrentState());
        assertEquals(Arrays.asList("STOPPING", "connection:IDLE", "STOPPED"), eventSequence());
    }

    @Test
    public void getPotentialThreadCountWithQueueDisabledUsesProcessingThreads() {
        setProcessingThreads(4);
        destinationProperties.setThreadCount(7);

        assertEquals(4, connector.getPotentialThreadCount());
    }

    @Test
    public void getPotentialThreadCountWithQueueAlwaysUsesQueueThreadsOnly() {
        setProcessingThreads(4);
        enableQueue(false, 2);

        assertEquals(2, connector.getPotentialThreadCount());
    }

    @Test
    public void getPotentialThreadCountWithSendFirstUsesTheLargerOfQueueAndProcessingThreads() {
        enableQueue(true, 2);
        setProcessingThreads(4);
        assertEquals(4, connector.getPotentialThreadCount());

        setProcessingThreads(1);
        enableQueue(true, 3);
        assertEquals(3, connector.getPotentialThreadCount());
    }

    @Test
    public void getPotentialThreadCountIsNeverBelowOne() {
        setProcessingThreads(0);
        assertEquals(1, connector.getPotentialThreadCount());

        enableQueue(false, 0);
        assertEquals(1, connector.getPotentialThreadCount());
    }

    @Test
    public void dispatcherIdWithSingleProcessingThreadIsZero() throws Exception {
        connector.start();

        assertThrows(SendFailure.class, () -> connector.process(mock(DonkeyDao.class), message(1, Status.RECEIVED), Status.RECEIVED));

        assertEquals(1, connector.sends.size());
        assertEquals(0L, connector.sends.get(0).dispatcherId);
    }

    @Test
    public void dispatcherIdWithMultipleProcessingThreadsStartsAtMinusOneAndIsReturnedWhenSendThrows() throws Exception {
        setProcessingThreads(2);
        connector.start();

        assertThrows(SendFailure.class, () -> connector.process(mock(DonkeyDao.class), message(1, Status.RECEIVED), Status.RECEIVED));
        assertThrows(SendFailure.class, () -> connector.process(mock(DonkeyDao.class), message(2, Status.RECEIVED), Status.RECEIVED));

        assertEquals(2, connector.sends.size());
        assertEquals(-1L, connector.sends.get(0).dispatcherId);
        assertEquals(-1L, connector.sends.get(1).dispatcherId);
    }

    @Test
    public void dispatcherIdWithConcurrentProcessingThreadsIsDistinctAndNegative() throws Exception {
        setProcessingThreads(3);
        CountDownLatch entered = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        connector.sender = parkingSender(entered, release);
        connector.start();

        Thread first = processInBackground(message(1, Status.RECEIVED));
        Thread second = processInBackground(message(2, Status.RECEIVED));
        awaitLatch(entered);

        assertEquals(2, connector.sends.size());
        long firstId = connector.sends.get(0).dispatcherId;
        long secondId = connector.sends.get(1).dispatcherId;
        assertTrue(firstId < 0);
        assertTrue(secondId < 0);
        assertTrue(firstId != secondId);

        release.countDown();
        joinWorker(first);
        joinWorker(second);
    }

    @Test
    public void dispatcherIdWithSingleQueueThreadIsZeroEvenWithMultipleProcessingThreads() throws Exception {
        enableQueue(false, 1);
        setProcessingThreads(3);
        CountDownLatch entered = new CountDownLatch(1);
        connector.sender = parkingSender(entered, new CountDownLatch(0));
        connector.start();
        connector.startQueue();
        queueMessage(1);
        awaitLatch(entered);

        assertEquals(0L, connector.sends.get(0).dispatcherId);
    }

    @Test
    public void dispatcherIdWithMultipleQueueThreadsIsEachThreadsOwnPositiveId() throws Exception {
        enableQueue(false, 2);
        CountDownLatch entered = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        connector.sender = parkingSender(entered, release);
        connector.start();
        connector.startQueue();
        queueMessage(1);
        queueMessage(2);
        awaitLatch(entered);

        assertEquals(2, connector.sends.size());
        Set<Long> sendingThreads = new HashSet<Long>();
        for (Send send : connector.sends) {
            assertTrue(send.dispatcherId > 0);
            assertEquals(send.threadId, send.dispatcherId);
            sendingThreads.add(send.threadId);
        }
        assertEquals(2, sendingThreads.size());
        release.countDown();
    }
}
