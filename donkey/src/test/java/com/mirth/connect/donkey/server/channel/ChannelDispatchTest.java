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
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.apache.commons.lang3.exception.ExceptionUtils;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import com.mirth.connect.donkey.model.channel.DeployedState;
import com.mirth.connect.donkey.model.event.ErrorEventType;
import com.mirth.connect.donkey.model.event.Event;
import com.mirth.connect.donkey.model.message.ConnectorMessage;
import com.mirth.connect.donkey.model.message.ContentType;
import com.mirth.connect.donkey.model.message.Message;
import com.mirth.connect.donkey.model.message.MessageContent;
import com.mirth.connect.donkey.model.message.RawMessage;
import com.mirth.connect.donkey.model.message.Response;
import com.mirth.connect.donkey.model.message.Status;
import com.mirth.connect.donkey.model.message.attachment.Attachment;
import com.mirth.connect.donkey.model.message.attachment.AttachmentException;
import com.mirth.connect.donkey.model.message.attachment.AttachmentHandler;
import com.mirth.connect.donkey.model.message.attachment.AttachmentHandlerProvider;
import com.mirth.connect.donkey.server.Constants;
import com.mirth.connect.donkey.server.Donkey;
import com.mirth.connect.donkey.server.channel.components.PostProcessor;
import com.mirth.connect.donkey.server.channel.components.PreProcessor;
import com.mirth.connect.donkey.server.data.DonkeyDao;
import com.mirth.connect.donkey.server.data.DonkeyDaoFactory;
import com.mirth.connect.donkey.server.event.ErrorEvent;
import com.mirth.connect.donkey.server.event.EventDispatcher;
import com.mirth.connect.donkey.server.message.DataType;
import com.mirth.connect.donkey.server.queue.DestinationQueue;
import com.mirth.connect.donkey.server.queue.SourceQueue;
import com.mirth.connect.donkey.testing.StaticOverride;

public class ChannelDispatchTest {

    private static final String CHANNEL_ID = "dispatch-test-channel-id";
    private static final long NEW_MESSAGE_ID = 42L;

    private StaticOverride donkeyOverride;
    private EventDispatcher eventDispatcher;
    private ChannelProcessLock processLock;
    private SourceQueue sourceQueue;
    private DestinationQueue destination1Queue;
    private DestinationQueue destination2Queue;
    private SourceConnector sourceConnector;
    private ResponseSelector responseSelector;
    private DonkeyDao dao;
    private Channel channel;

    @Before
    public void setUp() {
        Donkey donkey = mock(Donkey.class);
        eventDispatcher = mock(EventDispatcher.class);
        when(donkey.getEventDispatcher()).thenReturn(eventDispatcher);
        donkeyOverride = StaticOverride.install(Donkey.class, "instance", donkey);

        processLock = mock(ChannelProcessLock.class);
        sourceQueue = mock(SourceQueue.class);
        destination1Queue = mock(DestinationQueue.class);
        destination2Queue = mock(DestinationQueue.class);
        responseSelector = mock(ResponseSelector.class);

        channel = new Channel();
        channel.setChannelId(CHANNEL_ID);
        channel.setName("dispatch-test");
        channel.setServerId("server-1");
        channel.setProcessLock(processLock);
        channel.setSourceQueue(sourceQueue);
        channel.setResponseSelector(responseSelector);

        sourceConnector = mock(SourceConnector.class);
        when(sourceConnector.getInboundDataType()).thenReturn(mock(DataType.class));
        channel.setSourceConnector(sourceConnector);

        DestinationChainProvider chainProvider = new DestinationChainProvider();
        chainProvider.addDestination(1, destination(1, destination1Queue));
        chainProvider.addDestination(2, destination(2, destination2Queue));
        channel.addDestinationChainProvider(chainProvider);

        dao = mock(DonkeyDao.class);
        when(dao.getNextMessageId(CHANNEL_ID)).thenReturn(NEW_MESSAGE_ID);
        DonkeyDaoFactory daoFactory = mock(DonkeyDaoFactory.class);
        when(daoFactory.getDao()).thenReturn(dao);
        channel.setDaoFactory(daoFactory);

        channel.updateCurrentState(DeployedState.STARTED);
        clearInvocations(eventDispatcher);
    }

    @After
    public void tearDown() {
        Thread.interrupted();
        donkeyOverride.close();
    }

    private static DestinationConnector destination(int metaDataId, DestinationQueue queue) {
        DestinationConnector destination = mock(DestinationConnector.class);
        when(destination.getMetaDataId()).thenReturn(metaDataId);
        when(destination.getQueue()).thenReturn(queue);
        return destination;
    }

    private PostProcessor useRespondAfterProcessing() throws Exception {
        when(sourceConnector.isRespondAfterProcessing()).thenReturn(true);
        when(sourceConnector.getFilterTransformerExecutor()).thenReturn(mock(FilterTransformerExecutor.class));
        when(sourceConnector.getMetaDataReplacer()).thenReturn(mock(MetaDataReplacer.class));
        channel.setPreProcessor(mock(PreProcessor.class));
        PostProcessor postProcessor = mock(PostProcessor.class);
        channel.setPostProcessor(postProcessor);
        return postProcessor;
    }

    private void useAttachmentHandler(AttachmentHandler handler) {
        AttachmentHandlerProvider provider = mock(AttachmentHandlerProvider.class);
        when(provider.canExtractAttachments()).thenReturn(true);
        when(provider.getHandler()).thenReturn(handler);
        channel.setAttachmentHandlerProvider(provider);
    }

    private ConnectorMessage storedSourceMessage() {
        ArgumentCaptor<ConnectorMessage> captor = ArgumentCaptor.forClass(ConnectorMessage.class);
        verify(dao).insertConnectorMessage(captor.capture(), anyBoolean(), anyBoolean());
        return captor.getValue();
    }

    private static boolean causedBy(Throwable throwable, Throwable cause) {
        return ExceptionUtils.getThrowableList(throwable).contains(cause);
    }

    @Test
    public void rejectsTheMessageAsStoppedWhenTheChannelIsStopped() throws Exception {
        channel.updateCurrentState(DeployedState.STOPPED);

        ChannelException e = assertThrows(ChannelException.class, () -> channel.dispatchRawMessage(new RawMessage("x"), false));

        assertTrue(e.isStopped());
        verify(processLock, never()).acquire();
        verify(dao, never()).insertMessage(any(Message.class));
    }

    @Test
    public void rejectsANonBatchMessageWhenTheChannelIsStopping() throws Exception {
        channel.updateCurrentState(DeployedState.STOPPING);

        ChannelException e = assertThrows(ChannelException.class, () -> channel.dispatchRawMessage(new RawMessage("x"), false));

        assertTrue(e.isStopped());
        verify(processLock, never()).acquire();
        verify(dao, never()).insertMessage(any(Message.class));
    }

    @Test
    public void acceptsABatchMessageWhenTheChannelIsStopping() throws Exception {
        channel.updateCurrentState(DeployedState.STOPPING);

        DispatchResult result = channel.dispatchRawMessage(new RawMessage("x"), true);

        assertEquals(NEW_MESSAGE_ID, result.getMessageId());
        verify(sourceQueue).add(any(ConnectorMessage.class));
    }

    @Test
    public void rejectsABatchMessageOnceTheChannelIsShuttingDown() throws Exception {
        channel.updateCurrentState(DeployedState.STOPPING);
        Field shuttingDown = Channel.class.getDeclaredField("shuttingDown");
        shuttingDown.setAccessible(true);
        shuttingDown.setBoolean(channel, true);

        assertThrows(ChannelException.class, () -> channel.dispatchRawMessage(new RawMessage("x"), true));

        verify(processLock, never()).acquire();
        verify(dao, never()).insertMessage(any(Message.class));
        verify(sourceQueue, never()).add(any(ConnectorMessage.class));
    }

    @Test
    public void insertsANewMessageWithTheIdFromTheDaoAndTheOriginalId() throws Exception {
        RawMessage raw = new RawMessage("x");
        raw.setOriginalMessageId(7L);

        DispatchResult result = channel.dispatchRawMessage(raw, false);

        ArgumentCaptor<Message> captor = ArgumentCaptor.forClass(Message.class);
        verify(dao).insertMessage(captor.capture());
        Message message = captor.getValue();
        assertEquals(Long.valueOf(NEW_MESSAGE_ID), message.getMessageId());
        assertEquals(Long.valueOf(7L), message.getOriginalId());
        assertEquals(channel.getChannelId(), message.getChannelId());
        assertEquals("server-1", message.getServerId());
        assertEquals(NEW_MESSAGE_ID, result.getMessageId());
        assertEquals(NEW_MESSAGE_ID, storedSourceMessage().getMessageId());
    }

    @Test
    public void storesTheRawContentOfTheSourceMessageAsReceived() throws Exception {
        channel.dispatchRawMessage(new RawMessage("hello"), false);

        ConnectorMessage sourceMessage = storedSourceMessage();
        assertEquals(0, sourceMessage.getMetaDataId());
        assertEquals(Status.RECEIVED, sourceMessage.getStatus());
        assertEquals("hello", sourceMessage.getRaw().getContent());
        ArgumentCaptor<MessageContent> content = ArgumentCaptor.forClass(MessageContent.class);
        verify(dao).insertMessageContent(content.capture());
        assertSame(sourceMessage.getRaw(), content.getValue());
        assertEquals(ContentType.RAW, content.getValue().getContentType());
    }

    @Test
    public void doesNotStoreRawContentWhenStoreRawIsOff() throws Exception {
        channel.getStorageSettings().setStoreRaw(false);

        channel.dispatchRawMessage(new RawMessage("hello"), false);

        verify(dao, never()).insertMessageContent(any(MessageContent.class));
        assertEquals("hello", storedSourceMessage().getRaw().getContent());
    }

    @Test
    public void storesBinaryRawContentAsBase64() throws Exception {
        channel.dispatchRawMessage(new RawMessage(new byte[] { 1, 2, 3 }), false);

        assertEquals("AQID", storedSourceMessage().getRaw().getContent());
    }

    @Test
    public void sourceMapIsUnmodifiableAndKeepsTheRawMessageEntries() throws Exception {
        Map<String, Object> sourceMap = new HashMap<String, Object>();
        sourceMap.put("remoteAddress", "10.0.0.1");

        channel.dispatchRawMessage(new RawMessage("x", null, sourceMap), false);

        Map<String, Object> stored = storedSourceMessage().getSourceMap();
        assertEquals("10.0.0.1", stored.get("remoteAddress"));
        assertThrows(UnsupportedOperationException.class, () -> stored.put("other", "value"));
        assertFalse(sourceMap.containsKey(Constants.DESTINATION_SET_KEY));
    }

    @Test
    public void destinationSetDefaultsToEveryDestinationInTheChannel() throws Exception {
        channel.dispatchRawMessage(new RawMessage("x"), false);

        assertEquals(Arrays.asList(1, 2), new ArrayList<Object>((Set<?>) storedSourceMessage().getSourceMap().get(Constants.DESTINATION_SET_KEY)));
    }

    @Test
    public void destinationSetIsTheDestinationsNamedByTheRawMessage() throws Exception {
        channel.dispatchRawMessage(new RawMessage("x", Collections.singletonList(2)), false);

        assertEquals(Collections.singleton(2), storedSourceMessage().getSourceMap().get(Constants.DESTINATION_SET_KEY));
    }

    @Test
    public void firstMessageOfABatchGetsItsOwnIdAsTheBatchId() throws Exception {
        Map<String, Object> sourceMap = new HashMap<String, Object>();
        sourceMap.put(Constants.BATCH_SEQUENCE_ID_KEY, 1);

        channel.dispatchRawMessage(new RawMessage("x", null, sourceMap), true);

        assertEquals(NEW_MESSAGE_ID, storedSourceMessage().getSourceMap().get(Constants.BATCH_ID_KEY));
    }

    @Test
    public void laterMessagesOfABatchGetNoBatchId() throws Exception {
        Map<String, Object> sourceMap = new HashMap<String, Object>();
        sourceMap.put(Constants.BATCH_SEQUENCE_ID_KEY, 2);

        channel.dispatchRawMessage(new RawMessage("x", null, sourceMap), true);

        assertFalse(storedSourceMessage().getSourceMap().containsKey(Constants.BATCH_ID_KEY));
    }

    @Test
    public void rawDurableStoresMapsEvenWhenStoreMapsIsOff() throws Exception {
        channel.getStorageSettings().setStoreMaps(false);
        channel.getStorageSettings().setRawDurable(true);

        channel.dispatchRawMessage(new RawMessage("x"), false);

        verify(dao).insertConnectorMessage(any(ConnectorMessage.class), eq(true), eq(true));
    }

    @Test
    public void doesNotStoreMapsWhenStoreMapsAndRawDurableAreOff() throws Exception {
        channel.getStorageSettings().setStoreMaps(false);
        channel.getStorageSettings().setRawDurable(false);

        channel.dispatchRawMessage(new RawMessage("x"), false);

        verify(dao).insertConnectorMessage(any(ConnectorMessage.class), eq(false), eq(true));
    }

    @Test
    public void commitsWithTheRawDurableSetting() throws Exception {
        channel.getStorageSettings().setRawDurable(false);
        channel.dispatchRawMessage(new RawMessage("x"), false);
        verify(dao).commit(false);

        channel.getStorageSettings().setRawDurable(true);
        channel.dispatchRawMessage(new RawMessage("x"), false);
        verify(dao).commit(true);
    }

    @Test
    public void attachmentHandlerReplacesTheRawContentAndStoresItsAttachments() throws Exception {
        Attachment attachment = new Attachment("1", new byte[0], "text/plain");
        AttachmentHandler handler = mock(AttachmentHandler.class);
        when(handler.nextAttachment()).thenReturn(attachment, (Attachment) null);
        when(handler.shutdown()).thenReturn("replaced");
        useAttachmentHandler(handler);
        RawMessage raw = new RawMessage("original");

        channel.dispatchRawMessage(raw, false);

        verify(handler).initialize(raw, channel);
        verify(dao).insertMessageAttachment(channel.getChannelId(), NEW_MESSAGE_ID, attachment);
        assertEquals("replaced", storedSourceMessage().getRaw().getContent());
    }

    @Test
    public void attachmentHandlerAttachmentsAreNotStoredWhenStoreAttachmentsIsOff() throws Exception {
        AttachmentHandler handler = mock(AttachmentHandler.class);
        when(handler.nextAttachment()).thenReturn(new Attachment("1", new byte[0], "text/plain"), (Attachment) null);
        when(handler.shutdown()).thenReturn("replaced");
        useAttachmentHandler(handler);
        channel.getStorageSettings().setStoreAttachments(false);

        channel.dispatchRawMessage(new RawMessage("original"), false);

        verify(dao, never()).insertMessageAttachment(anyString(), anyLong(), any(Attachment.class));
        assertEquals("replaced", storedSourceMessage().getRaw().getContent());
    }

    @Test
    public void attachmentHandlerFailureThrowsSendsAnErrorEventRollsBackAndReleasesTheLock() throws Exception {
        AttachmentException failure = new AttachmentException("bad attachment");
        AttachmentHandler handler = mock(AttachmentHandler.class);
        doThrow(failure).when(handler).initialize(any(RawMessage.class), any(Channel.class));
        useAttachmentHandler(handler);

        ChannelException e = assertThrows(ChannelException.class, () -> channel.dispatchRawMessage(new RawMessage("x"), false));

        assertFalse(e.isStopped());
        assertTrue(causedBy(e, failure));
        ArgumentCaptor<Event> event = ArgumentCaptor.forClass(Event.class);
        verify(eventDispatcher).dispatchEvent(event.capture());
        ErrorEvent errorEvent = (ErrorEvent) event.getValue();
        assertEquals(ErrorEventType.ATTACHMENT_HANDLER, errorEvent.getType());
        assertEquals(channel.getChannelId(), errorEvent.getChannelId());
        assertEquals(Long.valueOf(NEW_MESSAGE_ID), errorEvent.getMessageId());
        verify(dao).rollback();
        verify(dao, never()).commit(anyBoolean());
        verify(processLock).acquire();
        verify(processLock, times(1)).release();
    }

    @Test
    public void overwriteReusesTheOriginalIdAndDeletesTheOldRowsForEveryConnector() throws Exception {
        RawMessage raw = new RawMessage("x");
        raw.setOverwrite(true);
        raw.setOriginalMessageId(5L);

        DispatchResult result = channel.dispatchRawMessage(raw, false);

        Set<Integer> allConnectors = new HashSet<Integer>(Arrays.asList(0, 1, 2));
        String channelId = channel.getChannelId();
        verify(dao).deleteMessageStatistics(channelId, 5L, allConnectors);
        verify(dao).deleteMessageAttachments(channelId, 5L);
        verify(dao).deleteConnectorMessages(channelId, 5L, allConnectors);
        verify(dao).resetMessage(channelId, 5L);
        verify(dao, never()).getNextMessageId(anyString());
        verify(dao, never()).insertMessage(any(Message.class));
        assertEquals(5L, result.getMessageId());
        assertEquals(5L, storedSourceMessage().getMessageId());
    }

    @Test
    public void overwriteOnlyDeletesTheNamedDestinationsAndTheSource() throws Exception {
        RawMessage raw = new RawMessage("x", Collections.singletonList(2));
        raw.setOverwrite(true);
        raw.setOriginalMessageId(5L);

        channel.dispatchRawMessage(raw, false);

        Set<Integer> sourceAndDestination2 = new HashSet<Integer>(Arrays.asList(0, 2));
        verify(dao).deleteMessageStatistics(channel.getChannelId(), 5L, sourceAndDestination2);
        verify(dao).deleteConnectorMessages(channel.getChannelId(), 5L, sourceAndDestination2);
    }

    @Test
    public void overwriteOfAnImportedMessageKeepsItsStatistics() throws Exception {
        RawMessage raw = new RawMessage("x");
        raw.setOverwrite(true);
        raw.setImported(true);
        raw.setOriginalMessageId(5L);

        channel.dispatchRawMessage(raw, false);

        verify(dao, never()).deleteMessageStatistics(anyString(), anyLong(), anySet());
        verify(dao).deleteConnectorMessages(eq(channel.getChannelId()), eq(5L), anySet());
    }

    @Test
    public void overwriteWithoutAnOriginalIdInsertsANewMessage() throws Exception {
        RawMessage raw = new RawMessage("x");
        raw.setOverwrite(true);

        DispatchResult result = channel.dispatchRawMessage(raw, false);

        assertEquals(NEW_MESSAGE_ID, result.getMessageId());
        ArgumentCaptor<Message> inserted = ArgumentCaptor.forClass(Message.class);
        verify(dao).insertMessage(inserted.capture());
        assertEquals(Long.valueOf(NEW_MESSAGE_ID), inserted.getValue().getMessageId());
        verify(dao, never()).resetMessage(anyString(), anyLong());
        verify(dao, never()).deleteConnectorMessages(anyString(), anyLong(), anySet());
        verify(dao, never()).deleteMessageStatistics(anyString(), anyLong(), anySet());
        verify(dao, never()).deleteMessageAttachments(anyString(), anyLong());
        verifyNoInteractions(destination1Queue, destination2Queue);
    }

    @Test
    public void overwriteMarksTheMessageDeletedInTheDestinationQueuesOnceItIsQueued() throws Exception {
        RawMessage raw = new RawMessage("x");
        raw.setOverwrite(true);
        raw.setOriginalMessageId(5L);

        channel.dispatchRawMessage(raw, false);

        InOrder inOrder = inOrder(sourceQueue, destination1Queue, destination2Queue);
        inOrder.verify(sourceQueue).add(any(ConnectorMessage.class));
        inOrder.verify(destination1Queue).markAsDeleted(5L);
        inOrder.verify(destination2Queue).markAsDeleted(5L);
    }

    @Test
    public void overwriteMarksTheMessageDeletedInTheDestinationQueuesBeforeProcessing() throws Exception {
        PostProcessor postProcessor = useRespondAfterProcessing();
        RawMessage raw = new RawMessage("x");
        raw.setOverwrite(true);
        raw.setOriginalMessageId(5L);

        channel.dispatchRawMessage(raw, false);

        InOrder inOrder = inOrder(destination1Queue, destination2Queue, postProcessor);
        inOrder.verify(destination1Queue).markAsDeleted(5L);
        inOrder.verify(destination2Queue).markAsDeleted(5L);
        inOrder.verify(postProcessor).doPostProcess(any(Message.class));
    }

    @Test
    public void nonOverwriteDoesNotTouchTheDestinationQueues() throws Exception {
        channel.dispatchRawMessage(new RawMessage("x"), false);

        verifyNoInteractions(destination1Queue, destination2Queue);
    }

    @Test
    public void queuedMessageIsAddedToTheSourceQueueAndTheLockIsReleasedOnce() throws Exception {
        DispatchResult result = channel.dispatchRawMessage(new RawMessage("x"), false);

        ConnectorMessage sourceMessage = storedSourceMessage();
        verify(sourceQueue).add(sourceMessage);
        verify(processLock).acquire();
        verify(processLock, times(1)).release();
        assertFalse(result.isLockAcquired());
        assertFalse(result.isMarkAsProcessed());
        assertNull(result.getProcessedMessage());
        assertNull(result.getChannelException());
    }

    @Test
    public void respondAfterProcessingReturnsTheProcessedMessageAndKeepsTheLockForTheCaller() throws Exception {
        useRespondAfterProcessing();

        DispatchResult result = channel.dispatchRawMessage(new RawMessage("x"), false);

        verify(processLock).acquire();
        verify(processLock, never()).release();
        verify(dao).commit(true);
        verify(sourceQueue, never()).add(any(ConnectorMessage.class));
        assertTrue(result.isLockAcquired());
        assertTrue(result.isMarkAsProcessed());
        assertNotNull(result.getProcessedMessage());
        assertEquals(NEW_MESSAGE_ID, result.getProcessedMessage().getMessageId().longValue());
        assertEquals(NEW_MESSAGE_ID, result.getMessageId());
        assertNull(result.getChannelException());
    }

    @Test
    public void selectedResponseIsReturnedWhenTheChannelCanRespond() throws Exception {
        Response response = mock(Response.class);
        when(responseSelector.canRespond()).thenReturn(true);
        when(responseSelector.getResponse(any(ConnectorMessage.class), any())).thenReturn(response);

        DispatchResult result = channel.dispatchRawMessage(new RawMessage("x"), false);

        ConnectorMessage sourceMessage = storedSourceMessage();
        verify(responseSelector).getResponse(sourceMessage, null);
        assertSame(response, result.getSelectedResponse());
        assertNull(result.getResponseError());
    }

    @Test
    public void responseSelectorFailureIsReturnedAsAResponseErrorInsteadOfThrown() throws Exception {
        when(responseSelector.canRespond()).thenReturn(true);
        when(responseSelector.getResponse(any(ConnectorMessage.class), any())).thenThrow(new IllegalStateException("no response available"));

        DispatchResult result = channel.dispatchRawMessage(new RawMessage("x"), false);

        assertEquals(NEW_MESSAGE_ID, result.getMessageId());
        assertNull(result.getSelectedResponse());
        assertTrue(result.getResponseError().contains("no response available"));
        verify(sourceQueue).add(any(ConnectorMessage.class));
    }

    @Test
    public void failureBeforeThePersistThrowsRollsBackAndReleasesTheLock() throws Exception {
        IllegalStateException failure = new IllegalStateException("insert failed");
        doThrow(failure).when(dao).insertMessage(any(Message.class));

        ChannelException e = assertThrows(ChannelException.class, () -> channel.dispatchRawMessage(new RawMessage("x"), false));

        assertTrue(causedBy(e, failure));
        verify(dao).rollback();
        verify(dao, never()).commit(anyBoolean());
        verify(processLock, times(1)).release();
        verify(sourceQueue, never()).add(any(ConnectorMessage.class));
    }

    @Test
    public void failureBeforeThePersistReleasesTheLockWhenRespondingAfterProcessing() throws Exception {
        useRespondAfterProcessing();
        IllegalStateException failure = new IllegalStateException("insert failed");
        doThrow(failure).when(dao).insertMessage(any(Message.class));

        ChannelException e = assertThrows(ChannelException.class, () -> channel.dispatchRawMessage(new RawMessage("x"), false));

        assertTrue(causedBy(e, failure));
        verify(processLock, times(1)).release();
        verify(dao, never()).commit(anyBoolean());
    }

    @Test
    public void failureAfterThePersistReturnsAResultCarryingTheException() throws Exception {
        IllegalStateException failure = new IllegalStateException("queue full");
        doThrow(failure).when(sourceQueue).add(any(ConnectorMessage.class));

        DispatchResult result = channel.dispatchRawMessage(new RawMessage("x"), false);

        assertEquals(NEW_MESSAGE_ID, result.getMessageId());
        assertNotNull(result.getChannelException());
        assertTrue(causedBy(result.getChannelException(), failure));
        assertNull(result.getProcessedMessage());
        assertFalse(result.isLockAcquired());
        verify(dao).commit(true);
        verify(dao, never()).rollback();
        verify(processLock, times(1)).release();
    }

    @Test
    public void interruptAfterTheLockIsTakenIsRejectedAsStoppedAndReleasesTheLock() throws Exception {
        Thread.currentThread().interrupt();

        ChannelException e = assertThrows(ChannelException.class, () -> channel.dispatchRawMessage(new RawMessage("x"), false));

        assertTrue(e.isStopped());
        assertTrue(e.getCause() instanceof InterruptedException);
        verify(processLock).acquire();
        verify(dao, never()).insertMessage(any(Message.class));
        verify(processLock, times(1)).release();
    }

    @Test
    public void interruptWhileWaitingForTheLockIsRejectedAsStoppedAndNeverReleasesTheLock() throws Exception {
        doThrow(new InterruptedException("halted")).when(processLock).acquire();

        ChannelException e = assertThrows(ChannelException.class, () -> channel.dispatchRawMessage(new RawMessage("x"), false));

        assertTrue(e.isStopped());
        verify(processLock, never()).release();
        verify(dao, never()).insertMessage(any(Message.class));
    }

    @Test
    public void failureCausedByAnInterruptIsRejectedAsStopped() throws Exception {
        InterruptedException interruption = new InterruptedException("halted");
        doThrow(new Error(interruption)).when(dao).insertMessage(any(Message.class));

        ChannelException e = assertThrows(ChannelException.class, () -> channel.dispatchRawMessage(new RawMessage("x"), false));

        assertTrue(e.isStopped());
        assertSame(interruption, e.getCause());
    }

    @Test
    public void failureCausedByAChannelExceptionRethrowsThatChannelException() throws Exception {
        ChannelException original = new ChannelException(true);
        doThrow(new Error(original)).when(dao).insertMessage(any(Message.class));

        ChannelException e = assertThrows(ChannelException.class, () -> channel.dispatchRawMessage(new RawMessage("x"), false));

        assertSame(original, e);
    }

    @Test
    public void dispatchThreadIsNamedAfterTheChannelDuringDispatchAndRestoredAfter() throws Exception {
        AtomicReference<String> nameDuringDispatch = new AtomicReference<String>();
        doAnswerCaptureThreadName(nameDuringDispatch);

        ThreadDispatch dispatch = dispatchOnThreadNamed("worker", new RawMessage("x"));

        assertNull(dispatch.failure);
        assertEquals("Channel Dispatch Thread on dispatch-test (" + CHANNEL_ID + ") < worker", nameDuringDispatch.get());
        assertEquals("worker", dispatch.threadNameAfter);
    }

    @Test
    public void dispatchThreadAlreadyNamedWithTheChannelIdIsNotRenamedWithTheChannelAgain() throws Exception {
        AtomicReference<String> nameDuringDispatch = new AtomicReference<String>();
        doAnswerCaptureThreadName(nameDuringDispatch);
        String workerName = "worker " + channel.getChannelId();

        ThreadDispatch dispatch = dispatchOnThreadNamed(workerName, new RawMessage("x"));

        assertNull(dispatch.failure);
        assertEquals("Channel Dispatch Thread < " + workerName, nameDuringDispatch.get());
        assertEquals(workerName, dispatch.threadNameAfter);
    }

    @Test
    public void dispatchThreadNameIsRestoredWhenTheDispatchFails() throws Exception {
        doThrow(new IllegalStateException("insert failed")).when(dao).insertMessage(any(Message.class));

        ThreadDispatch dispatch = dispatchOnThreadNamed("worker", new RawMessage("x"));

        assertNotNull(dispatch.failure);
        assertEquals("worker", dispatch.threadNameAfter);
    }

    private void doAnswerCaptureThreadName(AtomicReference<String> captured) {
        doAnswer(invocation -> {
            captured.set(Thread.currentThread().getName());
            return null;
        }).when(dao).insertMessage(any(Message.class));
    }

    private static class ThreadDispatch {
        private final String threadNameAfter;
        private final ChannelException failure;

        private ThreadDispatch(String threadNameAfter, ChannelException failure) {
            this.threadNameAfter = threadNameAfter;
            this.failure = failure;
        }
    }

    private ThreadDispatch dispatchOnThreadNamed(String threadName, RawMessage raw) throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> new Thread(runnable, threadName));
        try {
            return executor.submit(() -> {
                ChannelException failure = null;
                try {
                    channel.dispatchRawMessage(raw, false);
                } catch (ChannelException e) {
                    failure = e;
                }
                return new ThreadDispatch(Thread.currentThread().getName(), failure);
            }).get(10, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }
    }
}
