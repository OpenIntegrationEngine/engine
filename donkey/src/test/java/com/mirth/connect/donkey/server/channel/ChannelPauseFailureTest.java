// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.server.channel;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.Test;

import com.mirth.connect.donkey.model.channel.DeployedState;
import com.mirth.connect.donkey.server.ConnectorTaskException;
import com.mirth.connect.donkey.server.Donkey;
import com.mirth.connect.donkey.server.PauseException;
import com.mirth.connect.donkey.server.event.EventDispatcher;
import com.mirth.connect.donkey.testing.StaticOverride;

/**
 * A pause whose source connector fails to stop must leave the channel STARTED, not PAUSING, which
 * start, pause and resume all refuse. See OpenIntegrationEngine/engine#703.
 */
public class ChannelPauseFailureTest {

    @Test
    public void failedPauseDoesNotLeaveChannelPausing() throws Exception {
        Donkey donkey = mock(Donkey.class);
        when(donkey.getEventDispatcher()).thenReturn(mock(EventDispatcher.class));
        try (StaticOverride override = StaticOverride.install(Donkey.class, "instance", donkey)) {
            SourceConnector source = mock(SourceConnector.class);
            doThrow(new ConnectorTaskException("stop failed")).when(source).stop();
            Channel channel = new Channel();
            channel.setSourceConnector(source);
            channel.updateCurrentState(DeployedState.STARTED);

            assertThrows(PauseException.class, channel::pause);

            assertEquals(DeployedState.STARTED, channel.getCurrentState());
        }
    }

    @Test
    public void pauseCanBeRetriedAfterAFailedPause() throws Exception {
        Donkey donkey = mock(Donkey.class);
        when(donkey.getEventDispatcher()).thenReturn(mock(EventDispatcher.class));
        try (StaticOverride override = StaticOverride.install(Donkey.class, "instance", donkey)) {
            SourceConnector source = mock(SourceConnector.class);
            doThrow(new ConnectorTaskException("stop failed")).doNothing().when(source).stop();
            Channel channel = new Channel();
            channel.setSourceConnector(source);
            channel.updateCurrentState(DeployedState.STARTED);

            assertThrows(PauseException.class, channel::pause);
            channel.pause();

            assertEquals(DeployedState.PAUSED, channel.getCurrentState());
        }
    }
}
