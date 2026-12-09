// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.server.channel;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.Calendar;
import java.util.Collections;
import java.util.List;

import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import com.mirth.connect.donkey.model.message.ConnectorMessage;
import com.mirth.connect.donkey.model.message.ContentType;
import com.mirth.connect.donkey.model.message.Message;
import com.mirth.connect.donkey.model.message.MessageContent;
import com.mirth.connect.donkey.model.message.Response;
import com.mirth.connect.donkey.model.message.Status;
import com.mirth.connect.donkey.server.data.DonkeyDao;
import com.mirth.connect.donkey.server.data.DonkeyDaoFactory;
import com.mirth.connect.donkey.util.Serializer;

public class SourceConnectorFinishDispatchTest {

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

    private static final long MESSAGE_ID = 42L;

    private Channel channel;
    private DonkeyDaoFactory daoFactory;
    private DonkeyDao dao;
    private Serializer serializer;
    private StorageSettings settings;
    private StubSourceConnector connector;
    private ConnectorMessage source;
    private Message processed;

    @Before
    public void setUp() {
        channel = mock(Channel.class);
        daoFactory = mock(DonkeyDaoFactory.class);
        dao = mock(DonkeyDao.class);
        serializer = mock(Serializer.class);
        settings = new StorageSettings();

        when(daoFactory.getDao()).thenReturn(dao);
        when(channel.getDaoFactory()).thenReturn(daoFactory);
        when(channel.getStorageSettings()).thenReturn(settings);
        when(channel.getSerializer()).thenReturn(serializer);

        connector = new StubSourceConnector();
        connector.setChannelId("ch");
        connector.setChannel(channel);

        source = new ConnectorMessage("ch", "Chan", MESSAGE_ID, 0, "srv", Calendar.getInstance(), Status.TRANSFORMED);
        processed = new Message();
        processed.getConnectorMessages().put(0, source);
    }

    private DispatchResult result(Message processedMessage, Response selected, boolean markAsProcessed, boolean lockAcquired) {
        return new DispatchResult(MESSAGE_ID, processedMessage, selected, markAsProcessed, lockAcquired);
    }

    @Test
    public void nullResult_doesNothing() {
        connector.finishDispatch(null);

        verifyNoInteractions(channel);
    }

    @Test
    public void nothingToStore_opensNoDao_releasesLock() {
        DispatchResult dr = result(null, null, false, true);

        connector.finishDispatch(dr);

        verify(daoFactory, never()).getDao();
        verify(channel).releaseProcessLock();
        assertFalse(dr.isLockAcquired());
    }

    @Test
    public void lockNotAcquired_isNotReleased() {
        connector.finishDispatch(result(null, null, false, false));

        verify(channel, never()).releaseProcessLock();
    }

    @Test
    public void attemptedResponse_recordsOneSendAttemptAndResponseDate() {
        settings.setStoreMergedResponseMap(false);
        DispatchResult dr = result(processed, null, false, false);
        dr.setAttemptedResponse(true);

        connector.finishDispatch(dr);

        assertEquals(1, source.getSendAttempts());
        assertSame(dr.getResponseDate(), source.getResponseDate());
        InOrder order = inOrder(dao);
        order.verify(dao).updateSendAttempts(source);
        order.verify(dao).commit(true);
        order.verify(dao).close();
        verify(dao, never()).rollback();
        verify(dao, never()).updateErrors(any());
    }

    @Test
    public void nonDurableStorage_commitsNonDurably() {
        settings.setStoreMergedResponseMap(false);
        settings.setDurable(false);
        DispatchResult dr = result(processed, null, false, false);
        dr.setAttemptedResponse(true);

        connector.finishDispatch(dr);

        verify(dao).commit(false);
        verify(dao, never()).commit(true);
    }

    @Test
    public void responseError_isStoredOnSourceMessage() {
        settings.setStoreMergedResponseMap(false);
        DispatchResult dr = result(processed, null, false, false);
        dr.setResponseError("boom");

        connector.finishDispatch(dr);

        assertEquals("boom", source.getResponseError());
        verify(dao).updateErrors(source);
        verify(dao, never()).updateSendAttempts(any());
    }

    @Test
    public void noProcessedMessage_loadsSourceConnectorMessageFromDao() {
        ConnectorMessage loaded = new ConnectorMessage("ch", "Chan", MESSAGE_ID, 0, "srv", Calendar.getInstance(), Status.TRANSFORMED);
        when(dao.getConnectorMessages(eq("ch"), eq(MESSAGE_ID), eq(Collections.singleton(0)), eq(true))).thenReturn(List.of(loaded));
        DispatchResult dr = result(null, null, false, false);
        dr.setAttemptedResponse(true);

        connector.finishDispatch(dr);

        assertEquals(1, loaded.getSendAttempts());
        verify(dao).updateSendAttempts(loaded);
    }

    @Test
    public void selectedResponse_storedAsSourceResponseContent() {
        Response response = new Response(Status.SENT, "ack");
        when(serializer.serialize(response)).thenReturn("ser");

        connector.finishDispatch(result(null, response, false, false));

        ArgumentCaptor<MessageContent> captor = ArgumentCaptor.forClass(MessageContent.class);
        verify(dao).insertMessageContent(captor.capture());
        MessageContent content = captor.getValue();
        assertEquals("ch", content.getChannelId());
        assertEquals(MESSAGE_ID, content.getMessageId());
        assertEquals(0, content.getMetaDataId());
        assertEquals(ContentType.RESPONSE, content.getContentType());
        assertEquals("ser", content.getContent());
        assertNull(content.getDataType());
        assertFalse(content.isEncrypted());
        verify(dao).commit(true);
    }

    @Test
    public void selectedResponse_notStoredWhenStoreSentResponseOff() {
        settings.setStoreSentResponse(false);

        connector.finishDispatch(result(null, new Response(Status.SENT, "ack"), false, false));

        verify(daoFactory, never()).getDao();
    }

    @Test
    public void mergedResponseMap_storedWhenEnabled() {
        connector.finishDispatch(result(processed, null, false, false));

        verify(dao).updateResponseMap(source);
        verify(dao).commit(true);
    }

    @Test
    public void mergedResponseMap_skippedWhenDisabled() {
        settings.setStoreMergedResponseMap(false);

        connector.finishDispatch(result(processed, null, false, false));

        verify(daoFactory, never()).getDao();
    }

    @Test
    public void markAsProcessed_withoutDestinationQueues_removesContentInSameTransaction() {
        when(channel.isUsingDestinationQueues()).thenReturn(false);

        connector.finishDispatch(result(processed, null, true, false));

        InOrder order = inOrder(dao, channel);
        order.verify(dao).markAsProcessed("ch", MESSAGE_ID);
        order.verify(channel).removeContent(dao, processed, MESSAGE_ID, false, false);
        order.verify(dao).commit(true);
        verify(channel, never()).removeContent(any(), any(), anyLong(), anyBoolean(), eq(true));
    }

    @Test
    public void markAsProcessed_withDestinationQueues_removesContentAfterCommit() {
        when(channel.isUsingDestinationQueues()).thenReturn(true);

        connector.finishDispatch(result(processed, null, true, false));

        InOrder order = inOrder(dao, channel);
        order.verify(dao).markAsProcessed("ch", MESSAGE_ID);
        order.verify(dao).commit(true);
        order.verify(channel).removeContent(dao, processed, MESSAGE_ID, false, true);
        verify(channel, never()).removeContent(any(), any(), anyLong(), anyBoolean(), eq(false));
    }

    @Test
    public void markAsProcessedAlone_opensTheDao() {
        settings.setStoreMergedResponseMap(false);

        connector.finishDispatch(result(processed, null, true, false));

        verify(dao).markAsProcessed("ch", MESSAGE_ID);
        verify(dao).commit(true);
    }

    @Test
    public void destinationQueuesWithoutMarkAsProcessed_doesNotRemoveContent() {
        when(channel.isUsingDestinationQueues()).thenReturn(true);

        connector.finishDispatch(result(processed, null, false, false));

        verify(channel, never()).removeContent(any(), any(), anyLong(), anyBoolean(), anyBoolean());
    }

    @Test
    public void oneDaoForAllWrites() {
        Response response = new Response(Status.SENT, "ack");
        when(serializer.serialize(response)).thenReturn("ser");
        DispatchResult dr = result(processed, response, true, false);
        dr.setAttemptedResponse(true);
        dr.setResponseError("boom");

        connector.finishDispatch(dr);

        verify(daoFactory, times(1)).getDao();
        verify(dao).updateSendAttempts(source);
        verify(dao).updateErrors(source);
        verify(dao).insertMessageContent(any());
        verify(dao).updateResponseMap(source);
        verify(dao).markAsProcessed("ch", MESSAGE_ID);
        verify(dao, times(1)).commit(true);
        verify(dao, times(1)).close();
    }

    @Test
    public void commitFailure_rollsBackClosesAndReleasesLock() {
        RuntimeException failure = new RuntimeException();
        doThrow(failure).when(dao).commit(anyBoolean());
        DispatchResult dr = result(processed, null, false, true);
        dr.setAttemptedResponse(true);

        RuntimeException thrown = assertThrows(RuntimeException.class, () -> connector.finishDispatch(dr));

        assertSame(failure, thrown);
        verify(dao).rollback();
        verify(dao).close();
        verify(channel).releaseProcessLock();
        assertFalse(dr.isLockAcquired());
    }

    @Test
    public void commitFailure_withoutTheLock_doesNotReleaseIt() {
        doThrow(new RuntimeException()).when(dao).commit(anyBoolean());
        DispatchResult dr = result(processed, null, false, false);
        dr.setAttemptedResponse(true);

        assertThrows(RuntimeException.class, () -> connector.finishDispatch(dr));

        verify(channel, never()).releaseProcessLock();
    }

    @Test
    public void rollbackFailureIsSwallowed() {
        RuntimeException commitFailure = new RuntimeException("commit");
        doThrow(commitFailure).when(dao).commit(anyBoolean());
        doThrow(new RuntimeException("rollback")).when(dao).rollback();
        DispatchResult dr = result(processed, null, false, false);
        dr.setAttemptedResponse(true);

        RuntimeException thrown = assertThrows(RuntimeException.class, () -> connector.finishDispatch(dr));

        assertSame(commitFailure, thrown);
        verify(dao).close();
    }

    @Test
    public void postCommitRemoveContentFailure_doesNotRollBack() {
        when(channel.isUsingDestinationQueues()).thenReturn(true);
        RuntimeException failure = new RuntimeException();
        doThrow(failure).when(channel).removeContent(dao, processed, MESSAGE_ID, false, true);
        DispatchResult dr = result(processed, null, true, true);

        RuntimeException thrown = assertThrows(RuntimeException.class, () -> connector.finishDispatch(dr));

        assertSame(failure, thrown);
        verify(dao, never()).rollback();
        verify(dao).close();
        verify(channel).releaseProcessLock();
    }
}
