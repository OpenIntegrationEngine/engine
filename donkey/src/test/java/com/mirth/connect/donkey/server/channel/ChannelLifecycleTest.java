// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.server.channel;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.InOrder;
import org.mockito.invocation.Invocation;

import com.mirth.connect.donkey.model.channel.ConnectorProperties;
import com.mirth.connect.donkey.model.channel.DeployedState;
import com.mirth.connect.donkey.model.channel.SourceConnectorProperties;
import com.mirth.connect.donkey.model.channel.SourceConnectorPropertiesInterface;
import com.mirth.connect.donkey.model.event.DeployedStateEventType;
import com.mirth.connect.donkey.model.message.RawMessage;
import com.mirth.connect.donkey.server.ConnectorTaskException;
import com.mirth.connect.donkey.server.Donkey;
import com.mirth.connect.donkey.server.HaltException;
import com.mirth.connect.donkey.server.ResumeException;
import com.mirth.connect.donkey.server.StartException;
import com.mirth.connect.donkey.server.StopException;
import com.mirth.connect.donkey.server.data.DonkeyDao;
import com.mirth.connect.donkey.server.data.DonkeyDaoFactory;
import com.mirth.connect.donkey.server.event.DeployedStateEvent;
import com.mirth.connect.donkey.server.event.EventDispatcher;
import com.mirth.connect.donkey.server.queue.SourceQueue;
import com.mirth.connect.donkey.testing.StaticOverride;

public class ChannelLifecycleTest {

    private StaticOverride donkeyOverride;
    private EventDispatcher eventDispatcher;
    private ChannelProcessLock processLock;
    private SourceQueue sourceQueue;
    private SourceConnector source;
    private SourceConnectorProperties sourceProperties;
    private DestinationConnector destination1;
    private DestinationConnector destination2;
    private CountDownLatch releaseSourceQueuePoll;
    private Channel channel;

    @Before
    public void setUp() throws Exception {
        eventDispatcher = mock(EventDispatcher.class);
        Donkey donkey = mock(Donkey.class);
        when(donkey.getEventDispatcher()).thenReturn(eventDispatcher);
        donkeyOverride = StaticOverride.install(Donkey.class, "instance", donkey);

        releaseSourceQueuePoll = new CountDownLatch(1);
        processLock = mock(ChannelProcessLock.class);
        sourceQueue = mock(SourceQueue.class);

        sourceProperties = new SourceConnectorProperties();
        ConnectorProperties connectorProperties = mock(ConnectorProperties.class, withSettings().extraInterfaces(SourceConnectorPropertiesInterface.class));
        when(((SourceConnectorPropertiesInterface) connectorProperties).getSourceConnectorProperties()).thenReturn(sourceProperties);

        source = mock(SourceConnector.class);
        when(source.getConnectorProperties()).thenReturn(connectorProperties);
        when(source.getCurrentState()).thenReturn(DeployedState.STOPPED);
        when(source.isRespondAfterProcessing()).thenReturn(true);

        destination1 = mockDestination(1);
        destination2 = mockDestination(2);

        DestinationChainProvider chainProvider = new DestinationChainProvider();
        chainProvider.addDestination(1, destination1);
        chainProvider.addDestination(2, destination2);

        DonkeyDaoFactory daoFactory = mock(DonkeyDaoFactory.class);
        when(daoFactory.getDao()).thenReturn(mock(DonkeyDao.class));

        channel = new Channel();
        channel.setChannelId(UUID.randomUUID().toString());
        channel.setName("Lifecycle");
        channel.setProcessLock(processLock);
        channel.setSourceQueue(sourceQueue);
        channel.setSourceConnector(source);
        channel.addDestinationChainProvider(chainProvider);
        channel.setDaoFactory(daoFactory);
    }

    @After
    public void tearDown() throws Exception {
        try {
            Thread.interrupted();
            releaseSourceQueuePoll.countDown();
            if (channel.getCurrentState() != DeployedState.STOPPED) {
                channel.halt();
            }
        } finally {
            donkeyOverride.close();
        }
    }

    @Test
    public void startWithNullConnectorsResetsLockThenStartsDestinationsThenTheirQueuesThenSource() throws Exception {
        channel.start(null);

        InOrder inOrder = inOrder(processLock, source, destination1, destination2);
        inOrder.verify(processLock).reset();
        inOrder.verify(destination1).start();
        inOrder.verify(destination2).start();
        inOrder.verify(destination1).startQueue();
        inOrder.verify(destination2).startQueue();
        inOrder.verify(source).start();
        assertEquals(DeployedState.STARTED, channel.getCurrentState());
        assertEquals(List.of(DeployedStateEventType.STARTING, DeployedStateEventType.STARTED), stateEvents());
    }

    @Test
    public void startWithOnlyDestinationOneLeavesSourceAndDestinationTwoStoppedAndChannelPaused() throws Exception {
        channel.start(Set.of(1));

        verify(destination1).start();
        verify(destination1).startQueue();
        verify(destination2, never()).start();
        verify(destination2, never()).startQueue();
        verify(source, never()).start();
        assertEquals(DeployedState.PAUSED, channel.getCurrentState());
    }

    @Test
    public void startSkipsConnectorsThatAreNotStopped() throws Exception {
        when(destination1.getCurrentState()).thenReturn(DeployedState.STARTED);
        when(source.getCurrentState()).thenReturn(DeployedState.STARTED);

        channel.start(null);

        verify(destination1, never()).start();
        verify(destination1, never()).startQueue();
        verify(source, never()).start();
        verify(destination2).start();
        verify(destination2).startQueue();
        assertEquals(DeployedState.STARTED, channel.getCurrentState());
    }

    @Test
    public void startingAnAlreadyStartedChannelDoesNothing() throws Exception {
        channel.start(null);

        channel.start(null);

        verify(processLock, times(1)).reset();
        verify(destination1, times(1)).start();
        verify(destination1, times(1)).startQueue();
        verify(destination2, times(1)).start();
        verify(destination2, times(1)).startQueue();
        verify(source, times(1)).start();
        verify(sourceQueue, times(2)).invalidate(true, true);
        assertEquals(List.of(DeployedStateEventType.STARTING, DeployedStateEventType.STARTED), stateEvents());
    }

    @Test
    public void startWithZeroProcessingThreadsRunsOneSourceQueueThread() throws Exception {
        runSourceQueueThreadsBlockedInPoll(0);

        channel.start(null);

        assertEquals(1, sourceQueueThreadCount());
        releaseSourceQueuePoll.countDown();
        channel.stop();
    }

    @Test
    public void startRunsOneSourceQueueThreadPerProcessingThread() throws Exception {
        runSourceQueueThreadsBlockedInPoll(3);

        channel.start(null);

        assertEquals(3, sourceQueueThreadCount());
        releaseSourceQueuePoll.countDown();
        channel.stop();
    }

    @Test
    public void startFailureOfDestinationStopsEveryAttemptedConnectorAndReportsOriginalCause() throws Exception {
        ConnectorTaskException failure = new ConnectorTaskException("destination 2 will not start");
        doThrow(failure).when(destination2).start();

        StartException thrown = assertThrows(StartException.class, () -> channel.start(null));

        assertSame(failure, thrown.getCause());
        verify(destination1).stop();
        verify(destination2).stop();
        verify(source, never()).start();
        assertEquals(DeployedState.STOPPED, channel.getCurrentState());
        assertEquals(List.of(DeployedStateEventType.STARTING, DeployedStateEventType.STOPPING, DeployedStateEventType.STOPPED), stateEvents());
    }

    @Test
    public void startAfterStopLetsDispatchesReachTheProcessLockAgain() throws Exception {
        channel.start(null);
        channel.stop();
        channel.start(null);
        doThrow(new InterruptedException("halted")).when(processLock).acquire();

        assertThrows(ChannelException.class, () -> channel.dispatchRawMessage(new RawMessage("x"), false));

        verify(processLock).acquire();
    }

    @Test
    public void startOnInterruptedThreadFailsWithInterruptedCauseAndTouchesNoConnector() throws Exception {
        Thread.currentThread().interrupt();

        StartException thrown = assertThrows(StartException.class, () -> channel.start(null));

        assertTrue(thrown.getCause() instanceof InterruptedException);
        verify(destination1, never()).start();
        verify(destination1, never()).startQueue();
        verify(destination1, never()).stop();
        verify(destination2, never()).start();
        verify(destination2, never()).startQueue();
        verify(destination2, never()).stop();
        verifyNoInteractions(source, processLock, sourceQueue);
        assertTrue(stateEvents().isEmpty());
        assertEquals(DeployedState.STOPPED, channel.getCurrentState());
    }

    @Test
    public void stopStopsSourceThenWaitsOnProcessLockThenStopsDestinations() throws Exception {
        channel.start(null);

        channel.stop();

        InOrder inOrder = inOrder(source, destination1, destination2, processLock);
        inOrder.verify(source).stop();
        inOrder.verify(processLock).acquireAll();
        inOrder.verify(processLock).releaseAll();
        inOrder.verify(destination1).stop();
        inOrder.verify(destination2).stop();
        assertEquals(DeployedState.STOPPED, channel.getCurrentState());
        assertEquals(List.of(DeployedStateEventType.STARTING, DeployedStateEventType.STARTED, DeployedStateEventType.STOPPING, DeployedStateEventType.STOPPED), stateEvents());
    }

    @Test
    public void stopWaitsForDispatchThreadsToFinishBeforeAcquiringTheProcessLock() throws Exception {
        channel.start(null);
        List<String> order = Collections.synchronizedList(new ArrayList<String>());
        CountDownLatch registered = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        Thread stopper = Thread.currentThread();
        Thread dispatcher = new Thread(() -> {
            Thread self = Thread.currentThread();
            channel.addDispatchThread(self);
            registered.countDown();
            try {
                boolean released = finish.await(10, TimeUnit.SECONDS);
                // Finish only once stop sleeps in its wait for dispatch threads, so a stop that doesn't wait takes the lock first.
                awaitBlockedIn(stopper, "sleep", "stop");
                order.add(released ? "dispatch finished" : "dispatch timed out");
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            } finally {
                channel.removeDispatchThread(self);
            }
        });
        dispatcher.setDaemon(true);
        dispatcher.start();
        assertTrue(registered.await(10, TimeUnit.SECONDS));
        doAnswer(invocation -> {
            finish.countDown();
            return null;
        }).when(source).stop();
        doAnswer(invocation -> {
            order.add("process lock acquired");
            return null;
        }).when(processLock).acquireAll();

        channel.stop();

        dispatcher.join(10000);
        assertFalse(dispatcher.isAlive());
        assertEquals(List.of("dispatch finished", "process lock acquired"), order);
    }

    @Test
    public void stopRefusesBatchDispatchesOnceTheDispatchThreadsAreDone() throws Exception {
        channel.start(null);
        AtomicReference<ChannelException> refused = new AtomicReference<ChannelException>();
        doAnswer(invocation -> {
            refused.set(assertThrows(ChannelException.class, () -> channel.dispatchRawMessage(new RawMessage("x"), true)));
            return null;
        }).when(destination1).stop();

        channel.stop();

        assertNotNull(refused.get());
        verify(processLock, never()).acquire();
    }

    @Test
    public void stopWaitsForTheSourceQueueThreadsToFinish() throws Exception {
        runSourceQueueThreadsBlockedInPoll(2);
        Thread stopper = Thread.currentThread();
        doAnswer(invocation -> {
            releaseSourceQueuePoll.await();
            // Return only once stop joins these threads, so a stop that doesn't wait returns while they still run.
            awaitBlockedIn(stopper, "join", "stopSourceQueue");
            return null;
        }).when(sourceQueue).poll(anyLong(), any(TimeUnit.class));
        channel.start(null);
        assertEquals(2, sourceQueueThreadCount());
        doAnswer(invocation -> {
            releaseSourceQueuePoll.countDown();
            return null;
        }).when(source).stop();

        channel.stop();

        assertEquals(0, sourceQueueThreadCount());
    }

    @Test
    public void stopShutsDownTheChannelExecutor() throws Exception {
        channel.start(null);

        channel.stop();

        assertThrows(RejectedExecutionException.class, () -> channel.processUnfinishedMessages());
    }

    @Test
    public void stopContinuesPastFailingSourceAndDestinationAndReportsTheSourceCause() throws Exception {
        channel.start(null);
        ConnectorTaskException sourceFailure = new ConnectorTaskException("source will not stop");
        doThrow(sourceFailure).when(source).stop();
        doThrow(new ConnectorTaskException("destination 1 will not stop")).when(destination1).stop();

        StopException thrown = assertThrows(StopException.class, () -> channel.stop());

        assertSame(sourceFailure, thrown.getCause());
        verify(destination2).stop();
        assertEquals(DeployedState.STOPPED, channel.getCurrentState());
    }

    @Test
    public void stopOnStoppedChannelDoesNothing() throws Exception {
        channel.stop();

        verifyNoInteractions(source, processLock, sourceQueue);
        verify(destination1, never()).stop();
        verify(destination2, never()).stop();
        assertEquals(DeployedState.STOPPED, channel.getCurrentState());
        assertTrue(stateEvents().isEmpty());
    }

    @Test
    public void haltHaltsEveryConnectorEvenWhenOneThrows() throws Exception {
        channel.start(null);
        ConnectorTaskException failure = new ConnectorTaskException("destination 1 will not halt");
        doThrow(failure).when(destination1).halt();

        HaltException thrown = assertThrows(HaltException.class, () -> channel.halt());

        assertSame(failure, thrown.getCause());
        verify(source, times(2)).halt();
        verify(destination1, times(2)).halt();
        verify(destination2, times(2)).halt();
        assertEquals(DeployedState.STOPPED, channel.getCurrentState());
    }

    @Test
    public void haltInterruptsDispatchThreadsAndReturnsOnceTheyFinish() throws Exception {
        channel.start(null);
        CountDownLatch registered = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean();
        AtomicBoolean finished = new AtomicBoolean();
        Thread halter = Thread.currentThread();
        Thread dispatcher = new Thread(() -> {
            Thread self = Thread.currentThread();
            channel.addDispatchThread(self);
            registered.countDown();
            try {
                Thread.sleep(10000);
            } catch (InterruptedException e) {
                interrupted.set(true);
                // Finish only once halt sleeps in its wait for dispatch threads, so halt returning early leaves finished false.
                awaitBlockedIn(halter, "sleep", "halt");
            } finally {
                finished.set(true);
                channel.removeDispatchThread(self);
            }
        });
        dispatcher.setDaemon(true);
        dispatcher.start();
        assertTrue(registered.await(10, TimeUnit.SECONDS));

        channel.halt();

        assertTrue(finished.get());
        assertTrue(interrupted.get());
        assertEquals(DeployedState.STOPPED, channel.getCurrentState());
    }

    @Test
    public void haltWaitsOnTheProcessLockOnceTheDispatchThreadsAreGone() throws Exception {
        channel.start(null);

        channel.halt();

        InOrder inOrder = inOrder(processLock);
        inOrder.verify(processLock).acquireAll();
        inOrder.verify(processLock).releaseAll();
        assertEquals(DeployedState.STOPPED, channel.getCurrentState());
    }

    @Test
    public void haltInterruptsDispatchThreadsThatARunningStopIsWaitingFor() throws Exception {
        channel.start(null);
        AtomicBoolean interrupted = new AtomicBoolean();
        startDispatchThreadUntilInterrupted(interrupted);
        CountDownLatch stopping = new CountDownLatch(1);
        doAnswer(invocation -> {
            stopping.countDown();
            return null;
        }).when(source).stop();
        AtomicReference<Throwable> stopFailure = new AtomicReference<Throwable>();
        Thread stopper = new Thread(() -> {
            try {
                channel.stop();
            } catch (Throwable t) {
                stopFailure.set(t);
            }
        });
        stopper.setDaemon(true);
        stopper.start();
        assertTrue(stopping.await(10, TimeUnit.SECONDS));

        channel.halt();

        stopper.join(10000);
        assertFalse(stopper.isAlive());
        assertNull(stopFailure.get());
        assertTrue(interrupted.get());
        assertEquals(DeployedState.STOPPED, channel.getCurrentState());
    }

    @Test
    public void haltInterruptsDispatchThreadsAgainAfterTakingTheChannelLock() throws Exception {
        channel.start(null);
        AtomicBoolean interrupted = new AtomicBoolean();
        AtomicBoolean dispatchStarted = new AtomicBoolean();
        // Stands in for a dispatch thread that registered after halt's first interrupt pass.
        doAnswer(invocation -> {
            if (!dispatchStarted.getAndSet(true)) {
                startDispatchThreadUntilInterrupted(interrupted);
            }
            return null;
        }).when(source).halt();

        channel.halt();

        assertTrue(interrupted.get());
        assertEquals(DeployedState.STOPPED, channel.getCurrentState());
    }

    @Test
    public void pauseStopsOnlyTheSourceConnector() throws Exception {
        channel.start(null);

        channel.pause();

        verify(source, times(1)).stop();
        verify(destination1, never()).stop();
        verify(destination2, never()).stop();
        assertEquals(DeployedState.PAUSED, channel.getCurrentState());
        assertEquals(List.of(DeployedStateEventType.STARTING, DeployedStateEventType.STARTED, DeployedStateEventType.PAUSING, DeployedStateEventType.PAUSED), stateEvents());
    }

    @Test
    public void pauseOnPausedChannelDoesNotStopTheSourceAgain() throws Exception {
        channel.start(Set.of());

        channel.pause();

        verify(source, never()).stop();
        assertEquals(DeployedState.PAUSED, channel.getCurrentState());
    }

    @Test
    public void resumeStartsTheSourceConnector() throws Exception {
        channel.start(Set.of());

        channel.resume();

        verify(source, times(1)).start();
        assertEquals(DeployedState.STARTED, channel.getCurrentState());
        assertEquals(List.of(DeployedStateEventType.STARTING, DeployedStateEventType.PAUSED, DeployedStateEventType.STARTING, DeployedStateEventType.STARTED), stateEvents());
    }

    @Test
    public void resumeOnStartedChannelDoesNotStartTheSourceAgain() throws Exception {
        channel.start(null);

        channel.resume();

        verify(source, times(1)).start();
        assertEquals(DeployedState.STARTED, channel.getCurrentState());
    }

    @Test
    public void failedResumeStopsTheSourceLeavesChannelPausedAndThrowsResumeException() throws Exception {
        channel.start(Set.of());
        ConnectorTaskException failure = new ConnectorTaskException("source will not start");
        doThrow(failure).when(source).start();

        ResumeException thrown = assertThrows(ResumeException.class, () -> channel.resume());

        assertSame(failure, thrown.getCause());
        verify(source, times(1)).stop();
        assertEquals(DeployedState.PAUSED, channel.getCurrentState());
        assertEquals(List.of(DeployedStateEventType.STARTING, DeployedStateEventType.PAUSED, DeployedStateEventType.STARTING, DeployedStateEventType.PAUSING, DeployedStateEventType.PAUSED), stateEvents());
    }

    @Test
    public void startConnectorStartsTheDestinationThenItsQueue() throws Exception {
        channel.start(Set.of());

        channel.startConnector(1);

        InOrder inOrder = inOrder(destination1);
        inOrder.verify(destination1).start();
        inOrder.verify(destination1).startQueue();
        verify(destination2, never()).start();
    }

    @Test
    public void startConnectorOnStoppedChannelDoesNothing() throws Exception {
        channel.startConnector(1);

        verify(destination1, never()).start();
        verify(destination1, never()).startQueue();
    }

    @Test
    public void startConnectorSkipsDestinationThatIsNotStopped() throws Exception {
        channel.start(Set.of());
        when(destination1.getCurrentState()).thenReturn(DeployedState.STARTED);

        channel.startConnector(1);

        verify(destination1, never()).start();
        verify(destination1, never()).startQueue();
    }

    @Test
    public void startConnectorFailureStopsThatConnectorAndThrowsStartExceptionWithCause() throws Exception {
        channel.start(Set.of());
        ConnectorTaskException failure = new ConnectorTaskException("destination 1 will not start");
        doThrow(failure).when(destination1).start();

        StartException thrown = assertThrows(StartException.class, () -> channel.startConnector(1));

        assertSame(failure, thrown.getCause());
        verify(destination1, times(1)).stop();
        verify(destination1, never()).startQueue();
        verify(destination2, never()).stop();
    }

    @Test
    public void stopConnectorWithQueueForcesQueueingThenStopsTheDestination() throws Exception {
        channel.start(null);
        when(destination1.getCurrentState()).thenReturn(DeployedState.STARTED);
        when(destination1.isQueueEnabled()).thenReturn(true);

        channel.stopConnector(1);

        InOrder inOrder = inOrder(destination1);
        inOrder.verify(destination1).setForceQueue(true);
        inOrder.verify(destination1).stop();
        verify(destination2, never()).stop();
    }

    @Test
    public void stopConnectorWithoutQueueDoesNothing() throws Exception {
        channel.start(null);
        when(destination1.getCurrentState()).thenReturn(DeployedState.STARTED);
        when(destination1.isQueueEnabled()).thenReturn(false);

        channel.stopConnector(1);

        verify(destination1, never()).setForceQueue(anyBoolean());
        verify(destination1, never()).stop();
    }

    @Test
    public void stopConnectorOnStoppedChannelDoesNothing() throws Exception {
        when(destination1.getCurrentState()).thenReturn(DeployedState.STARTED);
        when(destination1.isQueueEnabled()).thenReturn(true);

        channel.stopConnector(1);

        verify(destination1, never()).setForceQueue(anyBoolean());
        verify(destination1, never()).stop();
    }

    @Test
    public void stopConnectorFailureThrowsStopExceptionWithCause() throws Exception {
        channel.start(null);
        when(destination1.getCurrentState()).thenReturn(DeployedState.STARTED);
        when(destination1.isQueueEnabled()).thenReturn(true);
        ConnectorTaskException failure = new ConnectorTaskException("destination 1 will not stop");
        doThrow(failure).when(destination1).stop();

        StopException thrown = assertThrows(StopException.class, () -> channel.stopConnector(1));

        assertSame(failure, thrown.getCause());
    }

    private DestinationConnector mockDestination(int metaDataId) {
        DestinationConnector destination = mock(DestinationConnector.class);
        when(destination.getMetaDataId()).thenReturn(metaDataId);
        when(destination.getCurrentState()).thenReturn(DeployedState.STOPPED);
        return destination;
    }

    private void startDispatchThreadUntilInterrupted(AtomicBoolean interrupted) throws InterruptedException {
        CountDownLatch registered = new CountDownLatch(1);
        Thread dispatcher = new Thread(() -> {
            Thread self = Thread.currentThread();
            channel.addDispatchThread(self);
            registered.countDown();
            try {
                Thread.sleep(10000);
            } catch (InterruptedException e) {
                interrupted.set(true);
            } finally {
                channel.removeDispatchThread(self);
            }
        });
        dispatcher.setDaemon(true);
        dispatcher.start();
        assertTrue(registered.await(10, TimeUnit.SECONDS));
    }

    // Source queue threads only exist when the source doesn't respond after processing.
    private void runSourceQueueThreadsBlockedInPoll(int processingThreads) throws Exception {
        sourceProperties.setProcessingThreads(processingThreads);
        when(source.isRespondAfterProcessing()).thenReturn(false);
        when(sourceQueue.poll(anyLong(), any(TimeUnit.class))).thenAnswer(invocation -> {
            releaseSourceQueuePoll.await();
            return null;
        });
    }

    // Spins rather than sleeps: halt interrupts dispatch threads twice, and a sleep here would throw.
    private static void awaitBlockedIn(Thread thread, String threadMethod, String channelMethod) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!isBlockedIn(thread, threadMethod, channelMethod) && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
    }

    private static boolean isBlockedIn(Thread thread, String threadMethod, String channelMethod) {
        boolean inThreadMethod = false;
        for (StackTraceElement frame : thread.getStackTrace()) {
            if (frame.getClassName().equals(Channel.class.getName())) {
                return inThreadMethod && frame.getMethodName().equals(channelMethod);
            }
            if (frame.getClassName().equals(Thread.class.getName()) && frame.getMethodName().equals(threadMethod)) {
                inThreadMethod = true;
            }
        }
        return false;
    }

    private long sourceQueueThreadCount() {
        return Thread.getAllStackTraces().keySet().stream().filter(thread -> thread.getName().startsWith("Source Queue Thread") && thread.getName().contains(channel.getChannelId())).count();
    }

    private List<DeployedStateEventType> stateEvents() {
        List<DeployedStateEventType> states = new ArrayList<DeployedStateEventType>();
        for (Invocation invocation : mockingDetails(eventDispatcher).getInvocations()) {
            Object event = invocation.getArgument(0);
            if (event instanceof DeployedStateEvent) {
                states.add(((DeployedStateEvent) event).getState());
            }
        }
        return states;
    }
}
