// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.server.channel;

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;

import org.junit.Test;

import com.mirth.connect.donkey.model.message.ConnectorMessage;
import com.mirth.connect.donkey.model.message.Message;
import com.mirth.connect.donkey.model.message.Status;
import com.mirth.connect.donkey.server.data.DonkeyDao;
import com.mirth.connect.donkey.server.data.DonkeyDaoFactory;
import com.mirth.connect.donkey.server.queue.SourceQueue;

/**
 * A message that is both unfinished and pending must be recovered once, whatever its id. The ids
 * are boxed Longs, so an == comparison only held for ids from -128 to 127. See
 * OpenIntegrationEngine/engine#700.
 */
public class RecoveryTaskMessageIdTest {

    @Test
    public void messageBothUnfinishedAndPendingRunsDestinationChainOnce() throws Exception {
        assertDestinationChainRunsOnce(1000);
    }

    @Test
    public void smallMessageIdStillRunsDestinationChainOnce() throws Exception {
        assertDestinationChainRunsOnce(5);
    }

    private static void assertDestinationChainRunsOnce(long messageId) throws Exception {
        DestinationChain chain = mock(DestinationChain.class);
        DestinationChainProvider provider = mock(DestinationChainProvider.class);
        when(provider.getMetaDataIds()).thenReturn(List.of(1));
        when(provider.getChain()).thenReturn(chain);

        DonkeyDao dao = mock(DonkeyDao.class);
        DonkeyDaoFactory daoFactory = mock(DonkeyDaoFactory.class);
        when(daoFactory.getDao()).thenReturn(dao);
        when(dao.getMaxMessageId("c")).thenReturn(messageId);
        when(dao.getUnfinishedMessages(anyString(), anyString(), anyInt(), anyLong())).thenReturn(list(message(messageId, 0, 1)), new ArrayList<>());
        when(dao.getPendingConnectorMessages(anyString(), anyString(), anyInt(), anyLong())).thenReturn(list(message(messageId, 1)), new ArrayList<>());

        StorageSettings storageSettings = new StorageSettings();
        storageSettings.setMessageRecoveryEnabled(true);

        Channel channel = mock(Channel.class);
        when(channel.getChannelId()).thenReturn("c");
        when(channel.getServerId()).thenReturn("s");
        when(channel.getStorageSettings()).thenReturn(storageSettings);
        when(channel.getDaoFactory()).thenReturn(daoFactory);
        when(channel.getSourceConnector()).thenReturn(mock(SourceConnector.class));
        when(channel.getSourceQueue()).thenReturn(mock(SourceQueue.class));
        when(channel.getDestinationChainProviders()).thenReturn(List.of(provider));
        when(channel.getResponseSelector()).thenReturn(mock(ResponseSelector.class));

        new RecoveryTask(channel).call();

        verify(chain, times(1)).call();
    }

    private static Message message(long messageId, int... metaDataIds) {
        Message message = new Message();
        message.setMessageId(messageId);
        for (int metaDataId : metaDataIds) {
            Status status = metaDataId == 0 ? Status.RECEIVED : Status.PENDING;
            message.getConnectorMessages().put(metaDataId, new ConnectorMessage("c", "n", messageId, metaDataId, "s", Calendar.getInstance(), status));
        }
        return message;
    }

    private static List<Message> list(Message message) {
        List<Message> list = new ArrayList<>();
        list.add(message);
        return list;
    }
}
