// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.server.channel;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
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
import static org.mockito.Mockito.withSettings;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import com.mirth.connect.donkey.model.DonkeyException;
import com.mirth.connect.donkey.model.channel.ConnectorProperties;
import com.mirth.connect.donkey.model.channel.DeployedState;
import com.mirth.connect.donkey.model.channel.SourceConnectorProperties;
import com.mirth.connect.donkey.model.channel.SourceConnectorPropertiesInterface;
import com.mirth.connect.donkey.model.event.ErrorEventType;
import com.mirth.connect.donkey.model.event.Event;
import com.mirth.connect.donkey.model.message.ConnectorMessage;
import com.mirth.connect.donkey.model.message.ContentType;
import com.mirth.connect.donkey.model.message.Message;
import com.mirth.connect.donkey.model.message.MessageContent;
import com.mirth.connect.donkey.model.message.MessageSerializerException;
import com.mirth.connect.donkey.model.message.Response;
import com.mirth.connect.donkey.model.message.Status;
import com.mirth.connect.donkey.server.Constants;
import com.mirth.connect.donkey.server.Donkey;
import com.mirth.connect.donkey.server.channel.components.PostProcessor;
import com.mirth.connect.donkey.server.channel.components.PreProcessor;
import com.mirth.connect.donkey.server.data.DonkeyDao;
import com.mirth.connect.donkey.server.data.DonkeyDaoFactory;
import com.mirth.connect.donkey.server.event.ErrorEvent;
import com.mirth.connect.donkey.server.event.EventDispatcher;
import com.mirth.connect.donkey.server.message.DataType;
import com.mirth.connect.donkey.server.queue.SourceQueue;
import com.mirth.connect.donkey.testing.StaticOverride;
import com.mirth.connect.donkey.util.SerializerProvider;

public class ChannelProcessTest {

    private static final String CHANNEL_ID = "channel-process-test";
    private static final String CHANNEL_NAME = "Process Test Channel";
    private static final String SERVER_ID = "server-1";
    private static final String ENCODED_CONTENT = "encoded-content";

    private interface ChainBehavior {
        List<ConnectorMessage> call(ConnectorMessage startMessage) throws InterruptedException;
    }

    private static class RecordingChainProvider extends DestinationChainProvider {
        private volatile ChainBehavior behavior = start -> new ArrayList<ConnectorMessage>(Collections.singletonList(start));
        private volatile Thread callThread;
        private volatile ConnectorMessage startMessage;
        private volatile List<Integer> enabledMetaDataIdsAtCall;
        private final AtomicInteger calls = new AtomicInteger();

        @Override
        public DestinationChain getChain() {
            return new RecordingChain(this);
        }
    }

    private static class RecordingChain extends DestinationChain {
        private final RecordingChainProvider provider;
        private ConnectorMessage message;

        RecordingChain(RecordingChainProvider provider) {
            super(provider);
            this.provider = provider;
        }

        @Override
        public void setMessage(ConnectorMessage message) {
            super.setMessage(message);
            this.message = message;
        }

        @Override
        public List<ConnectorMessage> call() throws InterruptedException {
            provider.calls.incrementAndGet();
            provider.callThread = Thread.currentThread();
            provider.startMessage = message;
            provider.enabledMetaDataIdsAtCall = new ArrayList<Integer>(getEnabledMetaDataIds());
            return provider.behavior.call(message);
        }
    }

    private StaticOverride donkeyOverride;
    private EventDispatcher eventDispatcher;
    private DonkeyDaoFactory daoFactory;
    private DonkeyDao dao;
    private SourceQueue sourceQueue;
    private FilterTransformerExecutor sourceExecutor;
    private PreProcessor preProcessor;
    private PostProcessor postProcessor;
    private Channel channel;

    @Before
    public void setUp() throws Exception {
        Donkey donkey = mock(Donkey.class);
        eventDispatcher = mock(EventDispatcher.class);
        when(donkey.getEventDispatcher()).thenReturn(eventDispatcher);
        donkeyOverride = StaticOverride.install(Donkey.class, "instance", donkey);

        channel = new Channel();
        channel.setChannelId(CHANNEL_ID);
        channel.setName(CHANNEL_NAME);
        channel.setServerId(SERVER_ID);
        channel.setProcessLock(mock(ChannelProcessLock.class));

        sourceQueue = mock(SourceQueue.class);
        channel.setSourceQueue(sourceQueue);

        sourceExecutor = mock(FilterTransformerExecutor.class);
        SourceConnector sourceConnector = mock(SourceConnector.class);
        ConnectorProperties sourceProperties = mock(ConnectorProperties.class, withSettings().extraInterfaces(SourceConnectorPropertiesInterface.class));
        when(((SourceConnectorPropertiesInterface) sourceProperties).getSourceConnectorProperties()).thenReturn(mock(SourceConnectorProperties.class));
        when(sourceConnector.getConnectorProperties()).thenReturn(sourceProperties);
        when(sourceConnector.getInboundDataType()).thenReturn(new DataType("SOURCE", null, null));
        when(sourceConnector.getFilterTransformerExecutor()).thenReturn(sourceExecutor);
        when(sourceConnector.getMetaDataReplacer()).thenReturn(mock(MetaDataReplacer.class));
        when(sourceConnector.getSourceName()).thenReturn("Source");
        when(sourceConnector.isRespondAfterProcessing()).thenReturn(true);
        channel.setSourceConnector(sourceConnector);

        preProcessor = mock(PreProcessor.class);
        postProcessor = mock(PostProcessor.class);
        channel.setPreProcessor(preProcessor);
        channel.setPostProcessor(postProcessor);

        dao = mock(DonkeyDao.class);
        daoFactory = mock(DonkeyDaoFactory.class);
        when(daoFactory.getDao()).thenReturn(dao);
        when(daoFactory.getDao(any(SerializerProvider.class))).thenReturn(dao);
        channel.setDaoFactory(daoFactory);

        channel.start(Collections.<Integer> emptySet());
        clearInvocations(daoFactory, dao, sourceQueue, eventDispatcher);
    }

    @After
    public void tearDown() throws Exception {
        Thread.interrupted();
        try {
            if (channel.getCurrentState() != DeployedState.STOPPED) {
                channel.stop();
            }
        } finally {
            donkeyOverride.close();
        }
    }

    @Test
    public void process_rejectsANonSourceOrNonReceivedMessage() throws Exception {
        ConnectorMessage destinationMessage = new ConnectorMessage(CHANNEL_ID, CHANNEL_NAME, 1L, 1, SERVER_ID, Calendar.getInstance(), Status.RECEIVED);
        ConnectorMessage transformedSource = sourceMessage(2L);
        transformedSource.setStatus(Status.TRANSFORMED);

        RuntimeException first = assertThrows(RuntimeException.class, () -> channel.process(destinationMessage, false));
        RuntimeException second = assertThrows(RuntimeException.class, () -> channel.process(transformedSource, false));

        assertTrue(first.getMessage().contains("invalid state"));
        assertTrue(second.getMessage().contains("invalid state"));
        verifyNoInteractions(preProcessor, daoFactory);
    }

    @Test
    public void process_throwsInterruptedExceptionWithoutTouchingStorageWhenTheCallerIsInterrupted() throws Exception {
        ConnectorMessage source = sourceMessage(1L);

        Thread.currentThread().interrupt();
        assertThrows(InterruptedException.class, () -> channel.process(source, false));

        verifyNoInteractions(preProcessor, daoFactory);
    }

    @Test
    public void preProcessorError_storesTheErrorSkipsTheFilterTransformerAndStillPostProcesses() throws Exception {
        ConnectorMessage source = sourceMessage(1L);
        RecordingChainProvider chain = addChain(1);
        when(preProcessor.doPreProcess(source)).thenThrow(new DonkeyException("pre-processor failed", "formatted pre-processor error"));

        Message result = channel.process(source, false);

        assertEquals(Status.ERROR, source.getStatus());
        assertEquals("formatted pre-processor error", source.getProcessingError());
        verify(sourceExecutor, never()).processConnectorMessage(any(ConnectorMessage.class));
        InOrder order = inOrder(dao, postProcessor);
        order.verify(dao).updateStatus(source, Status.RECEIVED);
        order.verify(dao).updateErrors(source);
        order.verify(dao).commit(true);
        order.verify(dao).close();
        order.verify(postProcessor).doPostProcess(result);
        verify(dao, never()).insertConnectorMessage(any(ConnectorMessage.class), anyBoolean(), anyBoolean());
        assertEquals(0, chain.calls.get());
    }

    @Test
    public void sourceFilterTransformerError_marksTheSourceErroredStoresTheErrorAndRunsNoChain() throws Exception {
        ConnectorMessage source = sourceMessage(1L);
        RecordingChainProvider chain = addChain(1);
        doThrow(new DonkeyException("transformer failed", "formatted transformer error")).when(sourceExecutor).processConnectorMessage(source);

        Message result = channel.process(source, false);

        assertEquals(Status.ERROR, source.getStatus());
        assertEquals("formatted transformer error", source.getProcessingError());
        verify(dao).updateErrors(source);
        verify(dao).commit();
        verify(dao, never()).insertConnectorMessage(any(ConnectorMessage.class), anyBoolean(), anyBoolean());
        assertEquals(0, chain.calls.get());
        verify(postProcessor).doPostProcess(result);
        assertTrue(errorEvents().isEmpty());
    }

    @Test
    public void filteredSource_createsNoDestinationMessageRunsNoChainAndIsPostProcessed() throws Exception {
        ConnectorMessage source = sourceMessage(1L);
        RecordingChainProvider chain = addChain(1);
        transformSourceTo(Status.FILTERED);

        Message result = channel.process(source, false);

        verify(dao, never()).insertConnectorMessage(any(ConnectorMessage.class), anyBoolean(), anyBoolean());
        assertEquals(0, chain.calls.get());
        verify(postProcessor).doPostProcess(result);
    }

    @Test
    public void sourceSerializerError_dispatchesASerializerErrorEvent() throws Exception {
        ConnectorMessage source = sourceMessage(7L);
        MessageSerializerException failure = new MessageSerializerException("cannot serialize", null, "formatted serializer error");
        doThrow(failure).when(sourceExecutor).processConnectorMessage(source);

        channel.process(source, false);

        assertEquals(Status.ERROR, source.getStatus());
        List<ErrorEvent> events = errorEvents();
        assertEquals(1, events.size());
        ErrorEvent event = events.get(0);
        assertEquals(ErrorEventType.SERIALIZER, event.getType());
        assertEquals(CHANNEL_ID, event.getChannelId());
        assertEquals(Long.valueOf(7L), event.getMessageId());
        assertEquals("Source", event.getConnectorName());
        assertSame(failure, event.getThrowable());
    }

    @Test
    public void transformedSource_createsAMessageForTheFirstDestinationOfEachChain() throws Exception {
        ConnectorMessage source = sourceMessage(5L);
        RecordingChainProvider chain1 = addChain(1, 2);
        RecordingChainProvider chain2 = addChain(3);
        transformSourceTo(Status.TRANSFORMED);

        channel.process(source, false);

        List<ConnectorMessage> inserted = insertedConnectorMessages(2);
        ConnectorMessage first = inserted.get(0);
        assertEquals(1, first.getMetaDataId());
        assertEquals(1, first.getChainId());
        assertEquals(10, first.getOrderId());
        assertEquals("Destination 1", first.getConnectorName());
        assertEquals(ENCODED_CONTENT, first.getRaw().getContent());
        assertEquals(ContentType.RAW, first.getRaw().getContentType());
        assertEquals("DEST1", first.getRaw().getDataType());
        assertEquals(1, first.getRaw().getMetaDataId());
        assertTrue(first.getRaw().isEncrypted());

        ConnectorMessage second = inserted.get(1);
        assertEquals(3, second.getMetaDataId());
        assertEquals(2, second.getChainId());
        assertEquals(30, second.getOrderId());
        assertEquals("DEST3", second.getRaw().getDataType());

        assertSame(first, chain1.startMessage);
        assertSame(second, chain2.startMessage);
    }

    @Test
    public void transformedSource_commitsTheDestinationMessagesBeforeAnyChainRuns() throws Exception {
        ConnectorMessage source = sourceMessage(5L);
        RecordingChainProvider chain = addChain(1);
        Runnable chainStarted = mock(Runnable.class);
        chain.behavior = start -> {
            chainStarted.run();
            return new ArrayList<ConnectorMessage>(Collections.singletonList(start));
        };
        transformSourceTo(Status.TRANSFORMED);

        channel.process(source, false);

        InOrder order = inOrder(dao, chainStarted);
        order.verify(dao).insertConnectorMessage(any(ConnectorMessage.class), eq(true), eq(true));
        order.verify(dao).commit();
        order.verify(chainStarted).run();
    }

    @Test
    public void process_returnsAFinalMessageWithTheChannelServerId() throws Exception {
        ConnectorMessage source = sourceMessage(5L);
        transformSourceTo(Status.FILTERED);

        Message result = channel.process(source, false);

        assertEquals(SERVER_ID, result.getServerId());
    }

    @Test
    public void destinationMessages_shareTheSourceMapAndCopyTheChannelAndResponseMaps() throws Exception {
        ConnectorMessage source = sourceMessage(5L);
        source.getChannelMap().put("channelKey", "channelValue");
        source.getResponseMap().put("responseKey", "responseValue");
        addChain(1);
        transformSourceTo(Status.TRANSFORMED);

        channel.process(source, false);

        ConnectorMessage destination = insertedConnectorMessages(1).get(0);
        assertSame(source.getSourceMap(), destination.getSourceMap());
        assertEquals(source.getChannelMap(), destination.getChannelMap());
        assertNotSame(source.getChannelMap(), destination.getChannelMap());
        assertEquals(source.getResponseMap(), destination.getResponseMap());
        assertNotSame(source.getResponseMap(), destination.getResponseMap());
    }

    @Test
    public void destinationSet_enablesDestinationsInChainOrderNotSetOrder() throws Exception {
        ConnectorMessage source = sourceMessage(5L);
        source.getSourceMap().put(Constants.DESTINATION_SET_KEY, Arrays.asList(2, 1));
        RecordingChainProvider chain = addChain(1, 2);
        transformSourceTo(Status.TRANSFORMED);

        channel.process(source, false);

        assertEquals(Arrays.asList(1, 2), chain.enabledMetaDataIdsAtCall);
        assertEquals(1, chain.startMessage.getMetaDataId());
        assertEquals(1, insertedConnectorMessages(1).get(0).getMetaDataId());
    }

    @Test
    public void destinationSet_startsTheChainAtItsFirstEnabledDestination() throws Exception {
        ConnectorMessage source = sourceMessage(5L);
        source.getSourceMap().put(Constants.DESTINATION_SET_KEY, Collections.singletonList(2));
        RecordingChainProvider chain = addChain(1, 2);
        transformSourceTo(Status.TRANSFORMED);

        channel.process(source, false);

        assertEquals(Collections.singletonList(2), chain.enabledMetaDataIdsAtCall);
        assertEquals(2, chain.startMessage.getMetaDataId());
        assertEquals(2, insertedConnectorMessages(1).get(0).getMetaDataId());
    }

    @Test
    public void destinationSet_skipsAChainWithNoEnabledDestinationAndRunsTheOnlyEnabledChainOnTheCaller() throws Exception {
        ConnectorMessage source = sourceMessage(5L);
        source.getSourceMap().put(Constants.DESTINATION_SET_KEY, Collections.singletonList(1));
        RecordingChainProvider enabled = addChain(1);
        RecordingChainProvider skipped = addChain(2);
        transformSourceTo(Status.TRANSFORMED);

        channel.process(source, false);

        assertEquals(0, skipped.calls.get());
        assertEquals(1, enabled.calls.get());
        assertSame(Thread.currentThread(), enabled.callThread);
        assertEquals(1, insertedConnectorMessages(1).get(0).getMetaDataId());
    }

    @Test
    public void lastEnabledChainRunsOnTheCallerAndTheOthersOnTheExecutor() throws Exception {
        ConnectorMessage source = sourceMessage(5L);
        RecordingChainProvider chain1 = addChain(1);
        RecordingChainProvider chain2 = addChain(2);
        RecordingChainProvider chain3 = addChain(3);
        transformSourceTo(Status.TRANSFORMED);

        channel.process(source, false);

        assertEquals(1, chain1.calls.get());
        assertEquals(1, chain2.calls.get());
        assertEquals(1, chain3.calls.get());
        assertNotSame(Thread.currentThread(), chain1.callThread);
        assertNotSame(Thread.currentThread(), chain2.callThread);
        assertSame(Thread.currentThread(), chain3.callThread);
    }

    @Test
    public void chainResults_areMergedIntoTheFinalMessageAndTheSourceResponseMap() throws Exception {
        ConnectorMessage source = sourceMessage(5L);
        RecordingChainProvider chain1 = addChain(1);
        RecordingChainProvider chain2 = addChain(2);
        ConnectorMessage processed1 = new ConnectorMessage(CHANNEL_ID, CHANNEL_NAME, 5L, 1, SERVER_ID, Calendar.getInstance(), Status.SENT);
        processed1.getResponseMap().put("response1", "value1");
        ConnectorMessage processed2 = new ConnectorMessage(CHANNEL_ID, CHANNEL_NAME, 5L, 2, SERVER_ID, Calendar.getInstance(), Status.SENT);
        processed2.getResponseMap().put("response2", "value2");
        chain1.behavior = start -> new ArrayList<ConnectorMessage>(Collections.singletonList(processed1));
        chain2.behavior = start -> new ArrayList<ConnectorMessage>(Collections.singletonList(processed2));
        transformSourceTo(Status.TRANSFORMED);
        Map<String, Object> sourceResponsesSeenByPostProcessor = new HashMap<String, Object>();
        when(postProcessor.doPostProcess(any(Message.class))).thenAnswer(invocation -> {
            Message message = invocation.getArgument(0);
            sourceResponsesSeenByPostProcessor.putAll(message.getConnectorMessages().get(0).getResponseMap());
            return null;
        });

        Message result = channel.process(source, false);

        assertEquals("value1", sourceResponsesSeenByPostProcessor.get("response1"));
        assertEquals("value2", sourceResponsesSeenByPostProcessor.get("response2"));

        assertEquals(new HashSet<Integer>(Arrays.asList(0, 1, 2)), result.getConnectorMessages().keySet());
        assertSame(processed1, result.getConnectorMessages().get(1));
        assertSame(processed2, result.getConnectorMessages().get(2));
        assertEquals("value1", source.getResponseMap().get("response1"));
        assertEquals("value2", source.getResponseMap().get("response2"));
        verify(postProcessor).doPostProcess(result);
    }

    @Test
    public void chainReturningNull_isSkippedAndTheMessageIsStillPostProcessed() throws Exception {
        ConnectorMessage source = sourceMessage(5L);
        RecordingChainProvider chain = addChain(1);
        chain.behavior = start -> null;
        transformSourceTo(Status.TRANSFORMED);

        Message result = channel.process(source, false);

        assertEquals(Collections.singleton(0), result.getConnectorMessages().keySet());
        verify(postProcessor).doPostProcess(result);
    }

    @Test
    public void lastChainFailure_isRethrownWithTheCauseAndSkipsThePostProcessor() throws Exception {
        ConnectorMessage source = sourceMessage(5L);
        RecordingChainProvider chain = addChain(1);
        RuntimeException failure = new RuntimeException("destination exploded");
        chain.behavior = start -> {
            throw failure;
        };
        transformSourceTo(Status.TRANSFORMED);

        RuntimeException e = assertThrows(RuntimeException.class, () -> channel.process(source, false));

        assertSame(failure, e.getCause());
        verify(postProcessor, never()).doPostProcess(any(Message.class));
    }

    @Test
    public void submittedChainFailure_isRethrownWithTheUnwrappedCauseAndSkipsThePostProcessor() throws Exception {
        ConnectorMessage source = sourceMessage(5L);
        RecordingChainProvider submitted = addChain(1);
        addChain(2);
        RuntimeException failure = new RuntimeException("destination exploded");
        submitted.behavior = start -> {
            throw failure;
        };
        transformSourceTo(Status.TRANSFORMED);

        RuntimeException e = assertThrows(RuntimeException.class, () -> channel.process(source, false));

        assertSame(failure, e.getCause());
        verify(postProcessor, never()).doPostProcess(any(Message.class));
    }

    @Test
    public void lastChainHeapSpaceFailure_becomesAnOutOfMemoryError() throws Exception {
        ConnectorMessage source = sourceMessage(5L);
        RecordingChainProvider chain = addChain(1);
        chain.behavior = start -> {
            throw new RuntimeException("Java heap space");
        };
        transformSourceTo(Status.TRANSFORMED);

        assertThrows(OutOfMemoryError.class, () -> channel.process(source, false));

        verify(postProcessor, never()).doPostProcess(any(Message.class));
    }

    @Test
    public void submittedChainThrowingCancellation_becomesAnInterruptedExceptionAndInterruptsTheCaller() throws Exception {
        ConnectorMessage source = sourceMessage(5L);
        RecordingChainProvider submitted = addChain(1);
        addChain(2);
        submitted.behavior = start -> {
            throw new CancellationException();
        };
        transformSourceTo(Status.TRANSFORMED);

        assertThrows(InterruptedException.class, () -> channel.process(source, false));
        assertTrue(Thread.currentThread().isInterrupted());

        verify(postProcessor, never()).doPostProcess(any(Message.class));
    }

    @Test
    public void lastChainInterruption_isRethrownAndInterruptsTheCaller() throws Exception {
        ConnectorMessage source = sourceMessage(5L);
        RecordingChainProvider chain = addChain(1);
        InterruptedException interruption = new InterruptedException("halted");
        chain.behavior = start -> {
            throw interruption;
        };
        transformSourceTo(Status.TRANSFORMED);

        InterruptedException e = assertThrows(InterruptedException.class, () -> channel.process(source, false));
        assertSame(interruption, e);
        assertTrue(Thread.currentThread().isInterrupted());

        verify(postProcessor, never()).doPostProcess(any(Message.class));
    }

    @Test
    public void rejectedChainSubmission_becomesAnInterruptedExceptionBeforeAnyChainRunsOnTheCaller() throws Exception {
        ConnectorMessage source = sourceMessage(5L);
        RecordingChainProvider submitted = addChain(1);
        RecordingChainProvider last = addChain(2);
        transformSourceTo(Status.TRANSFORMED);
        channel.stop();

        assertThrows(InterruptedException.class, () -> channel.process(source, false));
        assertTrue(Thread.currentThread().isInterrupted());

        assertEquals(0, submitted.calls.get());
        assertEquals(0, last.calls.get());
        verify(postProcessor, never()).doPostProcess(any(Message.class));
    }

    @Test
    public void databaseFailureCreatingDestinationMessages_rollsBackAndRunsNoChain() throws Exception {
        ConnectorMessage source = sourceMessage(5L);
        RecordingChainProvider chain = addChain(1);
        RuntimeException failure = new RuntimeException("db down");
        doThrow(failure).when(dao).insertConnectorMessage(any(ConnectorMessage.class), anyBoolean(), anyBoolean());
        transformSourceTo(Status.TRANSFORMED);

        RuntimeException e = assertThrows(RuntimeException.class, () -> channel.process(source, false));

        assertSame(failure, e);
        verify(dao).rollback();
        verify(dao, never()).commit();
        verify(dao).close();
        assertEquals(0, chain.calls.get());
        verify(postProcessor, never()).doPostProcess(any(Message.class));
    }

    @Test
    public void finishMessage_withNoPostProcessorErrorAndNotMarkingProcessed_doesNotTouchStorage() throws Exception {
        ConnectorMessage source = sourceMessage(5L);
        Message message = messageOf(source);

        channel.finishMessage(message, false);

        verify(postProcessor).doPostProcess(message);
        verifyNoInteractions(daoFactory);
        assertFalse(message.isProcessed());
    }

    @Test
    public void finishMessage_storesAPostProcessorError() throws Exception {
        ConnectorMessage source = sourceMessage(5L);
        Message message = messageOf(source);
        when(postProcessor.doPostProcess(message)).thenThrow(new DonkeyException("post-processor failed", "formatted post-processor error"));

        channel.finishMessage(message, false);

        assertEquals("formatted post-processor error", source.getPostProcessorError());
        InOrder order = inOrder(dao);
        order.verify(dao).updateErrors(source);
        order.verify(dao).commit(true);
        order.verify(dao).close();
        verify(dao, never()).markAsProcessed(any(String.class), eq(5L));
        assertFalse(message.isProcessed());
    }

    @Test
    public void finishMessage_putsDestinationAndPostProcessorResponsesInTheSourceResponseMap() throws Exception {
        ConnectorMessage source = sourceMessage(5L);
        ConnectorMessage destination = new ConnectorMessage(CHANNEL_ID, CHANNEL_NAME, 5L, 1, SERVER_ID, Calendar.getInstance(), Status.SENT);
        destination.getResponseMap().put("destinationKey", "destinationValue");
        Message message = messageOf(source, destination);
        Response response = new Response(Status.SENT, "post-processor response");
        when(postProcessor.doPostProcess(message)).thenReturn(response);

        channel.finishMessage(message, false);

        assertEquals("destinationValue", source.getResponseMap().get("destinationKey"));
        assertSame(response, source.getResponseMap().get(SourceConnectorProperties.RESPONSE_POST_PROCESSOR));
        verifyNoInteractions(daoFactory);
    }

    @Test
    public void finishMessage_markingProcessedStoresTheMergedResponseMapThenMarksProcessedThenCommits() throws Exception {
        ConnectorMessage source = sourceMessage(5L);
        Message message = messageOf(source);

        channel.finishMessage(message, true);

        InOrder order = inOrder(dao);
        order.verify(dao).updateResponseMap(source);
        order.verify(dao).markAsProcessed(CHANNEL_ID, 5L);
        order.verify(dao).commit(true);
        order.verify(dao).close();
        assertTrue(message.isProcessed());
    }

    @Test
    public void finishMessage_markingProcessedSkipsTheResponseMapWhenItIsNotStoredAndPassesTheDurability() throws Exception {
        channel.getStorageSettings().setStoreMergedResponseMap(false);
        channel.getStorageSettings().setDurable(false);
        ConnectorMessage source = sourceMessage(5L);
        Message message = messageOf(source);

        channel.finishMessage(message, true);

        verify(dao, never()).updateResponseMap(any(ConnectorMessage.class));
        verify(dao).markAsProcessed(CHANNEL_ID, 5L);
        verify(dao).commit(false);
        assertTrue(message.isProcessed());
    }

    @Test
    public void finishMessage_withAPostProcessorErrorWhileMarkingProcessed_usesOneTransaction() throws Exception {
        ConnectorMessage source = sourceMessage(5L);
        Message message = messageOf(source);
        when(postProcessor.doPostProcess(message)).thenThrow(new DonkeyException("post-processor failed", "formatted post-processor error"));

        channel.finishMessage(message, true);

        verify(daoFactory, times(1)).getDao();
        InOrder order = inOrder(dao);
        order.verify(dao).updateErrors(source);
        order.verify(dao).markAsProcessed(CHANNEL_ID, 5L);
        order.verify(dao).commit(true);
        verify(dao, times(1)).commit(anyBoolean());
    }

    @Test
    public void finishMessage_rollsBackAndClosesWhenTheCommitFails() throws Exception {
        ConnectorMessage source = sourceMessage(5L);
        Message message = messageOf(source);
        RuntimeException failure = new RuntimeException("commit failed");
        doThrow(failure).when(dao).commit(true);

        RuntimeException e = assertThrows(RuntimeException.class, () -> channel.finishMessage(message, true));

        assertSame(failure, e);
        verify(dao).rollback();
        verify(dao).close();
    }

    @Test
    public void finishMessage_withoutDestinationQueues_removesContentInTheSameTransaction() throws Exception {
        channel.getStorageSettings().setRemoveContentOnCompletion(true);
        ConnectorMessage source = sourceMessage(5L);
        source.setStatus(Status.TRANSFORMED);
        Message message = messageOf(source);

        channel.finishMessage(message, true);

        InOrder order = inOrder(dao);
        order.verify(dao).markAsProcessed(CHANNEL_ID, 5L);
        order.verify(dao).deleteMessageContent(CHANNEL_ID, 5L);
        order.verify(dao).commit(true);
        verify(dao, times(1)).deleteMessageContent(CHANNEL_ID, 5L);
        verify(dao, never()).getConnectorMessageStatuses(any(String.class), anyLong(), anyBoolean());
    }

    @Test
    public void finishMessage_withDestinationQueues_removesContentOnlyAfterTheCommit() throws Exception {
        channel.getStorageSettings().setRemoveContentOnCompletion(true);
        RecordingChainProvider chain = addChain(1);
        when(chain.getDestinationConnectors().get(1).isQueueEnabled()).thenReturn(true);
        when(dao.getConnectorMessageStatuses(CHANNEL_ID, 5L, false)).thenReturn(Collections.singletonMap(0, Status.TRANSFORMED));
        ConnectorMessage source = sourceMessage(5L);
        source.setStatus(Status.TRANSFORMED);
        Message message = messageOf(source);

        channel.finishMessage(message, true);

        InOrder order = inOrder(dao);
        order.verify(dao).markAsProcessed(CHANNEL_ID, 5L);
        order.verify(dao).commit(true);
        order.verify(dao).getConnectorMessageStatuses(CHANNEL_ID, 5L, false);
        order.verify(dao).deleteMessageContent(CHANNEL_ID, 5L);
        order.verify(dao).commit();
        verify(dao, times(1)).deleteMessageContent(CHANNEL_ID, 5L);
    }

    @Test
    public void finishMessage_withDestinationQueuesNotMarkingProcessed_neverRemovesContent() throws Exception {
        channel.getStorageSettings().setRemoveContentOnCompletion(true);
        RecordingChainProvider chain = addChain(1);
        when(chain.getDestinationConnectors().get(1).isQueueEnabled()).thenReturn(true);
        when(dao.getConnectorMessageStatuses(CHANNEL_ID, 5L, false)).thenReturn(Collections.singletonMap(0, Status.TRANSFORMED));
        ConnectorMessage source = sourceMessage(5L);
        source.setStatus(Status.TRANSFORMED);
        Message message = messageOf(source);
        when(postProcessor.doPostProcess(message)).thenThrow(new DonkeyException("post-processor failed", "formatted post-processor error"));

        channel.finishMessage(message, false);

        verify(dao).commit(true);
        verify(dao, never()).getConnectorMessageStatuses(any(String.class), anyLong(), anyBoolean());
        verify(dao, never()).deleteMessageContent(any(String.class), anyLong());
    }

    @Test
    public void processSourceQueue_processesEachPolledMessageAndFinishesItAfterwards() throws Exception {
        ConnectorMessage first = sourceMessage(1L);
        ConnectorMessage second = sourceMessage(2L);
        when(sourceQueue.poll(250L, TimeUnit.MILLISECONDS)).thenReturn(first);
        when(sourceQueue.poll()).thenReturn(second, (ConnectorMessage) null);
        transformSourceTo(Status.FILTERED);

        channel.processSourceQueue(250);

        InOrder order = inOrder(dao, sourceQueue);
        order.verify(dao).markAsProcessed(CHANNEL_ID, 1L);
        order.verify(sourceQueue).finish(first);
        order.verify(dao).markAsProcessed(CHANNEL_ID, 2L);
        order.verify(sourceQueue).finish(second);
        verify(sourceQueue, times(2)).finish(any(ConnectorMessage.class));
    }

    @Test
    public void processSourceQueue_afterTheSourceQueueIsStopped_finishesTheMessageWithoutProcessingIt() throws Exception {
        ConnectorMessage polled = sourceMessage(1L);
        when(sourceQueue.poll(250L, TimeUnit.MILLISECONDS)).thenReturn(polled);
        channel.stopSourceQueue();

        channel.processSourceQueue(250);

        verify(sourceQueue).finish(polled);
        verify(sourceQueue, never()).poll();
        verifyNoInteractions(preProcessor, postProcessor, daoFactory);
    }

    @Test
    public void processSourceQueue_whenProcessingFails_dispatchesAnErrorEventFinishesTheMessageAndInvalidatesTheQueue() throws Exception {
        ConnectorMessage polled = sourceMessage(3L);
        RuntimeException failure = new RuntimeException("pre-processor crashed");
        when(sourceQueue.poll(250L, TimeUnit.MILLISECONDS)).thenReturn(polled);
        when(preProcessor.doPreProcess(polled)).thenThrow(failure);

        channel.processSourceQueue(250);

        List<ErrorEvent> events = errorEvents();
        assertEquals(1, events.size());
        ErrorEvent event = events.get(0);
        assertEquals(ErrorEventType.SOURCE_CONNECTOR, event.getType());
        assertEquals(CHANNEL_ID, event.getChannelId());
        assertEquals(Long.valueOf(3L), event.getMessageId());
        assertEquals("Source", event.getConnectorName());
        assertSame(failure, event.getThrowable());
        InOrder order = inOrder(eventDispatcher, sourceQueue);
        order.verify(eventDispatcher).dispatchEvent(event);
        order.verify(sourceQueue).finish(polled);
        order.verify(sourceQueue).invalidate(false, false);
        verify(sourceQueue, times(1)).finish(polled);
    }

    @Test
    public void processSourceQueue_whenInterrupted_rethrowsWithoutAnErrorEventOrInvalidation() throws Exception {
        ConnectorMessage polled = sourceMessage(3L);
        when(sourceQueue.poll(250L, TimeUnit.MILLISECONDS)).thenReturn(polled);
        when(preProcessor.doPreProcess(polled)).thenThrow(new InterruptedException("halted"));

        assertThrows(InterruptedException.class, () -> channel.processSourceQueue(250));
        assertTrue(Thread.currentThread().isInterrupted());

        assertTrue(errorEvents().isEmpty());
        verify(sourceQueue, never()).invalidate(anyBoolean(), anyBoolean());
        verify(sourceQueue, times(1)).finish(polled);
    }

    private ConnectorMessage sourceMessage(long messageId) {
        ConnectorMessage source = new ConnectorMessage(CHANNEL_ID, CHANNEL_NAME, messageId, 0, SERVER_ID, Calendar.getInstance(), Status.RECEIVED);
        source.setRaw(new MessageContent(CHANNEL_ID, messageId, 0, ContentType.RAW, "raw-content", "SOURCE", false));
        source.setSourceMap(new HashMap<String, Object>());
        return source;
    }

    private Message messageOf(ConnectorMessage source, ConnectorMessage... destinations) {
        Message message = new Message();
        message.setMessageId(source.getMessageId());
        message.setChannelId(CHANNEL_ID);
        message.setServerId(SERVER_ID);
        message.setReceivedDate(source.getReceivedDate());
        message.getConnectorMessages().put(0, source);
        for (ConnectorMessage destination : destinations) {
            message.getConnectorMessages().put(destination.getMetaDataId(), destination);
        }
        return message;
    }

    private RecordingChainProvider addChain(int... metaDataIds) {
        RecordingChainProvider provider = new RecordingChainProvider();
        for (int metaDataId : metaDataIds) {
            DestinationConnector destination = mock(DestinationConnector.class);
            when(destination.getMetaDataId()).thenReturn(metaDataId);
            when(destination.getDestinationName()).thenReturn("Destination " + metaDataId);
            when(destination.getInboundDataType()).thenReturn(new DataType("DEST" + metaDataId, null, null));
            when(destination.getOrderId()).thenReturn(metaDataId * 10);
            provider.addDestination(metaDataId, destination);
        }
        channel.addDestinationChainProvider(provider);
        return provider;
    }

    private void transformSourceTo(Status status) throws Exception {
        doAnswer(invocation -> {
            ConnectorMessage message = invocation.getArgument(0);
            message.setStatus(status);
            if (status == Status.TRANSFORMED) {
                message.setEncoded(new MessageContent(CHANNEL_ID, message.getMessageId(), 0, ContentType.ENCODED, ENCODED_CONTENT, "SOURCE", true));
            }
            return null;
        }).when(sourceExecutor).processConnectorMessage(any(ConnectorMessage.class));
    }

    private List<ConnectorMessage> insertedConnectorMessages(int expected) {
        ArgumentCaptor<ConnectorMessage> captor = ArgumentCaptor.forClass(ConnectorMessage.class);
        verify(dao, times(expected)).insertConnectorMessage(captor.capture(), eq(true), eq(true));
        return captor.getAllValues();
    }

    private List<ErrorEvent> errorEvents() {
        ArgumentCaptor<Event> captor = ArgumentCaptor.forClass(Event.class);
        verify(eventDispatcher, atLeast(0)).dispatchEvent(captor.capture());
        return captor.getAllValues().stream().filter(ErrorEvent.class::isInstance).map(ErrorEvent.class::cast).collect(Collectors.toList());
    }
}
