// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.server.channel;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import com.mirth.connect.donkey.model.channel.DeployedState;
import com.mirth.connect.donkey.model.message.BatchRawMessage;
import com.mirth.connect.donkey.model.message.RawMessage;
import com.mirth.connect.donkey.model.message.attachment.Attachment;
import com.mirth.connect.donkey.server.Constants;
import com.mirth.connect.donkey.server.message.batch.BatchAdaptor;
import com.mirth.connect.donkey.server.message.batch.BatchAdaptorFactory;
import com.mirth.connect.donkey.server.message.batch.BatchMessageException;
import com.mirth.connect.donkey.server.message.batch.BatchMessageSource;
import com.mirth.connect.donkey.server.message.batch.ResponseHandler;

public class SourceConnectorBatchTest {

    private static class StubSourceConnector extends SourceConnector {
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
        public void handleRecoveredResponse(DispatchResult dispatchResult) {}
    }

    private static class ListBatchAdaptor extends BatchAdaptor {
        private final List<String> messages;
        int cleanups;
        BatchMessageException readFailure;
        BatchMessageException cleanupFailure;

        ListBatchAdaptor(BatchAdaptorFactory factory, SourceConnector connector, BatchRawMessage raw, String... messages) {
            super(factory, connector, raw);
            this.messages = Arrays.asList(messages);
        }

        @Override
        protected String getNextMessage(int batchSequenceId) throws Exception {
            if (readFailure != null) {
                throw readFailure;
            }
            return batchSequenceId <= messages.size() ? messages.get(batchSequenceId - 1) : null;
        }

        @Override
        public void cleanup() throws BatchMessageException {
            cleanups++;
            if (cleanupFailure != null) {
                throw cleanupFailure;
            }
        }
    }

    private Channel channel;
    private BatchAdaptorFactory factory;
    private StubSourceConnector connector;
    private BatchRawMessage batch;
    private ResponseHandler handler;

    @Before
    public void setUp() throws Exception {
        channel = mock(Channel.class);
        when(channel.getStorageSettings()).thenReturn(new StorageSettings());

        factory = mock(BatchAdaptorFactory.class);
        when(factory.startBatch()).thenReturn(true);

        connector = new StubSourceConnector();
        connector.setChannelId("ch");
        connector.setChannel(channel);
        connector.setCurrentState(DeployedState.STARTED);
        connector.setBatchAdaptorFactory(factory);

        batch = newBatch(null);
        handler = mock(ResponseHandler.class);
    }

    private BatchRawMessage newBatch(List<Attachment> attachments) {
        return new BatchRawMessage(mock(BatchMessageSource.class), new HashMap<String, Object>(Map.of("k", "v")), attachments);
    }

    private ListBatchAdaptor adaptor(String... messages) {
        ListBatchAdaptor adaptor = new ListBatchAdaptor(factory, connector, batch, messages);
        when(factory.createBatchAdaptor(batch)).thenReturn(adaptor);
        return adaptor;
    }

    private static DispatchResult result(long messageId) {
        return new DispatchResult(messageId, null, null, false, true);
    }

    private void dispatchReturns(DispatchResult... results) throws Exception {
        when(channel.dispatchRawMessage(any(), eq(true))).thenReturn(results[0], Arrays.copyOfRange(results, 1, results.length));
    }

    private List<RawMessage> dispatched(int expected) throws Exception {
        ArgumentCaptor<RawMessage> captor = ArgumentCaptor.forClass(RawMessage.class);
        verify(channel, times(expected)).dispatchRawMessage(captor.capture(), eq(true));
        return captor.getAllValues();
    }

    @Test
    public void whenStopping_returnsNullWithoutStartingBatch() throws Exception {
        connector.setCurrentState(DeployedState.STOPPING);

        assertNull(connector.dispatchBatchMessage(batch, handler));

        verify(factory, never()).startBatch();
        verify(channel, never()).dispatchRawMessage(any(), anyBoolean());
    }

    @Test
    public void whenStopped_throwsBatchMessageException() throws Exception {
        connector.setCurrentState(DeployedState.STOPPED);

        assertThrows(BatchMessageException.class, () -> connector.dispatchBatchMessage(batch, handler));

        verify(factory, never()).startBatch();
    }

    @Test
    public void whenFactoryRefusesBatch_returnsFalseWithoutAdaptor() throws Exception {
        when(factory.startBatch()).thenReturn(false);

        assertEquals(Boolean.FALSE, connector.dispatchBatchMessage(batch, handler));

        verify(factory, never()).createBatchAdaptor(any());
        verify(factory, never()).finishBatch();
    }

    @Test
    public void emptyBatch_returnsFalseAndCleansUp() throws Exception {
        ListBatchAdaptor adaptor = adaptor();

        assertEquals(Boolean.FALSE, connector.dispatchBatchMessage(batch, handler));

        assertEquals(1, adaptor.cleanups);
        verify(factory).finishBatch();
        verify(channel, never()).dispatchRawMessage(any(), anyBoolean());
    }

    @Test
    public void dispatchesEachMessageAsBatchInOrder() throws Exception {
        ListBatchAdaptor adaptor = adaptor("a", "b", "c");
        dispatchReturns(result(100), result(101), result(102));

        assertEquals(Boolean.TRUE, connector.dispatchBatchMessage(batch, handler));

        List<RawMessage> raws = dispatched(3);
        assertEquals(Arrays.asList("a", "b", "c"), Arrays.asList(raws.get(0).getRawData(), raws.get(1).getRawData(), raws.get(2).getRawData()));
        verify(channel, times(3)).releaseProcessLock();
        verify(factory).finishBatch();
        assertEquals(1, adaptor.cleanups);
    }

    @Test
    public void sourceMapCarriesSequenceBatchIdAndCompletion() throws Exception {
        adaptor("a", "b", "c");
        dispatchReturns(result(100), result(101), result(102));

        connector.dispatchBatchMessage(batch, handler);

        List<RawMessage> raws = dispatched(3);
        for (RawMessage raw : raws) {
            assertEquals("v", raw.getSourceMap().get("k"));
        }
        assertEquals(1, raws.get(0).getSourceMap().get(Constants.BATCH_SEQUENCE_ID_KEY));
        assertEquals(2, raws.get(1).getSourceMap().get(Constants.BATCH_SEQUENCE_ID_KEY));
        assertEquals(3, raws.get(2).getSourceMap().get(Constants.BATCH_SEQUENCE_ID_KEY));
        assertFalse(raws.get(0).getSourceMap().containsKey(Constants.BATCH_ID_KEY));
        assertEquals(100L, raws.get(1).getSourceMap().get(Constants.BATCH_ID_KEY));
        assertEquals(100L, raws.get(2).getSourceMap().get(Constants.BATCH_ID_KEY));
        assertEquals(false, raws.get(0).getSourceMap().get(Constants.BATCH_COMPLETE_KEY));
        assertEquals(false, raws.get(1).getSourceMap().get(Constants.BATCH_COMPLETE_KEY));
        assertEquals(true, raws.get(2).getSourceMap().get(Constants.BATCH_COMPLETE_KEY));
        assertFalse(batch.getSourceMap().containsKey(Constants.BATCH_SEQUENCE_ID_KEY));
    }

    @Test
    public void destinationMetaDataIdsPassedToEveryMessage() throws Exception {
        adaptor("a", "b");
        dispatchReturns(result(100), result(101));
        List<Integer> destinations = Arrays.asList(1, 3);

        connector.dispatchBatchMessage(batch, handler, destinations);

        for (RawMessage raw : dispatched(2)) {
            assertEquals(destinations, raw.getDestinationMetaDataIds());
        }
    }

    @Test
    public void attachmentsOnlyOnFirstMessage() throws Exception {
        List<Attachment> attachments = List.of(new Attachment());
        batch = newBatch(attachments);
        adaptor("a", "b");
        dispatchReturns(result(100), result(101));

        connector.dispatchBatchMessage(batch, handler);

        List<RawMessage> raws = dispatched(2);
        assertSame(attachments, raws.get(0).getAttachments());
        assertNull(raws.get(1).getAttachments());
        assertNull(batch.getAttachments());
    }

    @Test
    public void nullResponseHandler_isAccepted() throws Exception {
        adaptor("a", "b");
        dispatchReturns(result(100), result(101));

        assertEquals(Boolean.TRUE, connector.dispatchBatchMessage(batch, null));

        dispatched(2);
    }

    @Test
    public void responseHandlerSeesEveryResult() throws Exception {
        adaptor("a", "b", "c");
        DispatchResult first = result(100);
        DispatchResult second = result(101);
        DispatchResult third = result(102);
        dispatchReturns(first, second, third);
        when(factory.isUseFirstReponse()).thenReturn(true);

        connector.dispatchBatchMessage(batch, handler);

        InOrder order = inOrder(handler);
        order.verify(handler).setUseFirstResponse(true);
        order.verify(handler).setDispatchResult(first);
        order.verify(handler).responseProcess(1, false);
        order.verify(handler).setDispatchResult(second);
        order.verify(handler).responseProcess(2, false);
        order.verify(handler).setDispatchResult(third);
        order.verify(handler).responseProcess(3, true);
        verify(handler, never()).responseError(any());
    }

    @Test
    public void channelExceptionStopsBatchAndNotifiesHandler() throws Exception {
        ListBatchAdaptor adaptor = adaptor("a", "b", "c");
        ChannelException ce = new ChannelException(false);
        when(channel.dispatchRawMessage(any(), eq(true))).thenReturn(result(100)).thenThrow(ce);

        BatchMessageException thrown = assertThrows(BatchMessageException.class, () -> connector.dispatchBatchMessage(batch, handler));

        assertSame(ce, thrown.getCause());
        assertTrue(thrown.getMessage().contains("at message 2"));
        verify(handler).responseError(ce);
        dispatched(2);
        verify(channel, times(1)).releaseProcessLock();
        assertEquals(1, adaptor.cleanups);
        verify(factory).finishBatch();
    }

    @Test
    public void responseProcessFailureStopsBatch() throws Exception {
        ListBatchAdaptor adaptor = adaptor("a", "b", "c");
        dispatchReturns(result(100), result(101), result(102));
        RuntimeException boom = new RuntimeException();
        doThrow(boom).when(handler).responseProcess(1, false);

        BatchMessageException thrown = assertThrows(BatchMessageException.class, () -> connector.dispatchBatchMessage(batch, handler));

        assertTrue(thrown.getMessage().contains("at message 1"));
        assertSame(boom, thrown.getCause());
        verify(handler, never()).responseError(any());
        dispatched(1);
        verify(channel, times(1)).releaseProcessLock();
        assertEquals(1, adaptor.cleanups);
        verify(factory).finishBatch();
    }

    @Test
    public void adaptorReadFailure_propagatesAndFinishesBatch() throws Exception {
        ListBatchAdaptor adaptor = adaptor("a");
        BatchMessageException failure = new BatchMessageException("read");
        adaptor.readFailure = failure;

        BatchMessageException thrown = assertThrows(BatchMessageException.class, () -> connector.dispatchBatchMessage(batch, handler));

        assertSame(failure, thrown);
        assertEquals(1, adaptor.cleanups);
        verify(factory).finishBatch();
    }

    @Test
    public void cleanupFailure_stillFinishesBatch() throws Exception {
        ListBatchAdaptor adaptor = adaptor("a");
        dispatchReturns(result(100));
        BatchMessageException failure = new BatchMessageException("cleanup");
        adaptor.cleanupFailure = failure;

        BatchMessageException thrown = assertThrows(BatchMessageException.class, () -> connector.dispatchBatchMessage(batch, handler));

        assertSame(failure, thrown);
        verify(factory).finishBatch();
    }
}
