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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.HashSet;
import java.util.List;

import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

import com.mirth.connect.donkey.model.message.ConnectorMessage;
import com.mirth.connect.donkey.model.message.Message;
import com.mirth.connect.donkey.model.message.MessageContent;
import com.mirth.connect.donkey.model.message.Response;
import com.mirth.connect.donkey.model.message.Status;
import com.mirth.connect.donkey.server.Constants;
import com.mirth.connect.donkey.server.data.DonkeyDao;
import com.mirth.connect.donkey.server.data.DonkeyDaoFactory;
import com.mirth.connect.donkey.server.queue.SourceQueue;

public class RecoveryTaskDestinationTest {

    private static final String CHANNEL_ID = "recovery-channel-id";
    private static final String CHANNEL_NAME = "recovery-channel";
    private static final String SERVER_ID = "recovery-server-id";

    private Channel channel;
    private DonkeyDao dao;
    private SourceConnector sourceConnector;
    private ResponseSelector responseSelector;
    private List<DestinationChainProvider> providers;

    @Before
    public void setUp() {
        channel = mock(Channel.class);
        DonkeyDaoFactory daoFactory = mock(DonkeyDaoFactory.class);
        dao = mock(DonkeyDao.class);
        sourceConnector = mock(SourceConnector.class);
        responseSelector = mock(ResponseSelector.class);
        StorageSettings storageSettings = new StorageSettings();
        storageSettings.setMessageRecoveryEnabled(true);
        providers = new ArrayList<DestinationChainProvider>();

        when(channel.getName()).thenReturn(CHANNEL_NAME);
        when(channel.getChannelId()).thenReturn(CHANNEL_ID);
        when(channel.getServerId()).thenReturn(SERVER_ID);
        when(channel.getStorageSettings()).thenReturn(storageSettings);
        when(channel.getDaoFactory()).thenReturn(daoFactory);
        when(channel.getSourceConnector()).thenReturn(sourceConnector);
        when(channel.getSourceQueue()).thenReturn(mock(SourceQueue.class));
        when(channel.getDestinationChainProviders()).thenReturn(providers);
        when(channel.getResponseSelector()).thenReturn(responseSelector);
        when(daoFactory.getDao()).thenReturn(dao);
        when(dao.getMaxMessageId(CHANNEL_ID)).thenReturn(99L);
        when(sourceConnector.isRespondAfterProcessing()).thenReturn(true);
    }

    private RecoveryTask task() {
        return new RecoveryTask(channel);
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

    private static List<Integer> ids(Integer... ids) {
        return Arrays.asList(ids);
    }

    private DispatchResult capturedDispatchResult() {
        ArgumentCaptor<DispatchResult> captor = ArgumentCaptor.forClass(DispatchResult.class);
        verify(sourceConnector, times(1)).handleRecoveredResponse(captor.capture());
        return captor.getValue();
    }

    @Test
    public void receivedDestination_chainRunsWithEnabledIdsInChainOrderExcludingStoredOnes() throws Exception {
        DestinationChain chain = addChain(3, 1, 2);
        ConnectorMessage cm2 = connectorMessage(4, 2, Status.SENT);
        ConnectorMessage cm3 = connectorMessage(4, 3, Status.RECEIVED);
        unfinished(messageWithSource(4, cm2, cm3));

        task().call();

        verify(chain).setEnabledMetaDataIds(ids(3, 1));
        verify(chain).setMessage(cm3);
        verify(chain, times(1)).call();
    }

    @Test
    public void destinationSetInSourceMap_limitsEnabledIds() throws Exception {
        DestinationChain chain = addChain(1, 2, 3);
        ConnectorMessage cm3 = connectorMessage(4, 3, Status.RECEIVED);
        Message message = messageWithSource(4, cm3);
        message.getConnectorMessages().get(0).getSourceMap().put(Constants.DESTINATION_SET_KEY, new HashSet<Integer>(ids(3)));
        unfinished(message);

        task().call();

        verify(chain).setEnabledMetaDataIds(ids(3));
        verify(chain).setMessage(cm3);
    }

    @Test
    public void destinationOutsideSourceMapSet_isStillEnabledWhenItIsTheOneBeingRecovered() throws Exception {
        DestinationChain chain = addChain(1, 2, 3);
        ConnectorMessage cm2 = connectorMessage(4, 2, Status.RECEIVED);
        Message message = messageWithSource(4, cm2);
        message.getConnectorMessages().get(0).getSourceMap().put(Constants.DESTINATION_SET_KEY, new HashSet<Integer>(ids(3)));
        unfinished(message);

        task().call();

        verify(chain).setEnabledMetaDataIds(argThat(enabledIds -> enabledIds.contains(2)));
        verify(chain).setMessage(cm2);
        verify(chain, times(1)).call();
    }

    @Test
    public void pendingDestinationOfUnfinishedMessage_alsoRunsTheChain() throws Exception {
        DestinationChain chain = addChain(1, 2, 3);
        ConnectorMessage cm1 = connectorMessage(4, 1, Status.PENDING);
        unfinished(messageWithSource(4, cm1));

        task().call();

        verify(chain).setEnabledMetaDataIds(ids(1, 2, 3));
        verify(chain).setMessage(cm1);
        verify(chain, times(1)).call();
    }

    @Test
    public void sentDestination_neverRunsAChainAndItsResponseMapIsMergedIntoTheSource() throws Exception {
        DestinationChain chain = addChain(1, 2);
        ConnectorMessage sent1 = connectorMessage(4, 1, Status.SENT);
        sent1.getResponseMap().put("d1", "response-1");
        Message message = messageWithSource(4, sent1);
        unfinished(message);

        task().call();

        verify(chain, never()).call();
        verify(providers.get(0), never()).getChain();
        assertEquals("response-1", message.getConnectorMessages().get(0).getResponseMap().get("d1"));
        verify(channel).finishMessage(message, true);
    }

    @Test
    public void chainResults_areStoredInTheMessageAndTheirResponseMapsMergedIntoTheSource() throws Exception {
        DestinationChain chain = addChain(2, 3);
        ConnectorMessage received2 = connectorMessage(4, 2, Status.RECEIVED);
        ConnectorMessage result2 = connectorMessage(4, 2, Status.SENT);
        result2.getResponseMap().put("d2", "response-2");
        ConnectorMessage result3 = connectorMessage(4, 3, Status.SENT);
        result3.getResponseMap().put("d3", "response-3");
        Message message = messageWithSource(4, received2);
        unfinished(message);
        when(chain.call()).thenReturn(new ArrayList<ConnectorMessage>(Arrays.asList(result2, result3)));

        task().call();

        assertSame(result2, message.getConnectorMessages().get(2));
        assertSame(result3, message.getConnectorMessages().get(3));
        assertEquals("response-2", message.getConnectorMessages().get(0).getResponseMap().get("d2"));
        assertEquals("response-3", message.getConnectorMessages().get(0).getResponseMap().get("d3"));
    }

    @Test
    public void chainReturningNull_keepsStoredDestinationAndStillFinishesMessage() throws Exception {
        DestinationChain chain = addChain(1);
        ConnectorMessage cm1 = connectorMessage(4, 1, Status.RECEIVED);
        Message message = messageWithSource(4, cm1);
        unfinished(message);
        when(chain.call()).thenReturn(null);

        task().call();

        verify(chain, times(1)).call();
        assertSame(cm1, message.getConnectorMessages().get(1));
        verify(channel).finishMessage(message, true);
    }

    @Test
    public void onlyTheFirstProviderContainingTheMetaDataIdRunsItsChain() throws Exception {
        DestinationChain firstChain = addChain(1, 2);
        DestinationChain secondChain = addChain(2, 3);
        ConnectorMessage cm2 = connectorMessage(4, 2, Status.RECEIVED);
        unfinished(messageWithSource(4, cm2));

        task().call();

        verify(firstChain, times(1)).call();
        verify(secondChain, never()).call();
        verify(providers.get(1), never()).getChain();
    }

    @Test
    public void cannotRespond_finishesMessageAsProcessedWithoutRecoveredResponse() throws Exception {
        Message message = messageWithSource(4);
        unfinished(message);
        when(responseSelector.canRespond()).thenReturn(false);

        task().call();

        verify(channel, times(1)).finishMessage(message, true);
        verify(channel, never()).finishMessage(message, false);
        verify(sourceConnector, never()).handleRecoveredResponse(any(DispatchResult.class));
    }

    @Test
    public void canRespond_finishesMessageUnmarkedAndHandsTheSelectedResponseToTheSource() throws Exception {
        Message message = messageWithSource(4);
        unfinished(message);
        Response selected = new Response(Status.SENT, "selected");
        when(responseSelector.canRespond()).thenReturn(true);
        when(responseSelector.getResponse(message.getConnectorMessages().get(0), message)).thenReturn(selected);

        task().call();

        verify(channel, times(1)).finishMessage(message, false);
        verify(channel, never()).finishMessage(message, true);
        DispatchResult result = capturedDispatchResult();
        assertEquals(4L, result.getMessageId());
        assertSame(message, result.getProcessedMessage());
        assertSame(selected, result.getSelectedResponse());
        assertTrue(result.isMarkAsProcessed());
    }

    @Test
    public void canRespondWithResponseAlreadyStoredOnSource_doesNotSelectAnotherResponse() throws Exception {
        Message message = messageWithSource(4);
        message.getConnectorMessages().get(0).setResponse(new MessageContent());
        unfinished(message);
        when(responseSelector.canRespond()).thenReturn(true);

        task().call();

        verify(responseSelector, never()).getResponse(any(ConnectorMessage.class), any(Message.class));
        DispatchResult result = capturedDispatchResult();
        assertNull(result.getSelectedResponse());
        assertSame(message, result.getProcessedMessage());
        assertTrue(result.isMarkAsProcessed());
    }

    @Test
    public void canRespondWhenSelectingResponseThrows_dispatchResultCarriesTheStackTrace() throws Exception {
        Message message = messageWithSource(4);
        unfinished(message);
        when(responseSelector.canRespond()).thenReturn(true);
        when(responseSelector.getResponse(any(ConnectorMessage.class), any(Message.class))).thenThrow(new IllegalStateException("selector exploded"));

        task().call();

        verify(channel, times(1)).finishMessage(message, false);
        DispatchResult result = capturedDispatchResult();
        assertNull(result.getSelectedResponse());
        assertTrue(result.getResponseError(), result.getResponseError().contains("selector exploded"));
    }

    @Test
    public void pendingMessage_runsTheChainOnlyForItsOwnDestination() throws Exception {
        DestinationChain chain = addChain(1, 2, 3);
        ConnectorMessage cm2 = connectorMessage(4, 2, Status.PENDING);
        pending(message(4, cm2));

        task().call();

        verify(chain).setEnabledMetaDataIds(ids(2));
        verify(chain).setMessage(cm2);
        verify(chain, times(1)).call();
        verify(channel, never()).finishMessage(any(Message.class), anyBoolean());
    }
}
