/*
 * Copyright (c) Mirth Corporation. All rights reserved.
 *
 * http://www.mirthcorp.com
 *
 * The software in this package is published under the terms of the MPL license a copy of which has
 * been included with this distribution in the LICENSE.txt file.
 */

package com.mirth.connect.donkey.server.channel;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.List;

import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import com.mirth.connect.donkey.model.message.ConnectorMessage;
import com.mirth.connect.donkey.model.message.Message;
import com.mirth.connect.donkey.model.message.Status;
import com.mirth.connect.donkey.server.data.DonkeyDao;
import com.mirth.connect.donkey.server.data.DonkeyDaoFactory;
import com.mirth.connect.donkey.server.queue.SourceQueue;

public class RecoveryTaskTest {

    private static final String CHANNEL_ID = "recovery-channel-id";
    private static final String CHANNEL_NAME = "recovery-channel";
    private static final String SERVER_ID = "recovery-server-id";
    private static final long MAX_MESSAGE_ID = 99L;

    private Channel channel;
    private DonkeyDaoFactory daoFactory;
    private DonkeyDao dao;
    private SourceConnector sourceConnector;
    private SourceQueue sourceQueue;
    private StorageSettings storageSettings;
    private List<DestinationChainProvider> providers;

    @Before
    public void setUp() {
        channel = mock(Channel.class);
        daoFactory = mock(DonkeyDaoFactory.class);
        dao = mock(DonkeyDao.class);
        sourceConnector = mock(SourceConnector.class);
        sourceQueue = mock(SourceQueue.class);
        storageSettings = new StorageSettings();
        storageSettings.setMessageRecoveryEnabled(true);
        providers = new ArrayList<DestinationChainProvider>();

        when(channel.getName()).thenReturn(CHANNEL_NAME);
        when(channel.getChannelId()).thenReturn(CHANNEL_ID);
        when(channel.getServerId()).thenReturn(SERVER_ID);
        when(channel.getStorageSettings()).thenReturn(storageSettings);
        when(channel.getDaoFactory()).thenReturn(daoFactory);
        when(channel.getSourceConnector()).thenReturn(sourceConnector);
        when(channel.getSourceQueue()).thenReturn(sourceQueue);
        when(channel.getDestinationChainProviders()).thenReturn(providers);
        when(channel.getResponseSelector()).thenReturn(mock(ResponseSelector.class));
        when(daoFactory.getDao()).thenReturn(dao);
        when(dao.getMaxMessageId(CHANNEL_ID)).thenReturn(MAX_MESSAGE_ID);
        when(sourceConnector.isRespondAfterProcessing()).thenReturn(true);
    }

    private RecoveryTask task() {
        return new RecoveryTask(channel);
    }

    private void source(ConnectorMessage... messages) {
        when(dao.getConnectorMessages(anyString(), anyString(), anyInt(), any(Status.class), anyInt(), anyInt(), anyLong(), anyLong())).thenReturn(new ArrayList<ConnectorMessage>(Arrays.asList(messages)), new ArrayList<ConnectorMessage>());
    }

    private void unfinished(Message... messages) {
        when(dao.getUnfinishedMessages(anyString(), anyString(), anyInt(), anyLong())).thenReturn(new ArrayList<Message>(Arrays.asList(messages)), new ArrayList<Message>());
    }

    private void pending(Message... messages) {
        when(dao.getPendingConnectorMessages(anyString(), anyString(), anyInt(), anyLong())).thenReturn(new ArrayList<Message>(Arrays.asList(messages)), new ArrayList<Message>());
    }

    private DestinationChain addChain(Integer... metaDataIds) {
        DestinationChainProvider provider = mock(DestinationChainProvider.class);
        DestinationChain chain = mock(DestinationChain.class);
        when(provider.getMetaDataIds()).thenReturn(Arrays.asList(metaDataIds));
        when(provider.getChain()).thenReturn(chain);
        providers.add(provider);
        return chain;
    }

    private static ConnectorMessage connectorMessage(long messageId, int metaDataId, Status status) {
        return new ConnectorMessage(CHANNEL_ID, CHANNEL_NAME, messageId, metaDataId, SERVER_ID, Calendar.getInstance(), status);
    }

    private static Message message(long messageId, ConnectorMessage... connectorMessages) {
        Message message = new Message();
        message.setMessageId(messageId);
        message.setChannelId(CHANNEL_ID);
        message.setServerId(SERVER_ID);
        for (ConnectorMessage connectorMessage : connectorMessages) {
            message.getConnectorMessages().put(connectorMessage.getMetaDataId(), connectorMessage);
        }
        return message;
    }

    private static Message messageWithSource(long messageId, ConnectorMessage... destinations) {
        List<ConnectorMessage> all = new ArrayList<ConnectorMessage>();
        all.add(connectorMessage(messageId, 0, Status.RECEIVED));
        all.addAll(Arrays.asList(destinations));
        return message(messageId, all.toArray(new ConnectorMessage[0]));
    }

    @Test
    public void lowestIdAcrossSourcesIsRecoveredFirst() throws Exception {
        DestinationChain chain = addChain(1);
        ConnectorMessage source5 = connectorMessage(5, 0, Status.RECEIVED);
        Message unfinished3 = messageWithSource(3);
        Message pending7 = message(7, connectorMessage(7, 1, Status.PENDING));
        source(source5);
        unfinished(unfinished3);
        pending(pending7);

        task().call();

        InOrder order = inOrder(channel, chain);
        order.verify(channel).finishMessage(unfinished3, true);
        order.verify(channel).process(source5, true);
        order.verify(chain).call();
        verify(chain, times(1)).call();
    }

    @Test
    public void sameIdInUnfinishedAndPending_recoveredOnceAsUnfinished() throws Exception {
        DestinationChain chain = addChain(1);
        Message unfinished4 = messageWithSource(4, connectorMessage(4, 1, Status.PENDING));
        Message pending4 = message(4, connectorMessage(4, 1, Status.PENDING));
        unfinished(unfinished4);
        pending(pending4);

        task().call();

        verify(channel, times(1)).finishMessage(any(Message.class), anyBoolean());
        verify(channel).finishMessage(unfinished4, true);
        verify(chain, times(1)).call();
        verify(dao).getPendingConnectorMessages(CHANNEL_ID, SERVER_ID, 10, 0L);
        verify(dao).getPendingConnectorMessages(CHANNEL_ID, SERVER_ID, 10, 5L);
        verify(dao, times(2)).getPendingConnectorMessages(anyString(), anyString(), anyInt(), anyLong());
    }

    @Test
    public void pagingArgumentsAdvancePastTheLastPolledId() throws Exception {
        addChain(1);
        source(connectorMessage(10, 0, Status.RECEIVED));
        unfinished(messageWithSource(20), messageWithSource(21));
        pending(message(30, connectorMessage(30, 1, Status.PENDING)));

        task().call();

        verify(dao).getConnectorMessages(CHANNEL_ID, SERVER_ID, 0, Status.RECEIVED, 0, 1, 0L, MAX_MESSAGE_ID);
        verify(dao).getConnectorMessages(CHANNEL_ID, SERVER_ID, 0, Status.RECEIVED, 0, 100, 11L, MAX_MESSAGE_ID);
        verify(dao, times(2)).getConnectorMessages(anyString(), anyString(), anyInt(), any(Status.class), anyInt(), anyInt(), anyLong(), anyLong());
        verify(dao).getUnfinishedMessages(CHANNEL_ID, SERVER_ID, 10, 0L);
        verify(dao).getUnfinishedMessages(CHANNEL_ID, SERVER_ID, 10, 22L);
        verify(dao, times(2)).getUnfinishedMessages(anyString(), anyString(), anyInt(), anyLong());
        verify(dao).getPendingConnectorMessages(CHANNEL_ID, SERVER_ID, 10, 0L);
        verify(dao).getPendingConnectorMessages(CHANNEL_ID, SERVER_ID, 10, 31L);
        verify(dao, times(2)).getPendingConnectorMessages(anyString(), anyString(), anyInt(), anyLong());
    }

    @Test
    public void maxMessageIdIsQueriedOnceAndPassedToEverySourceQuery() throws Exception {
        source(connectorMessage(1, 0, Status.RECEIVED), connectorMessage(2, 0, Status.RECEIVED));

        task().call();

        verify(dao, times(1)).getMaxMessageId(CHANNEL_ID);
        ArgumentCaptor<Long> maxIds = ArgumentCaptor.forClass(Long.class);
        verify(dao, times(2)).getConnectorMessages(anyString(), anyString(), anyInt(), any(Status.class), anyInt(), anyInt(), anyLong(), maxIds.capture());
        assertEquals(Arrays.asList(MAX_MESSAGE_ID, MAX_MESSAGE_ID), maxIds.getAllValues());
    }

    @Test
    public void daoIsClosedOnEveryIteration() throws Exception {
        source(connectorMessage(1, 0, Status.RECEIVED));
        unfinished(messageWithSource(2));
        pending(message(3, connectorMessage(3, 1, Status.PENDING)));
        addChain(1);

        task().call();

        verify(daoFactory, times(4)).getDao();
        verify(dao, times(4)).close();
    }

    @Test
    public void daoIsClosedWhenAQueryThrows() throws Exception {
        RuntimeException failure = new RuntimeException("query failed");
        when(dao.getUnfinishedMessages(anyString(), anyString(), anyInt(), anyLong())).thenThrow(failure);

        RuntimeException thrown = assertThrows(RuntimeException.class, () -> task().call());

        assertSame(failure, thrown);
        verify(daoFactory, times(1)).getDao();
        verify(dao, times(1)).close();
    }

    @Test
    public void recoveryDisabled_nothingIsRecovered() throws Exception {
        storageSettings.setMessageRecoveryEnabled(false);
        DestinationChain chain = addChain(1);
        source(connectorMessage(1, 0, Status.RECEIVED));
        unfinished(messageWithSource(2));
        pending(message(3, connectorMessage(3, 1, Status.PENDING)));

        task().call();

        verify(channel, never()).process(any(ConnectorMessage.class), anyBoolean());
        verify(channel, never()).finishMessage(any(Message.class), anyBoolean());
        verify(chain, never()).call();
        verify(sourceQueue, never()).decrementSize();
        verify(daoFactory, times(1)).getDao();
        verify(dao, times(1)).close();
    }

    @Test
    public void sourceQueueEnabled_sourceMessageSkippedWhenOtherSubTasksAreComplete() throws Exception {
        when(sourceConnector.isRespondAfterProcessing()).thenReturn(false);
        source(connectorMessage(1, 0, Status.RECEIVED));

        task().call();

        verify(channel, never()).process(any(ConnectorMessage.class), anyBoolean());
        verify(sourceQueue, never()).decrementSize();
        verify(dao, times(1)).getConnectorMessages(anyString(), anyString(), anyInt(), any(Status.class), anyInt(), anyInt(), anyLong(), anyLong());
        verify(dao).getConnectorMessages(CHANNEL_ID, SERVER_ID, 0, Status.RECEIVED, 0, 1, 0L, MAX_MESSAGE_ID);
    }

    @Test
    public void sourceQueueEnabled_sourceMessageRecoveredWhenUnfinishedMessagesRemain() throws Exception {
        when(sourceConnector.isRespondAfterProcessing()).thenReturn(false);
        ConnectorMessage source1 = connectorMessage(1, 0, Status.RECEIVED);
        Message unfinished2 = messageWithSource(2);
        source(source1);
        unfinished(unfinished2);

        task().call();

        InOrder order = inOrder(channel, sourceQueue);
        order.verify(channel).process(source1, true);
        order.verify(sourceQueue).decrementSize();
        order.verify(channel).finishMessage(unfinished2, true);
        verify(sourceQueue, times(1)).decrementSize();
    }

    @Test
    public void respondAfterProcessing_sourceMessageRecoveredEvenWhenOtherSubTasksAreComplete() throws Exception {
        ConnectorMessage source1 = connectorMessage(1, 0, Status.RECEIVED);
        source(source1);

        task().call();

        verify(channel, times(1)).process(any(ConnectorMessage.class), anyBoolean());
        verify(channel).process(source1, true);
        verify(sourceQueue, times(1)).decrementSize();
    }

    @Test
    public void exceptionOnOneMessage_isSkippedAndNextMessageStillRecovered() throws Exception {
        Message unfinished1 = messageWithSource(1);
        Message unfinished2 = messageWithSource(2);
        unfinished(unfinished1, unfinished2);
        doThrow(new RuntimeException("cannot finish 1")).when(channel).finishMessage(eq(unfinished1), anyBoolean());

        task().call();

        verify(channel, times(1)).finishMessage(eq(unfinished1), anyBoolean());
        verify(channel, times(1)).finishMessage(unfinished2, true);
    }

    @Test
    public void interruptedExceptionFromProcess_abortsTheTask() throws Exception {
        ConnectorMessage source1 = connectorMessage(1, 0, Status.RECEIVED);
        ConnectorMessage source2 = connectorMessage(2, 0, Status.RECEIVED);
        source(source1, source2);
        InterruptedException interrupted = new InterruptedException("halted");
        doThrow(interrupted).when(channel).process(source1, true);

        InterruptedException thrown = assertThrows(InterruptedException.class, () -> task().call());

        assertSame(interrupted, thrown);
        verify(channel, never()).process(source2, true);
        verify(sourceQueue, never()).decrementSize();
        verify(dao, times(1)).close();
    }

    @Test
    public void threadAlreadyInterrupted_throwsBeforeOpeningTheDao() throws Exception {
        unfinished(messageWithSource(1));

        Thread.currentThread().interrupt();
        try {
            assertThrows(InterruptedException.class, () -> task().call());
        } finally {
            Thread.interrupted();
        }

        verify(daoFactory, never()).getDao();
        verify(channel, never()).finishMessage(any(Message.class), anyBoolean());
    }

    @Test
    public void threadIsRenamedDuringTheTaskAndRestoredAfterSuccess() throws Exception {
        String originalName = Thread.currentThread().getName();
        List<String> namesSeen = new ArrayList<String>();
        when(dao.getMaxMessageId(CHANNEL_ID)).thenAnswer(invocation -> {
            namesSeen.add(Thread.currentThread().getName());
            return 0L;
        });

        task().call();

        assertEquals(1, namesSeen.size());
        assertTrue(namesSeen.get(0), namesSeen.get(0).contains("Recovery Task Thread on " + CHANNEL_NAME + " (" + CHANNEL_ID + ")"));
        assertEquals(originalName, Thread.currentThread().getName());
    }

    @Test
    public void threadNameIsRestoredAfterTheTaskThrows() throws Exception {
        String originalName = Thread.currentThread().getName();
        List<String> namesSeen = new ArrayList<String>();
        when(dao.getUnfinishedMessages(anyString(), anyString(), anyInt(), anyLong())).thenAnswer(invocation -> {
            namesSeen.add(Thread.currentThread().getName());
            throw new IllegalStateException("query failed");
        });

        assertThrows(IllegalStateException.class, () -> task().call());

        assertEquals(1, namesSeen.size());
        assertTrue(namesSeen.get(0), namesSeen.get(0).contains("Recovery Task Thread on " + CHANNEL_NAME + " (" + CHANNEL_ID + ")"));
        assertEquals(originalName, Thread.currentThread().getName());
    }
}
