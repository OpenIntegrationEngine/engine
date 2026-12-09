// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.server.channel;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.stubbing.Answer;

import com.mirth.connect.donkey.model.message.ConnectorMessage;
import com.mirth.connect.donkey.model.message.ContentType;
import com.mirth.connect.donkey.model.message.MessageContent;
import com.mirth.connect.donkey.model.message.Status;
import com.mirth.connect.donkey.server.data.DonkeyDao;
import com.mirth.connect.donkey.server.data.DonkeyDaoFactory;
import com.mirth.connect.donkey.server.message.DataType;
import com.mirth.connect.donkey.server.queue.DestinationQueue;
import com.mirth.connect.donkey.test.util.TestDispatcherProperties;

public class DestinationChainTest {

    private static final String CHANNEL_ID = "channel-id";
    private static final String CHANNEL_NAME = "channel name";
    private static final long MESSAGE_ID = 5L;
    private static final int CHAIN_ID = 7;

    private DonkeyDao dao;
    private DonkeyDaoFactory daoFactory;
    private StorageSettings storageSettings;
    private DestinationChainProvider provider;
    private Map<Integer, DestinationConnector> connectors;

    @Before
    public void setUp() throws Exception {
        dao = mock(DonkeyDao.class);
        daoFactory = mock(DonkeyDaoFactory.class);
        when(daoFactory.getDao()).thenReturn(dao);

        storageSettings = new StorageSettings();

        provider = new DestinationChainProvider();
        provider.setChannelId(CHANNEL_ID);
        provider.setChainId(CHAIN_ID);
        provider.setDaoFactory(daoFactory);
        provider.setStorageSettings(storageSettings);

        connectors = new HashMap<Integer, DestinationConnector>();
        for (int metaDataId = 1; metaDataId <= 3; metaDataId++) {
            DestinationConnector connector = createConnector(metaDataId);
            connectors.put(metaDataId, connector);
            provider.addDestination(metaDataId, connector);
        }
    }

    @After
    public void clearInterrupt() {
        Thread.interrupted();
    }

    @Test
    public void callReturnsNullWithoutGettingDaoWhenMetaDataIdIsNotInChain() throws Exception {
        List<ConnectorMessage> result = chainFor(createMessage(99, Status.RECEIVED)).call();

        assertNull(result);
        verify(daoFactory, never()).getDao();
    }

    @Test
    public void callStartingAtSecondDestinationSkipsEarlierOnes() throws Exception {
        List<ConnectorMessage> result = chainFor(createMessage(2, Status.RECEIVED)).call();

        assertEquals(Arrays.asList(2, 3), metaDataIds(result));
        verify(connectors.get(1), never()).transform(any(), any(), any(), anyBoolean());
        verify(connectors.get(1), never()).process(any(), any(), any());
    }

    @Test
    public void callCreatesNextMessageForNextEnabledDestinationWhenOneIsDisabled() throws Exception {
        DestinationChain chain = chainFor(createMessage(1, Status.RECEIVED));
        chain.setEnabledMetaDataIds(Arrays.asList(1, 3));

        List<ConnectorMessage> result = chain.call();

        assertEquals(Arrays.asList(1, 3), metaDataIds(result));
        ArgumentCaptor<ConnectorMessage> inserted = ArgumentCaptor.forClass(ConnectorMessage.class);
        verify(dao).insertConnectorMessage(inserted.capture(), anyBoolean(), anyBoolean());
        assertEquals(3, inserted.getValue().getMetaDataId());
        verify(connectors.get(2), never()).transform(any(), any(), any(), anyBoolean());
    }

    @Test
    public void receivedMessageIsTransformedThenProcessedWhenSendWillBeAttempted() throws Exception {
        ConnectorMessage message = createMessage(1, Status.RECEIVED);

        chainFor(message).call();

        InOrder order = inOrder(connectors.get(1));
        order.verify(connectors.get(1)).transform(dao, message, Status.RECEIVED, true);
        order.verify(connectors.get(1)).process(dao, message, Status.RECEIVED);
    }

    @Test
    public void receivedMessageIsTransformedWhenSendWillBeAttemptedEvenIfQueueTransforms() throws Exception {
        DestinationConnector connector = connectors.get(1);
        when(connector.includeFilterTransformerInQueue()).thenReturn(true);
        ConnectorMessage message = createMessage(1, Status.RECEIVED);

        chainFor(message).call();

        verify(connector).transform(dao, message, Status.RECEIVED, true);
        verify(connector, never()).updateQueuedStatus(any(), any(), any());
    }

    @Test
    public void receivedMessageIsOnlyMarkedQueuedWhenSendIsNotAttemptedAndQueueTransforms() throws Exception {
        DestinationConnector connector = connectors.get(1);
        when(connector.willAttemptSend()).thenReturn(false);
        when(connector.includeFilterTransformerInQueue()).thenReturn(true);
        doAnswer(setStatus(Status.QUEUED)).when(connector).updateQueuedStatus(any(), any(), any());
        ConnectorMessage message = createMessage(1, Status.RECEIVED);

        List<ConnectorMessage> result = chainFor(message).call();

        verify(connector).updateQueuedStatus(dao, message, Status.RECEIVED);
        verify(connector, never()).transform(any(), any(), any(), anyBoolean());
        verify(connector, never()).process(any(), any(), any());
        verify(connector.getQueue()).add(message);
        assertEquals(Arrays.asList(1, 2, 3), metaDataIds(result));
    }

    @Test
    public void receivedMessageIsTransformedWhenSendIsNotAttemptedAndQueueDoesNotTransform() throws Exception {
        DestinationConnector connector = connectors.get(1);
        when(connector.willAttemptSend()).thenReturn(false);
        ConnectorMessage message = createMessage(1, Status.RECEIVED);

        chainFor(message).call();

        verify(connector).transform(dao, message, Status.RECEIVED, true);
        verify(connector, never()).updateQueuedStatus(any(), any(), any());
    }

    @Test
    public void transformErrorWithoutSentContentStopsChainAndCommitsOnce() throws Exception {
        DestinationConnector connector = connectors.get(1);
        doAnswer(setStatus(Status.ERROR)).when(connector).transform(any(), any(), any(), anyBoolean());
        ConnectorMessage message = createMessage(1, Status.RECEIVED);

        List<ConnectorMessage> result = chainFor(message).call();

        assertEquals(Arrays.asList(1), metaDataIds(result));
        assertSame(message, result.get(0));
        verify(connector, never()).process(any(), any(), any());
        verify(dao, never()).insertConnectorMessage(any(), anyBoolean(), anyBoolean());
        verify(dao, times(1)).commit(true);
        verify(connectors.get(2), never()).transform(any(), any(), any(), anyBoolean());
    }

    @Test
    public void filteredMessageIsNotProcessedButChainContinues() throws Exception {
        DestinationConnector connector = connectors.get(1);
        doAnswer(setStatus(Status.FILTERED)).when(connector).transform(any(), any(), any(), anyBoolean());

        List<ConnectorMessage> result = chainFor(createMessage(1, Status.RECEIVED)).call();

        verify(connector, never()).process(any(), any(), any());
        assertEquals(Arrays.asList(1, 2, 3), metaDataIds(result));
        verify(dao, times(2)).insertConnectorMessage(any(), anyBoolean(), anyBoolean());
    }

    @Test
    public void pendingMessageIsHandedToProcessPendingAndChainContinues() throws Exception {
        DestinationConnector connector = connectors.get(1);
        ConnectorMessage message = createMessage(1, Status.PENDING);

        List<ConnectorMessage> result = chainFor(message).call();

        verify(connector).processPendingConnectorMessage(dao, message);
        verify(connector, never()).transform(any(), any(), any(), anyBoolean());
        verify(connector, never()).process(any(), any(), any());
        assertEquals(Arrays.asList(1, 2, 3), metaDataIds(result));
    }

    @Test
    public void sentMessageIsNotPassedToAnyConnectorMethodButChainContinues() throws Exception {
        DestinationConnector connector = connectors.get(1);

        List<ConnectorMessage> result = chainFor(createMessage(1, Status.SENT)).call();

        verify(connector, never()).transform(any(), any(), any(), anyBoolean());
        verify(connector, never()).process(any(), any(), any());
        verify(connector, never()).processPendingConnectorMessage(any(), any());
        verify(connector, never()).updateQueuedStatus(any(), any(), any());
        assertEquals(Arrays.asList(1, 2, 3), metaDataIds(result));
    }

    @Test
    public void processFailureRollsBackThenMarksErrorAndStopsChain() throws Exception {
        RuntimeException failure = new IllegalStateException("boom");
        doThrow(failure).when(connectors.get(1)).process(any(), any(), any());
        ConnectorMessage message = createMessage(1, Status.RECEIVED);

        List<ConnectorMessage> result = chainFor(message).call();

        assertEquals(Status.ERROR, message.getStatus());
        assertEquals(failure.toString(), message.getProcessingError());
        InOrder order = inOrder(dao);
        order.verify(dao).rollback();
        order.verify(dao).updateStatus(message, Status.RECEIVED);
        order.verify(dao).updateErrors(message);
        order.verify(dao).commit(true);
        order.verify(dao).close();
        assertEquals(Arrays.asList(1), metaDataIds(result));
        verify(dao, never()).insertConnectorMessage(any(), anyBoolean(), anyBoolean());
        verify(connectors.get(2), never()).transform(any(), any(), any(), anyBoolean());
    }

    @Test
    public void pendingProcessingFailureUsesPendingAsPreviousStatus() throws Exception {
        doThrow(new IllegalStateException("boom")).when(connectors.get(1)).processPendingConnectorMessage(any(), any());
        ConnectorMessage message = createMessage(1, Status.PENDING);

        chainFor(message).call();

        verify(dao).updateStatus(message, Status.PENDING);
        assertEquals(Status.ERROR, message.getStatus());
    }

    @Test
    public void nextMessageIsCreatedFromNextConnectorAndInsertedWithStoreMapsAndStats() throws Exception {
        ConnectorMessage message = createMessage(1, Status.RECEIVED);
        AtomicReference<Status> statusWhenInserted = new AtomicReference<Status>();
        doAnswer(invocation -> {
            statusWhenInserted.compareAndSet(null, ((ConnectorMessage) invocation.getArgument(0)).getStatus());
            return null;
        }).when(dao).insertConnectorMessage(any(), anyBoolean(), anyBoolean());

        chainFor(message).call();

        ConnectorMessage next = firstInsertedMessage();
        assertEquals(Status.RECEIVED, statusWhenInserted.get());
        assertEquals(2, next.getMetaDataId());
        assertEquals("destination 2", next.getConnectorName());
        assertEquals(20, next.getOrderId());
        assertEquals(CHAIN_ID, next.getChainId());
        assertEquals(CHANNEL_ID, next.getChannelId());
        assertEquals(CHANNEL_NAME, next.getChannelName());
        assertEquals(MESSAGE_ID, next.getMessageId());
        assertEquals("server", next.getServerId());
        verify(dao).insertConnectorMessage(next, true, true);
    }

    @Test
    public void nextMessageRawContentUsesNextConnectorInboundDataTypeAndOriginalContent() throws Exception {
        ConnectorMessage message = createMessage(1, Status.RECEIVED);

        chainFor(message).call();

        MessageContent raw = firstInsertedMessage().getRaw();
        assertEquals(ContentType.RAW, raw.getContentType());
        assertEquals("raw content", raw.getContent());
        assertEquals("TYPE2", raw.getDataType());
        assertEquals(2, raw.getMetaDataId());
        assertEquals(MESSAGE_ID, raw.getMessageId());
        assertEquals(CHANNEL_ID, raw.getChannelId());
        assertTrue(raw.isEncrypted());
    }

    @Test
    public void nextMessageSharesSourceMapAndCopiesChannelAndResponseMaps() throws Exception {
        ConnectorMessage message = createMessage(1, Status.RECEIVED);
        Map<String, Object> sourceMap = message.getSourceMap();
        Map<String, Object> channelMap = message.getChannelMap();
        Map<String, Object> responseMap = message.getResponseMap();
        channelMap.put("channelKey", "channelValue");
        responseMap.put("responseKey", "responseValue");

        chainFor(message).call();

        ConnectorMessage next = firstInsertedMessage();
        assertSame(sourceMap, next.getSourceMap());
        assertNotSame(channelMap, next.getChannelMap());
        assertEquals(channelMap, next.getChannelMap());
        assertNotSame(responseMap, next.getResponseMap());
        assertEquals(responseMap, next.getResponseMap());
    }

    @Test
    public void nextMessageIsTheOneHandedToNextConnectorAndReturned() throws Exception {
        List<ConnectorMessage> result = chainFor(createMessage(1, Status.RECEIVED)).call();

        ConnectorMessage next = firstInsertedMessage();
        verify(connectors.get(2)).transform(dao, next, Status.RECEIVED, true);
        assertSame(next, result.get(1));
    }

    @Test
    public void lastDestinationCreatesNoNextMessage() throws Exception {
        List<ConnectorMessage> result = chainFor(createMessage(3, Status.RECEIVED)).call();

        assertEquals(Arrays.asList(3), metaDataIds(result));
        verify(dao, never()).insertConnectorMessage(any(), anyBoolean(), anyBoolean());
    }

    @Test
    public void nextMessageIsInsertedWithStoreMapsOffWhenStorageSettingsSayNoMaps() throws Exception {
        storageSettings.setStoreMaps(false);

        chainFor(createMessage(1, Status.RECEIVED)).call();

        ConnectorMessage next = firstInsertedMessage();
        verify(dao).insertConnectorMessage(next, false, true);
    }

    @Test
    public void commitHonoursDurableStorageSetting() throws Exception {
        storageSettings.setDurable(false);

        chainFor(createMessage(3, Status.RECEIVED)).call();

        verify(dao).commit(false);
        verify(dao, never()).commit(true);
    }

    @Test
    public void queuedMessageIsCommittedBeforeItIsAddedToQueue() throws Exception {
        DestinationConnector connector = connectors.get(3);
        doAnswer(setStatus(Status.QUEUED)).when(connector).process(any(), any(), any());
        ConnectorMessage message = createMessage(3, Status.RECEIVED);

        List<ConnectorMessage> result = chainFor(message).call();

        InOrder order = inOrder(dao, connector.getQueue());
        order.verify(dao).commit(true);
        order.verify(connector.getQueue()).add(message);
        assertEquals(Arrays.asList(3), metaDataIds(result));
    }

    @Test
    public void nonQueuedMessageIsCommittedAndNotAddedToQueue() throws Exception {
        chainFor(createMessage(3, Status.RECEIVED)).call();

        verify(dao).commit(true);
        verify(connectors.get(3).getQueue(), never()).add(any());
    }

    @Test
    public void eachDestinationCommitsAndClosesItsOwnDao() throws Exception {
        DonkeyDao dao2 = mock(DonkeyDao.class);
        DonkeyDao dao3 = mock(DonkeyDao.class);
        when(daoFactory.getDao()).thenReturn(dao, dao2, dao3);

        chainFor(createMessage(1, Status.RECEIVED)).call();

        for (DonkeyDao each : Arrays.asList(dao, dao2, dao3)) {
            InOrder order = inOrder(each);
            order.verify(each).commit(true);
            order.verify(each).close();
        }
    }

    @Test
    public void insertFailurePropagatesWithoutCommitClosesDaoAndRestoresThreadName() throws Exception {
        RuntimeException failure = new IllegalStateException("insert failed");
        doThrow(failure).when(dao).insertConnectorMessage(any(), anyBoolean(), anyBoolean());
        String originalName = Thread.currentThread().getName();

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> chainFor(createMessage(1, Status.RECEIVED)).call());

        assertSame(failure, e);

        verify(dao, never()).commit(anyBoolean());
        verify(dao, never()).updateStatus(any(), any());
        verify(dao).close();
        assertEquals(originalName, Thread.currentThread().getName());
    }

    @Test
    public void callRunsUnderChainThreadNameAndRestoresItAfterEachProcess() throws Exception {
        List<String> transformThreadNames = new ArrayList<String>();
        for (int metaDataId = 1; metaDataId <= 2; metaDataId++) {
            doAnswer(invocation -> {
                transformThreadNames.add(Thread.currentThread().getName());
                ((ConnectorMessage) invocation.getArgument(1)).setStatus(Status.QUEUED);
                return null;
            }).when(connectors.get(metaDataId)).transform(any(), any(), any(), anyBoolean());
        }
        String originalName = Thread.currentThread().getName();
        String chainName = "Destination Chain Thread on " + CHANNEL_ID + " < " + originalName;

        chainFor(createMessage(1, Status.RECEIVED)).call();

        assertEquals(Arrays.asList(chainName, chainName), transformThreadNames);
        assertEquals(originalName, Thread.currentThread().getName());
    }

    @Test
    public void interruptedThreadAbortsBeforeAnyDaoIsObtained() throws Exception {
        DestinationChain chain = chainFor(createMessage(1, Status.RECEIVED));
        Thread.currentThread().interrupt();

        assertThrows(InterruptedException.class, chain::call);

        verify(daoFactory, never()).getDao();
    }

    private DestinationChain chainFor(ConnectorMessage message) {
        DestinationChain chain = provider.getChain();
        chain.setMessage(message);
        return chain;
    }

    private ConnectorMessage firstInsertedMessage() {
        ArgumentCaptor<ConnectorMessage> captor = ArgumentCaptor.forClass(ConnectorMessage.class);
        verify(dao, atLeastOnce()).insertConnectorMessage(captor.capture(), anyBoolean(), anyBoolean());
        return captor.getAllValues().get(0);
    }

    private List<Integer> metaDataIds(List<ConnectorMessage> messages) {
        List<Integer> ids = new ArrayList<Integer>();
        for (ConnectorMessage message : messages) {
            ids.add(message.getMetaDataId());
        }
        return ids;
    }

    private Answer<Object> setStatus(Status status) {
        return invocation -> {
            ((ConnectorMessage) invocation.getArgument(1)).setStatus(status);
            return null;
        };
    }

    private ConnectorMessage createMessage(int metaDataId, Status status) {
        ConnectorMessage message = new ConnectorMessage(CHANNEL_ID, CHANNEL_NAME, MESSAGE_ID, metaDataId, "server", Calendar.getInstance(), status);
        message.setRaw(new MessageContent(CHANNEL_ID, MESSAGE_ID, metaDataId, ContentType.RAW, "raw content", "HL7V2", true));
        message.setSourceMap(new HashMap<String, Object>());
        message.setChannelMap(new HashMap<String, Object>());
        message.setResponseMap(new HashMap<String, Object>());
        return message;
    }

    private DestinationConnector createConnector(int metaDataId) throws Exception {
        DestinationConnector connector = mock(DestinationConnector.class);
        Channel channel = mock(Channel.class);
        when(channel.getName()).thenReturn(CHANNEL_NAME);
        DataType dataType = mock(DataType.class);
        when(dataType.getType()).thenReturn("TYPE" + metaDataId);

        when(connector.getOrderId()).thenReturn(metaDataId * 10);
        when(connector.getDestinationName()).thenReturn("destination " + metaDataId);
        when(connector.getInboundDataType()).thenReturn(dataType);
        when(connector.getConnectorProperties()).thenReturn(new TestDispatcherProperties());
        when(connector.getChannel()).thenReturn(channel);
        when(connector.getQueue()).thenReturn(mock(DestinationQueue.class));
        when(connector.willAttemptSend()).thenReturn(true);

        doAnswer(setStatus(Status.QUEUED)).when(connector).transform(any(), any(), any(), anyBoolean());
        doAnswer(setStatus(Status.SENT)).when(connector).process(any(), any(), any());
        return connector;
    }
}
