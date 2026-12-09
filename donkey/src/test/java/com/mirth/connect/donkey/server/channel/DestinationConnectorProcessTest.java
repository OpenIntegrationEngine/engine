// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.server.channel;

import static java.util.Arrays.asList;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.LinkedList;
import java.util.List;
import java.util.Queue;

import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import com.mirth.connect.donkey.model.DonkeyException;
import com.mirth.connect.donkey.model.channel.ConnectorProperties;
import com.mirth.connect.donkey.model.channel.DestinationConnectorProperties;
import com.mirth.connect.donkey.model.channel.MetaDataColumn;
import com.mirth.connect.donkey.model.channel.MetaDataColumnType;
import com.mirth.connect.donkey.model.event.ErrorEventType;
import com.mirth.connect.donkey.model.event.Event;
import com.mirth.connect.donkey.model.message.ConnectorMessage;
import com.mirth.connect.donkey.model.message.ContentType;
import com.mirth.connect.donkey.model.message.MessageContent;
import com.mirth.connect.donkey.model.message.Response;
import com.mirth.connect.donkey.model.message.Status;
import com.mirth.connect.donkey.server.data.DonkeyDao;
import com.mirth.connect.donkey.server.data.DonkeyDaoFactory;
import com.mirth.connect.donkey.server.event.ErrorEvent;
import com.mirth.connect.donkey.server.event.EventDispatcher;
import com.mirth.connect.donkey.server.message.DataType;
import com.mirth.connect.donkey.server.message.ResponseValidator;
import com.mirth.connect.donkey.server.queue.DestinationQueue;
import com.mirth.connect.donkey.test.util.TestDispatcherProperties;
import com.mirth.connect.donkey.util.Serializer;

public class DestinationConnectorProcessTest {

    private static final String CHANNEL_ID = "channel-id";
    private static final int META_DATA_ID = 1;
    private static final long MESSAGE_ID = 7L;

    private Channel channel;
    private Serializer serializer;
    private EventDispatcher eventDispatcher;
    private DonkeyDao dao;
    private DestinationQueue queue;
    private ResponseTransformerExecutor responseTransformerExecutor;
    private ResponseValidator responseValidator;
    private StorageSettings storageSettings;
    private TestDispatcherProperties properties;
    private DestinationConnectorProperties destinationProperties;
    private StubDestinationConnector connector;
    private ConnectorMessage message;

    @Before
    public void setUp() throws Exception {
        serializer = mock(Serializer.class);
        when(serializer.serialize(any())).thenReturn("<properties/>");
        when(serializer.serialize(any(Response.class))).thenReturn("<response/>");

        eventDispatcher = mock(EventDispatcher.class);

        SourceConnector sourceConnector = mock(SourceConnector.class);
        when(sourceConnector.getMetaDataReplacer()).thenReturn(new MetaDataReplacer());

        channel = mock(Channel.class);
        when(channel.getSerializer()).thenReturn(serializer);
        when(channel.getEventDispatcher()).thenReturn(eventDispatcher);
        when(channel.getProcessingThreads()).thenReturn(1);
        when(channel.getName()).thenReturn("channel-name");
        when(channel.getChannelId()).thenReturn(CHANNEL_ID);
        when(channel.getSourceConnector()).thenReturn(sourceConnector);
        when(channel.getMetaDataColumns()).thenReturn(Collections.emptyList());

        dao = mock(DonkeyDao.class);
        DonkeyDaoFactory daoFactory = mock(DonkeyDaoFactory.class);
        when(daoFactory.getDao()).thenReturn(dao);

        queue = mock(DestinationQueue.class);

        DataType inbound = mock(DataType.class);
        when(inbound.getType()).thenReturn("RAW");
        responseTransformerExecutor = mock(ResponseTransformerExecutor.class);
        when(responseTransformerExecutor.getInbound()).thenReturn(inbound);

        responseValidator = mock(ResponseValidator.class);

        storageSettings = new StorageSettings();

        properties = new TestDispatcherProperties();
        destinationProperties = properties.getDestinationConnectorProperties();
        destinationProperties.setRetryIntervalMillis(0);

        connector = new StubDestinationConnector();
        connector.setChannel(channel);
        connector.setChannelId(CHANNEL_ID);
        connector.setMetaDataId(META_DATA_ID);
        connector.setDestinationName("destination-name");
        connector.setConnectorProperties(properties);
        connector.setDaoFactory(daoFactory);
        connector.setStorageSettings(storageSettings);
        connector.setQueue(queue);
        connector.setResponseTransformerExecutor(responseTransformerExecutor);
        connector.setResponseValidator(responseValidator);

        message = new ConnectorMessage(CHANNEL_ID, "channel-name", MESSAGE_ID, META_DATA_ID, "server", Calendar.getInstance(), Status.RECEIVED);
    }

    @Test
    public void willAttemptSendIsFalseWhenSendFirstButQueueHoldsMessages() {
        destinationProperties.setQueueEnabled(true);
        destinationProperties.setSendFirst(true);
        when(queue.size()).thenReturn(1);

        assertFalse(connector.willAttemptSend());
    }

    @Test
    public void willAttemptSendIsFalseWhenSendFirstButQueueIsForced() {
        destinationProperties.setQueueEnabled(true);
        destinationProperties.setSendFirst(true);
        connector.setForceQueue(true);

        assertFalse(connector.willAttemptSend());
    }

    @Test
    public void willAttemptSendIsFalseWhenQueueHandlerDisallowsSendFirst() {
        destinationProperties.setQueueEnabled(true);
        destinationProperties.setSendFirst(true);
        QueueHandler queueHandler = mock(QueueHandler.class);
        when(queueHandler.allowSendFirst(connector)).thenReturn(false);
        when(channel.getQueueHandler()).thenReturn(queueHandler);

        assertFalse(connector.willAttemptSend());
    }

    @Test
    public void willAttemptSendIsTrueWhenQueueHandlerAllowsSendFirst() {
        destinationProperties.setQueueEnabled(true);
        destinationProperties.setSendFirst(true);
        QueueHandler queueHandler = mock(QueueHandler.class);
        when(queueHandler.allowSendFirst(connector)).thenReturn(true);
        when(channel.getQueueHandler()).thenReturn(queueHandler);

        assertTrue(connector.willAttemptSend());
    }

    @Test
    public void willAttemptSendIsTrueWhenSendFirstWithEmptyQueueAndNoQueueHandler() {
        destinationProperties.setQueueEnabled(true);
        destinationProperties.setSendFirst(true);

        assertTrue(connector.willAttemptSend());
    }

    @Test
    public void includeFilterTransformerInQueueRequiresQueueRegenerateAndInclude() {
        destinationProperties.setQueueEnabled(true);
        destinationProperties.setRegenerateTemplate(true);
        destinationProperties.setIncludeFilterTransformer(true);
        assertTrue(connector.includeFilterTransformerInQueue());

        destinationProperties.setIncludeFilterTransformer(false);
        assertFalse(connector.includeFilterTransformerInQueue());

        destinationProperties.setIncludeFilterTransformer(true);
        destinationProperties.setRegenerateTemplate(false);
        assertFalse(connector.includeFilterTransformerInQueue());

        destinationProperties.setRegenerateTemplate(true);
        destinationProperties.setQueueEnabled(false);
        assertFalse(connector.includeFilterTransformerInQueue());
    }

    @Test
    public void processQueuesWithoutSendingWhenSendFirstIsOff() throws Exception {
        destinationProperties.setQueueEnabled(true);
        destinationProperties.setSendFirst(false);

        connector.process(dao, message, Status.RECEIVED);

        assertEquals(0, connector.sendCount);
        assertEquals(Status.QUEUED, message.getStatus());
        Response queued = (Response) message.getResponseMap().get("d" + META_DATA_ID);
        assertEquals(Status.QUEUED, queued.getStatus());
        assertEquals("Message queued successfully", queued.getStatusMessage());
        verify(dao).updateResponseMap(message);
        verify(dao).updateStatus(message, Status.RECEIVED);
        verify(dao, never()).updateSendAttempts(any());
    }

    @Test
    public void processStoresSentContentBeforeQueueingMessage() throws Exception {
        destinationProperties.setQueueEnabled(true);
        destinationProperties.setSendFirst(false);

        connector.process(dao, message, Status.RECEIVED);

        ArgumentCaptor<MessageContent> inserted = ArgumentCaptor.forClass(MessageContent.class);
        InOrder order = inOrder(dao);
        order.verify(dao).insertMessageContent(inserted.capture());
        order.verify(dao).updateStatus(message, Status.RECEIVED);
        assertEquals(ContentType.SENT, inserted.getValue().getContentType());
        assertEquals("<properties/>", inserted.getValue().getContent());
        assertSame(inserted.getValue(), message.getSent());
    }

    @Test
    public void processSkipsSentContentWhenStoreSentIsOff() throws Exception {
        storageSettings.setStoreSent(false);
        connector.results.add(response(Status.SENT));

        connector.process(dao, message, Status.RECEIVED);

        assertNull(message.getSent());
        verify(dao, never()).insertMessageContent(argThat(content -> content.getContentType() == ContentType.SENT));
    }

    @Test
    public void processQueuedMessageSkipsResponseMapUpdateWhenStoreResponseMapIsOff() throws Exception {
        destinationProperties.setQueueEnabled(true);
        destinationProperties.setSendFirst(false);
        storageSettings.setStoreResponseMap(false);

        connector.process(dao, message, Status.RECEIVED);

        assertEquals(Status.QUEUED, message.getStatus());
        verify(dao, never()).updateResponseMap(any());
        verify(dao).updateStatus(message, Status.RECEIVED);
    }

    @Test
    public void processStopsRetryingAfterRetryCountIsExhausted() throws Exception {
        destinationProperties.setRetryCount(2);
        connector.results.add(response(Status.ERROR));
        connector.results.add(response(Status.ERROR));
        connector.results.add(response(Status.ERROR));
        connector.results.add(response(Status.SENT));

        connector.process(dao, message, Status.RECEIVED);

        assertEquals(3, connector.sendCount);
        assertEquals(3, message.getSendAttempts());
        assertEquals(Status.ERROR, message.getStatus());
        verify(dao, times(1)).updateSendAttempts(message);
        verify(dao).updateStatus(message, Status.RECEIVED);
    }

    @Test
    public void processStopsRetryingOnceSendSucceeds() throws Exception {
        destinationProperties.setRetryCount(2);
        connector.results.add(response(Status.ERROR));
        connector.results.add(response(Status.SENT));
        connector.results.add(response(Status.ERROR));

        connector.process(dao, message, Status.RECEIVED);

        assertEquals(2, connector.sendCount);
        assertEquals(2, message.getSendAttempts());
        assertEquals(Status.SENT, message.getStatus());
        verify(dao, times(1)).updateSendAttempts(message);
    }

    @Test
    public void processTurnsQueuedResponseIntoErrorWhenQueueIsDisabled() throws Exception {
        connector.results.add(response(Status.QUEUED));

        connector.process(dao, message, Status.RECEIVED);

        assertEquals(1, connector.sendCount);
        assertEquals(Status.ERROR, message.getStatus());
    }

    @Test
    public void processTurnsFilteredResponseIntoError() throws Exception {
        connector.results.add(response(Status.FILTERED));

        connector.process(dao, message, Status.RECEIVED);

        assertEquals(Status.ERROR, message.getStatus());
        assertEquals(Status.ERROR, ((Response) message.getResponseMap().get("d" + META_DATA_ID)).getStatus());
    }

    @Test
    public void processKeepsMessageQueuedAndMarksAttemptedFirstWhenSendFirstFailsToSend() throws Exception {
        destinationProperties.setQueueEnabled(true);
        destinationProperties.setSendFirst(true);
        destinationProperties.setRetryCount(1);
        connector.results.add(response(Status.QUEUED));
        connector.results.add(response(Status.QUEUED));

        connector.process(dao, message, Status.RECEIVED);

        assertEquals(2, connector.sendCount);
        assertEquals(Status.QUEUED, message.getStatus());
        assertTrue(message.isAttemptedFirst());
        verify(dao).updateStatus(message, Status.RECEIVED);
    }

    @Test
    public void processDoesNotMarkAttemptedFirstWhenSendFirstSucceeds() throws Exception {
        destinationProperties.setQueueEnabled(true);
        destinationProperties.setSendFirst(true);
        connector.results.add(response(Status.SENT));

        connector.process(dao, message, Status.RECEIVED);

        assertEquals(Status.SENT, message.getStatus());
        assertFalse(message.isAttemptedFirst());
    }

    @Test
    public void processSendsAndRecordsThePropertiesPreparedByReplaceConnectorProperties() throws Exception {
        connector.results.add(response(Status.SENT));

        connector.process(dao, message, Status.RECEIVED);

        assertEquals(1, connector.replacedProperties.size());
        assertEquals(1, connector.receivedProperties.size());
        assertSame(connector.replacedProperties.get(0), connector.receivedProperties.get(0));
        assertSame(connector.replacedProperties.get(0), message.getSentProperties());
    }

    @Test
    public void processDispatchesResponseValidationErrorEventWhenValidatorRejectsSentResponse() throws Exception {
        Response sent = response(Status.SENT);
        sent.setValidate(true);
        connector.results.add(sent);
        Response rejected = new Response(Status.ERROR, "", "validation failed");
        when(responseValidator.validate(sent, message)).thenReturn(rejected);

        connector.process(dao, message, Status.RECEIVED);

        ArgumentCaptor<Event> events = ArgumentCaptor.forClass(Event.class);
        verify(eventDispatcher).dispatchEvent(events.capture());
        ErrorEvent event = (ErrorEvent) events.getValue();
        assertEquals(ErrorEventType.RESPONSE_VALIDATION, event.getType());
        assertEquals(CHANNEL_ID, event.getChannelId());
        assertEquals(Integer.valueOf(META_DATA_ID), event.getMetaDataId());
        assertEquals(Long.valueOf(MESSAGE_ID), event.getMessageId());
        assertEquals("validation failed", event.getCustomMessage());
        assertEquals(Status.ERROR, message.getStatus());
    }

    @Test
    public void processCountsValidationFailureAsFailedAttemptAndRetries() throws Exception {
        destinationProperties.setRetryCount(1);
        Response first = response(Status.SENT);
        first.setValidate(true);
        connector.results.add(first);
        connector.results.add(response(Status.SENT));
        when(responseValidator.validate(first, message)).thenReturn(new Response(Status.ERROR, "", "rejected"));

        connector.process(dao, message, Status.RECEIVED);

        assertEquals(2, connector.sendCount);
        assertEquals(Status.SENT, message.getStatus());
    }

    @Test
    public void processDoesNotDispatchEventWhenValidatorAcceptsResponse() throws Exception {
        Response sent = response(Status.SENT);
        sent.setValidate(true);
        connector.results.add(sent);
        when(responseValidator.validate(sent, message)).thenReturn(sent);

        connector.process(dao, message, Status.RECEIVED);

        verify(responseValidator).validate(sent, message);
        verify(eventDispatcher, never()).dispatchEvent(any());
        assertEquals(Status.SENT, message.getStatus());
    }

    @Test
    public void processSkipsValidatorWhenResponseDoesNotRequestValidation() throws Exception {
        connector.results.add(response(Status.SENT));

        connector.process(dao, message, Status.RECEIVED);

        verify(responseValidator, never()).validate(any(), any());
    }

    @Test
    public void processSkipsValidatorWhenValidatedResponseIsNotSent() throws Exception {
        Response errored = response(Status.ERROR);
        errored.setValidate(true);
        connector.results.add(errored);

        connector.process(dao, message, Status.RECEIVED);

        verify(responseValidator, never()).validate(any(), any());
    }

    @Test
    public void processInsertsResponseContentUsingInboundTypeWhenMessageHasNoResponse() throws Exception {
        connector.results.add(response(Status.SENT));

        connector.process(dao, message, Status.RECEIVED);

        ArgumentCaptor<MessageContent> inserted = ArgumentCaptor.forClass(MessageContent.class);
        verify(dao, times(2)).insertMessageContent(inserted.capture());
        MessageContent responseContent = inserted.getAllValues().get(1);
        assertEquals(ContentType.RESPONSE, responseContent.getContentType());
        assertEquals("<response/>", responseContent.getContent());
        assertEquals("RAW", responseContent.getDataType());
        assertEquals(MESSAGE_ID, responseContent.getMessageId());
        assertSame(responseContent, message.getResponse());
        verify(dao, never()).storeMessageContent(any());
    }

    @Test
    public void processStoresResponseContentWhenMessageAlreadyHasResponse() throws Exception {
        MessageContent existing = new MessageContent(CHANNEL_ID, MESSAGE_ID, META_DATA_ID, ContentType.RESPONSE, "<old/>", "RAW", false);
        message.setResponse(existing);
        connector.results.add(response(Status.SENT));

        connector.process(dao, message, Status.RECEIVED);

        ArgumentCaptor<MessageContent> stored = ArgumentCaptor.forClass(MessageContent.class);
        verify(dao).storeMessageContent(stored.capture());
        assertEquals(ContentType.RESPONSE, stored.getValue().getContentType());
        assertEquals("<response/>", stored.getValue().getContent());
        verify(dao, never()).insertMessageContent(argThat(content -> content.getContentType() == ContentType.RESPONSE));
    }

    @Test
    public void processDoesNotStoreResponseContentWhenStoreResponseIsOff() throws Exception {
        storageSettings.setStoreResponse(false);
        connector.results.add(response(Status.SENT));

        connector.process(dao, message, Status.RECEIVED);

        assertNull(message.getResponse());
        verify(dao, never()).insertMessageContent(argThat(content -> content.getContentType() == ContentType.RESPONSE));
        verify(dao, never()).storeMessageContent(any());
    }

    @Test
    public void processMarksMessagePendingAndCommitsBeforeRunningActiveResponseTransformer() throws Exception {
        storageSettings.setDurable(false);
        connector.results.add(response(Status.SENT));
        when(responseTransformerExecutor.isActive(any())).thenReturn(true);
        List<String> updates = new ArrayList<String>();
        doAnswer(invocation -> {
            ConnectorMessage updated = invocation.getArgument(0);
            updates.add(updated.getStatus() + " from " + invocation.getArgument(1));
            return null;
        }).when(dao).updateStatus(any(), any());

        connector.process(dao, message, Status.RECEIVED);

        InOrder order = inOrder(dao, responseTransformerExecutor);
        order.verify(dao).updateStatus(message, Status.RECEIVED);
        order.verify(dao).commit(false);
        order.verify(responseTransformerExecutor).runResponseTransformer(eq(dao), eq(message), any(Response.class), eq(false), eq(storageSettings), eq(serializer));
        order.verify(dao).updateStatus(message, Status.PENDING);
        assertEquals(asList("PENDING from RECEIVED", "SENT from PENDING"), updates);
    }

    @Test
    public void processDoesNotMarkMessagePendingWhenResponseTransformerIsInactive() throws Exception {
        connector.results.add(response(Status.SENT));

        connector.process(dao, message, Status.RECEIVED);

        verify(dao, times(1)).updateStatus(message, Status.RECEIVED);
        verify(dao, never()).commit(anyBoolean());
        assertEquals(Status.SENT, message.getStatus());
    }

    @Test
    public void processStoresResponseInResponseMapUnderDestinationKey() throws Exception {
        Response sent = new Response(Status.SENT, "ack", "ok");
        connector.results.add(sent);

        connector.process(dao, message, Status.RECEIVED);

        assertSame(sent, message.getResponseMap().get("d" + META_DATA_ID));
        verify(dao).updateMaps(message);
    }

    @Test
    public void processMarksMessageErroredWhenResponseTransformerThrows() throws Exception {
        connector.results.add(response(Status.SENT));
        doThrow(new DonkeyException("boom", "formatted boom")).when(responseTransformerExecutor).runResponseTransformer(any(), any(), any(), anyBoolean(), any(), any());

        connector.process(dao, message, Status.RECEIVED);

        assertEquals(Status.ERROR, message.getStatus());
        assertEquals("formatted boom", message.getProcessingError());
        assertFalse(message.getResponseMap().containsKey("d" + META_DATA_ID));
        verify(dao).updateStatus(message, Status.RECEIVED);
        verify(dao).updateErrors(message);
        verify(dao, never()).updateMaps(any());
    }

    @Test
    public void processAppendsTransformerErrorToExistingProcessingError() throws Exception {
        message.setProcessingError("earlier error");
        connector.results.add(response(Status.SENT));
        doThrow(new DonkeyException("boom", "formatted boom")).when(responseTransformerExecutor).runResponseTransformer(any(), any(), any(), anyBoolean(), any(), any());

        connector.process(dao, message, Status.RECEIVED);

        String separator = System.getProperty("line.separator");
        assertEquals("earlier error" + separator + separator + "formatted boom", message.getProcessingError());
    }

    @Test
    public void processRecordsNonBlankResponseErrorAsProcessingError() throws Exception {
        Response sent = response(Status.SENT);
        sent.setError("response error");
        connector.results.add(sent);

        connector.process(dao, message, Status.RECEIVED);

        assertEquals("response error", message.getProcessingError());
        verify(dao).updateErrors(message);
        assertEquals(Status.SENT, message.getStatus());
    }

    @Test
    public void processLeavesProcessingErrorEmptyWhenResponseErrorIsBlank() throws Exception {
        Response sent = response(Status.SENT);
        sent.setError("  ");
        connector.results.add(sent);

        connector.process(dao, message, Status.RECEIVED);

        assertNull(message.getProcessingError());
        verify(dao, never()).updateErrors(any());
    }

    @Test
    public void processPendingConnectorMessageRunsTransformerAndStoresResponseInMap() throws Exception {
        Response stored = new Response(Status.SENT, "ack", "ok");
        message.setStatus(Status.PENDING);
        message.setResponse(new MessageContent(CHANNEL_ID, MESSAGE_ID, META_DATA_ID, ContentType.RESPONSE, "<stored/>", "RAW", false));
        when(serializer.deserialize("<stored/>", Response.class)).thenReturn(stored);

        connector.processPendingConnectorMessage(dao, message);

        verify(responseTransformerExecutor).runResponseTransformer(dao, message, stored, false, storageSettings, serializer);
        assertSame(stored, message.getResponseMap().get("d" + META_DATA_ID));
        assertEquals(Status.SENT, message.getStatus());
        verify(dao).updateStatus(message, Status.PENDING);
        verify(dao).updateMaps(message);
    }

    @Test
    public void processPendingConnectorMessageWithoutResponseTransformerOnlyAppliesResponseStatus() throws Exception {
        Response stored = new Response(Status.SENT, "ack", "ok");
        message.setStatus(Status.PENDING);
        message.setResponse(new MessageContent(CHANNEL_ID, MESSAGE_ID, META_DATA_ID, ContentType.RESPONSE, "<stored/>", "RAW", false));
        when(serializer.deserialize("<stored/>", Response.class)).thenReturn(stored);
        connector.setResponseTransformerExecutor(null);

        connector.processPendingConnectorMessage(dao, message);

        assertEquals(Status.SENT, message.getStatus());
        assertFalse(message.getResponseMap().containsKey("d" + META_DATA_ID));
        verify(dao).updateStatus(message, Status.PENDING);
        verify(dao, never()).updateMaps(any());
    }

    @Test
    public void processPendingConnectorMessageStoresResponseErrorAsProcessingError() throws Exception {
        Response stored = new Response(Status.ERROR, "nack", "rejected");
        stored.setError("remote rejected the message");
        message.setStatus(Status.PENDING);
        message.setResponse(new MessageContent(CHANNEL_ID, MESSAGE_ID, META_DATA_ID, ContentType.RESPONSE, "<stored/>", "RAW", false));
        when(serializer.deserialize("<stored/>", Response.class)).thenReturn(stored);

        connector.processPendingConnectorMessage(dao, message);

        assertEquals("remote rejected the message", message.getProcessingError());
        verify(dao).updateErrors(message);
        assertEquals(Status.ERROR, message.getStatus());
    }

    @Test
    public void processPendingConnectorMessageStoresCustomMetaData() throws Exception {
        MetaDataColumn column = new MetaDataColumn("ORDER_ID", MetaDataColumnType.STRING, "orderId");
        when(channel.getMetaDataColumns()).thenReturn(Collections.singletonList(column));
        Response stored = new Response(Status.SENT, "ack", "ok");
        message.setStatus(Status.PENDING);
        message.getChannelMap().put("orderId", "1234");
        message.setResponse(new MessageContent(CHANNEL_ID, MESSAGE_ID, META_DATA_ID, ContentType.RESPONSE, "<stored/>", "RAW", false));
        when(serializer.deserialize("<stored/>", Response.class)).thenReturn(stored);

        connector.processPendingConnectorMessage(dao, message);

        assertEquals("1234", message.getMetaDataMap().get("ORDER_ID"));
        verify(dao).insertMetaData(message, Collections.singletonList(column));
    }

    @Test
    public void processPendingConnectorMessageUpdatesCustomMetaDataWhenMessageAlreadyHadSome() throws Exception {
        MetaDataColumn column = new MetaDataColumn("ORDER_ID", MetaDataColumnType.STRING, "orderId");
        when(channel.getMetaDataColumns()).thenReturn(Collections.singletonList(column));
        Response stored = new Response(Status.SENT, "ack", "ok");
        message.setStatus(Status.PENDING);
        message.getMetaDataMap().put("ORDER_ID", "old");
        message.getChannelMap().put("orderId", "1234");
        message.setResponse(new MessageContent(CHANNEL_ID, MESSAGE_ID, META_DATA_ID, ContentType.RESPONSE, "<stored/>", "RAW", false));
        when(serializer.deserialize("<stored/>", Response.class)).thenReturn(stored);

        connector.processPendingConnectorMessage(dao, message);

        assertEquals("1234", message.getMetaDataMap().get("ORDER_ID"));
        verify(dao).storeMetaData(message, Collections.singletonList(column));
        verify(dao, never()).insertMetaData(any(), any());
    }

    @Test
    public void processPendingConnectorMessageDoesNotStoreCustomMetaDataWhenStoreCustomMetaDataIsOff() throws Exception {
        storageSettings.setStoreCustomMetaData(false);
        MetaDataColumn column = new MetaDataColumn("ORDER_ID", MetaDataColumnType.STRING, "orderId");
        when(channel.getMetaDataColumns()).thenReturn(Collections.singletonList(column));
        Response stored = new Response(Status.SENT, "ack", "ok");
        message.setStatus(Status.PENDING);
        message.getChannelMap().put("orderId", "1234");
        message.setResponse(new MessageContent(CHANNEL_ID, MESSAGE_ID, META_DATA_ID, ContentType.RESPONSE, "<stored/>", "RAW", false));
        when(serializer.deserialize("<stored/>", Response.class)).thenReturn(stored);

        connector.processPendingConnectorMessage(dao, message);

        verify(dao, never()).insertMetaData(any(), any());
        verify(dao, never()).storeMetaData(any(), any());
    }

    @Test
    public void processPendingConnectorMessageDoesNotStoreEmptyCustomMetaData() throws Exception {
        MetaDataColumn column = new MetaDataColumn("ORDER_ID", MetaDataColumnType.STRING, "orderId");
        when(channel.getMetaDataColumns()).thenReturn(Collections.singletonList(column));
        Response stored = new Response(Status.SENT, "ack", "ok");
        message.setStatus(Status.PENDING);
        message.setResponse(new MessageContent(CHANNEL_ID, MESSAGE_ID, META_DATA_ID, ContentType.RESPONSE, "<stored/>", "RAW", false));
        when(serializer.deserialize("<stored/>", Response.class)).thenReturn(stored);

        connector.processPendingConnectorMessage(dao, message);

        assertTrue(message.getMetaDataMap().isEmpty());
        verify(dao, never()).insertMetaData(any(), any());
        verify(dao, never()).storeMetaData(any(), any());
    }

    @Test
    public void processPendingConnectorMessageSkipsMapsWhenStoreMapsIsOff() throws Exception {
        storageSettings.setStoreMaps(false);
        Response stored = new Response(Status.SENT, "ack", "ok");
        message.setStatus(Status.PENDING);
        message.setResponse(new MessageContent(CHANNEL_ID, MESSAGE_ID, META_DATA_ID, ContentType.RESPONSE, "<stored/>", "RAW", false));
        when(serializer.deserialize("<stored/>", Response.class)).thenReturn(stored);

        connector.processPendingConnectorMessage(dao, message);

        verify(dao, never()).updateMaps(any());
    }

    @Test
    public void processRecordsSendAndResponseDates() throws Exception {
        connector.results.add(response(Status.SENT));
        Calendar start = Calendar.getInstance();

        connector.process(dao, message, Status.RECEIVED);

        assertNotNull(message.getSendDate());
        assertNotNull(message.getResponseDate());
        assertFalse(message.getSendDate().before(start));
        assertFalse(message.getResponseDate().before(message.getSendDate()));
    }

    private static Response response(Status status) {
        return new Response(status, "response", "status message");
    }

    private static class StubDestinationConnector extends DestinationConnector {
        private final Queue<Response> results = new LinkedList<Response>();
        private final List<ConnectorProperties> replacedProperties = new ArrayList<ConnectorProperties>();
        private final List<ConnectorProperties> receivedProperties = new ArrayList<ConnectorProperties>();
        private int sendCount;

        @Override
        public void replaceConnectorProperties(ConnectorProperties connectorProperties, ConnectorMessage message) {
            replacedProperties.add(connectorProperties);
        }

        @Override
        public Response send(ConnectorProperties connectorProperties, ConnectorMessage message) {
            sendCount++;
            receivedProperties.add(connectorProperties);
            return results.remove();
        }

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
    }
}
