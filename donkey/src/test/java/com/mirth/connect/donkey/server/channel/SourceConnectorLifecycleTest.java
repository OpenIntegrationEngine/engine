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
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;

import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

import com.mirth.connect.donkey.model.channel.DeployedState;
import com.mirth.connect.donkey.model.event.ConnectionStatusEventType;
import com.mirth.connect.donkey.model.event.DeployedStateEventType;
import com.mirth.connect.donkey.model.event.Event;
import com.mirth.connect.donkey.model.message.RawMessage;
import com.mirth.connect.donkey.server.ConnectorTaskException;
import com.mirth.connect.donkey.server.event.ConnectionStatusEvent;
import com.mirth.connect.donkey.server.event.DeployedStateEvent;
import com.mirth.connect.donkey.server.event.EventDispatcher;
import com.mirth.connect.donkey.server.message.batch.BatchAdaptorFactory;

public class SourceConnectorLifecycleTest {

    private static class StubSourceConnector extends SourceConnector {
        final List<String> calls = new ArrayList<String>();
        Throwable onStopFailure;
        Throwable onHaltFailure;

        @Override
        public void onDeploy() {}

        @Override
        public void onUndeploy() {}

        @Override
        public void onStart() {
            calls.add("onStart");
        }

        @Override
        public void onStop() throws ConnectorTaskException {
            calls.add("onStop");
            throwIfSet(onStopFailure);
        }

        @Override
        public void onHalt() throws ConnectorTaskException {
            calls.add("onHalt");
            throwIfSet(onHaltFailure);
        }

        @Override
        public void handleRecoveredResponse(DispatchResult dispatchResult) {}

        private static void throwIfSet(Throwable t) throws ConnectorTaskException {
            if (t instanceof ConnectorTaskException) {
                throw (ConnectorTaskException) t;
            } else if (t instanceof RuntimeException) {
                throw (RuntimeException) t;
            }
        }
    }

    private Channel channel;
    private EventDispatcher dispatcher;
    private StubSourceConnector connector;

    @Before
    public void setUp() {
        channel = mock(Channel.class);
        dispatcher = mock(EventDispatcher.class);
        when(channel.getEventDispatcher()).thenReturn(dispatcher);
        when(channel.getName()).thenReturn("Chan");

        connector = new StubSourceConnector();
        connector.setChannelId("ch");
        connector.setChannel(channel);
    }

    private List<Event> dispatchedEvents(int expected) {
        ArgumentCaptor<Event> captor = ArgumentCaptor.forClass(Event.class);
        verify(dispatcher, times(expected)).dispatchEvent(captor.capture());
        return captor.getAllValues();
    }

    private static void assertDeployedState(Event event, DeployedStateEventType state, String connectorName) {
        assertTrue(event instanceof DeployedStateEvent);
        DeployedStateEvent e = (DeployedStateEvent) event;
        assertEquals(state, e.getState());
        assertEquals("ch", e.getChannelId());
        assertEquals("Chan", e.getChannelName());
        assertEquals(Integer.valueOf(0), e.getMetaDataId());
        assertEquals(connectorName, e.getConnectorName());
    }

    private static void assertIdle(Event event, String connectorName) {
        assertTrue(event instanceof ConnectionStatusEvent);
        ConnectionStatusEvent e = (ConnectionStatusEvent) event;
        assertEquals(ConnectionStatusEventType.IDLE, e.getState());
        assertEquals("ch", e.getChannelId());
        assertEquals(Integer.valueOf(0), e.getMetaDataId());
        assertEquals(connectorName, e.getConnectorName());
    }

    private BatchAdaptorFactory factoryLoggingTo(List<String> calls) throws Exception {
        BatchAdaptorFactory factory = mock(BatchAdaptorFactory.class);
        doAnswer(invocation -> {
            calls.add("factory.start");
            return null;
        }).when(factory).start();
        doAnswer(invocation -> {
            calls.add("factory.stop");
            return null;
        }).when(factory).stop();
        connector.setBatchAdaptorFactory(factory);
        return factory;
    }

    @Test
    public void start_emitsStartingThenStarted() throws Exception {
        connector.start();

        List<Event> events = dispatchedEvents(2);
        assertDeployedState(events.get(0), DeployedStateEventType.STARTING, "Source");
        assertDeployedState(events.get(1), DeployedStateEventType.STARTED, "Source");
        assertEquals(DeployedState.STARTED, connector.getCurrentState());
    }

    @Test
    public void start_startsBatchFactoryBeforeOnStart() throws Exception {
        factoryLoggingTo(connector.calls);

        connector.start();

        assertTrue(connector.isProcessBatch());
        assertEquals(List.of("factory.start", "onStart"), connector.calls);
    }

    @Test
    public void start_withoutBatchFactory_onlyRunsOnStart() throws Exception {
        connector.start();

        assertFalse(connector.isProcessBatch());
        assertEquals(List.of("onStart"), connector.calls);
    }

    @Test
    public void stop_emitsStoppingThenStopped_andStopsBatchFactoryAfterOnStop() throws Exception {
        factoryLoggingTo(connector.calls);
        connector.setCurrentState(DeployedState.STARTED);

        connector.stop();

        assertEquals(List.of("onStop", "factory.stop"), connector.calls);
        List<Event> events = dispatchedEvents(2);
        assertDeployedState(events.get(0), DeployedStateEventType.STOPPING, "Source");
        assertDeployedState(events.get(1), DeployedStateEventType.STOPPED, "Source");
        assertEquals(DeployedState.STOPPED, connector.getCurrentState());
    }

    @Test
    public void stop_withoutBatchFactory_onlyRunsOnStop() throws Exception {
        connector.setCurrentState(DeployedState.STARTED);

        connector.stop();

        assertEquals(List.of("onStop"), connector.calls);
        assertEquals(DeployedState.STOPPED, connector.getCurrentState());
    }

    @Test
    public void stop_whenOnStopThrowsRuntime_wrapsInConnectorTaskExceptionAndStillStops() throws Exception {
        RuntimeException failure = new RuntimeException("boom");
        connector.onStopFailure = failure;
        connector.setCurrentState(DeployedState.STARTED);

        ConnectorTaskException thrown = assertThrows(ConnectorTaskException.class, () -> connector.stop());

        assertSame(failure, thrown.getCause());
        assertEquals(DeployedState.STOPPED, connector.getCurrentState());
        List<Event> events = dispatchedEvents(2);
        assertDeployedState(events.get(0), DeployedStateEventType.STOPPING, "Source");
        assertDeployedState(events.get(1), DeployedStateEventType.STOPPED, "Source");
    }

    @Test
    public void stop_whenOnStopThrowsConnectorTaskException_rethrowsSameInstance() throws Exception {
        ConnectorTaskException failure = new ConnectorTaskException("boom");
        connector.onStopFailure = failure;
        connector.setCurrentState(DeployedState.STARTED);

        ConnectorTaskException thrown = assertThrows(ConnectorTaskException.class, () -> connector.stop());

        assertSame(failure, thrown);
        assertEquals(DeployedState.STOPPED, connector.getCurrentState());
    }

    @Test
    public void stop_unwrapsInterruptedException() throws Exception {
        InterruptedException interrupted = new InterruptedException();
        connector.onStopFailure = new ConnectorTaskException(new ExecutionException(interrupted));
        connector.setCurrentState(DeployedState.STARTED);

        InterruptedException thrown = assertThrows(InterruptedException.class, () -> connector.stop());

        assertSame(interrupted, thrown);
    }

    @Test
    public void stop_whenBatchFactoryStopIsInterrupted_rethrowsIt() throws Exception {
        BatchAdaptorFactory factory = mock(BatchAdaptorFactory.class);
        connector.setBatchAdaptorFactory(factory);
        InterruptedException interrupted = new InterruptedException();
        doThrow(interrupted).when(factory).stop();
        connector.setCurrentState(DeployedState.STARTED);

        InterruptedException thrown = assertThrows(InterruptedException.class, () -> connector.stop());

        assertSame(interrupted, thrown);
    }

    @Test
    public void halt_emitsStoppingIdleStopped() throws Exception {
        connector.setCurrentState(DeployedState.STARTED);

        connector.halt();

        assertEquals(List.of("onHalt"), connector.calls);
        List<Event> events = dispatchedEvents(3);
        assertDeployedState(events.get(0), DeployedStateEventType.STOPPING, "Source");
        assertIdle(events.get(1), "Source");
        assertDeployedState(events.get(2), DeployedStateEventType.STOPPED, "Source");
        assertEquals(DeployedState.STOPPED, connector.getCurrentState());
    }

    @Test
    public void halt_whenOnHaltThrows_stillEmitsIdleAndStopped() throws Exception {
        ConnectorTaskException failure = new ConnectorTaskException("boom");
        connector.onHaltFailure = failure;
        connector.setCurrentState(DeployedState.STARTED);

        ConnectorTaskException thrown = assertThrows(ConnectorTaskException.class, () -> connector.halt());

        assertSame(failure, thrown);
        List<Event> events = dispatchedEvents(3);
        assertDeployedState(events.get(0), DeployedStateEventType.STOPPING, "Source");
        assertIdle(events.get(1), "Source");
        assertDeployedState(events.get(2), DeployedStateEventType.STOPPED, "Source");
        assertEquals(DeployedState.STOPPED, connector.getCurrentState());
    }

    @Test
    public void events_useConfiguredSourceName() throws Exception {
        connector.setSourceName("Listener");

        connector.halt();

        List<Event> events = dispatchedEvents(3);
        assertDeployedState(events.get(0), DeployedStateEventType.STOPPING, "Listener");
        assertIdle(events.get(1), "Listener");
        assertDeployedState(events.get(2), DeployedStateEventType.STOPPED, "Listener");
    }

    @Test
    public void dispatchRawMessage_whenStopped_throwsStoppedChannelException() throws Exception {
        ChannelException thrown = assertThrows(ChannelException.class, () -> connector.dispatchRawMessage(new RawMessage("x")));

        assertTrue(thrown.isStopped());
        verify(channel, never()).dispatchRawMessage(any(), anyBoolean());
    }

    @Test
    public void dispatchRawMessage_force_dispatchesWhileStopped() throws Exception {
        RawMessage raw = new RawMessage("x");
        DispatchResult result = new DispatchResult(1L, null, null, false, false);
        when(channel.dispatchRawMessage(raw, false)).thenReturn(result);

        assertSame(result, connector.dispatchRawMessage(raw, true));
        verify(channel).dispatchRawMessage(raw, false);
    }

    @Test
    public void dispatchRawMessage_whenStarted_dispatchesAsNonBatch() throws Exception {
        RawMessage raw = new RawMessage("x");
        DispatchResult result = new DispatchResult(1L, null, null, false, false);
        when(channel.dispatchRawMessage(raw, false)).thenReturn(result);
        connector.setCurrentState(DeployedState.STARTED);

        assertSame(result, connector.dispatchRawMessage(raw));
        verify(channel).dispatchRawMessage(raw, false);
    }
}
