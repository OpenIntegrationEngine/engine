// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.server.channel;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.Test;

import com.mirth.connect.donkey.model.channel.DeployedState;
import com.mirth.connect.donkey.server.event.EventDispatcher;
import com.mirth.connect.donkey.test.util.TestPollConnectorProperties;

public class PollConnectorTest {

    private static class NoopPollConnector extends PollConnector {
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
        protected void poll() {}

        @Override
        public void handleRecoveredResponse(DispatchResult dispatchResult) {}
    }

    private static PollConnector connector(String channelId) {
        Channel channel = mock(Channel.class);
        when(channel.getEventDispatcher()).thenReturn(mock(EventDispatcher.class));

        PollConnector connector = new NoopPollConnector();
        connector.setChannelId(channelId);
        connector.setChannel(channel);
        connector.setConnectorProperties(new TestPollConnectorProperties());
        return connector;
    }

    @Test
    public void terminatedUntilStarted_clearedByStart_setByHalt() throws Exception {
        PollConnector connector = connector("poll-terminated-halt-test");
        assertTrue(connector.isTerminated());

        connector.start();
        try {
            assertFalse(connector.isTerminated());

            connector.halt();

            assertTrue(connector.isTerminated());
            assertEquals(DeployedState.STOPPED, connector.getCurrentState());
        } finally {
            connector.halt();
        }
    }

    @Test
    public void terminatedAfterStop() throws Exception {
        PollConnector connector = connector("poll-terminated-stop-test");
        connector.start();
        try {
            assertFalse(connector.isTerminated());

            connector.stop();

            assertTrue(connector.isTerminated());
            assertEquals(DeployedState.STOPPED, connector.getCurrentState());
        } finally {
            connector.halt();
        }
    }
}
