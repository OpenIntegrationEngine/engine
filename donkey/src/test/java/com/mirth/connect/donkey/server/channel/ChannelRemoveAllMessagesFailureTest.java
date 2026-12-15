// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.server.channel;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;

import com.mirth.connect.donkey.model.channel.ConnectorProperties;
import com.mirth.connect.donkey.model.channel.DeployedState;
import com.mirth.connect.donkey.model.channel.SourceConnectorProperties;
import com.mirth.connect.donkey.model.channel.SourceConnectorPropertiesInterface;
import com.mirth.connect.donkey.server.Donkey;
import com.mirth.connect.donkey.server.data.DonkeyDao;
import com.mirth.connect.donkey.server.data.DonkeyDaoFactory;
import com.mirth.connect.donkey.server.event.EventDispatcher;
import com.mirth.connect.donkey.server.queue.SourceQueue;
import com.mirth.connect.donkey.testing.StaticOverride;

/**
 * A forced removeAllMessages stops a running channel to delete. If the delete or the commit
 * throws, the channel must still be restarted. See OpenIntegrationEngine/engine#702.
 */
public class ChannelRemoveAllMessagesFailureTest {

    private Channel startedChannel(DonkeyDao dao) throws Exception {
        ConnectorProperties properties = mock(ConnectorProperties.class, withSettings().extraInterfaces(SourceConnectorPropertiesInterface.class));
        when(((SourceConnectorPropertiesInterface) properties).getSourceConnectorProperties()).thenReturn(new SourceConnectorProperties());
        AtomicReference<DeployedState> sourceState = new AtomicReference<>(DeployedState.STOPPED);
        SourceConnector source = mock(SourceConnector.class);
        when(source.getConnectorProperties()).thenReturn(properties);
        when(source.getCurrentState()).thenAnswer(i -> sourceState.get());
        doAnswer(i -> {
            sourceState.set(DeployedState.STARTED);
            return null;
        }).when(source).start();
        doAnswer(i -> {
            sourceState.set(DeployedState.STOPPED);
            return null;
        }).when(source).stop();

        DonkeyDaoFactory daoFactory = mock(DonkeyDaoFactory.class);
        when(daoFactory.getDao()).thenReturn(dao);

        Channel channel = new Channel();
        channel.setChannelId("c");
        channel.setProcessLock(mock(ChannelProcessLock.class));
        channel.setSourceQueue(mock(SourceQueue.class));
        channel.setSourceConnector(source);
        channel.setDaoFactory(daoFactory);
        channel.start(null);
        return channel;
    }

    @Test
    public void forcedRemoveRestartsChannelWhenDeleteFails() throws Exception {
        Donkey donkey = mock(Donkey.class);
        when(donkey.getEventDispatcher()).thenReturn(mock(EventDispatcher.class));
        try (StaticOverride override = StaticOverride.install(Donkey.class, "instance", donkey)) {
            DonkeyDao dao = mock(DonkeyDao.class);
            doThrow(new IllegalStateException("delete failed")).when(dao).deleteAllMessages("c");
            Channel channel = startedChannel(dao);

            try {
                assertThrows(IllegalStateException.class, () -> channel.removeAllMessages(true, false));

                assertEquals(DeployedState.STARTED, channel.getCurrentState());
            } finally {
                channel.stop();
            }
        }
    }

    @Test
    public void forcedRemoveRestartsChannelWhenCommitFails() throws Exception {
        Donkey donkey = mock(Donkey.class);
        when(donkey.getEventDispatcher()).thenReturn(mock(EventDispatcher.class));
        try (StaticOverride override = StaticOverride.install(Donkey.class, "instance", donkey)) {
            DonkeyDao dao = mock(DonkeyDao.class);
            doThrow(new IllegalStateException("commit failed")).when(dao).commit();
            Channel channel = startedChannel(dao);

            try {
                assertThrows(IllegalStateException.class, () -> channel.removeAllMessages(true, false));

                assertEquals(DeployedState.STARTED, channel.getCurrentState());
            } finally {
                channel.stop();
            }
        }
    }

    @Test
    public void forcedRemoveStillRestartsChannelWhenDeleteSucceeds() throws Exception {
        Donkey donkey = mock(Donkey.class);
        when(donkey.getEventDispatcher()).thenReturn(mock(EventDispatcher.class));
        try (StaticOverride override = StaticOverride.install(Donkey.class, "instance", donkey)) {
            DonkeyDao dao = mock(DonkeyDao.class);
            Channel channel = startedChannel(dao);

            try {
                channel.removeAllMessages(true, false);

                assertEquals(DeployedState.STARTED, channel.getCurrentState());
                verify(dao).deleteAllMessages("c");
            } finally {
                channel.stop();
            }
        }
    }
}
