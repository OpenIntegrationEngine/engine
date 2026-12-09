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
import static org.mockito.ArgumentMatchers.anyLong;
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
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.InOrder;

import com.mirth.connect.donkey.model.channel.ConnectorProperties;
import com.mirth.connect.donkey.model.channel.DeployedState;
import com.mirth.connect.donkey.model.channel.MetaDataColumn;
import com.mirth.connect.donkey.model.channel.MetaDataColumnType;
import com.mirth.connect.donkey.model.channel.SourceConnectorProperties;
import com.mirth.connect.donkey.model.channel.SourceConnectorPropertiesInterface;
import com.mirth.connect.donkey.model.message.ConnectorMessage;
import com.mirth.connect.donkey.model.message.ContentType;
import com.mirth.connect.donkey.model.message.Message;
import com.mirth.connect.donkey.model.message.MessageContent;
import com.mirth.connect.donkey.model.message.Status;
import com.mirth.connect.donkey.model.message.attachment.Attachment;
import com.mirth.connect.donkey.server.Donkey;
import com.mirth.connect.donkey.server.data.DonkeyDao;
import com.mirth.connect.donkey.server.data.DonkeyDaoFactory;
import com.mirth.connect.donkey.server.event.EventDispatcher;
import com.mirth.connect.donkey.server.queue.DestinationQueue;
import com.mirth.connect.donkey.server.queue.SourceQueue;
import com.mirth.connect.donkey.testing.StaticOverride;
import com.mirth.connect.donkey.util.SerializerProvider;

public class ChannelMessageMaintenanceTest {

    private static final String CHANNEL_ID = "maintenance-channel";
    private static final String OTHER_CHANNEL_ID = "exported-from-channel";
    private static final String SERVER_ID = "maintenance-server";
    private static final long MESSAGE_ID = 42L;
    private static final long NEW_MESSAGE_ID = 500L;

    private StaticOverride donkeyOverride;
    private Channel channel;
    private SourceConnector source;
    private DestinationConnector dest1;
    private DestinationConnector dest2;
    private SourceQueue sourceQueue;
    private DestinationQueue queue1;
    private DestinationQueue queue2;
    private ReentrantLock lock1;
    private ReentrantLock lock2;
    private DonkeyDaoFactory daoFactory;
    private DonkeyDao dao;

    @Before
    public void setUp() throws Exception {
        Donkey donkey = mock(Donkey.class);
        when(donkey.getEventDispatcher()).thenReturn(mock(EventDispatcher.class));
        donkeyOverride = StaticOverride.install(Donkey.class, "instance", donkey);

        channel = new Channel();
        channel.setChannelId(CHANNEL_ID);
        channel.setName("Maintenance");
        channel.setServerId(SERVER_ID);
        channel.setProcessLock(mock(ChannelProcessLock.class));

        sourceQueue = mock(SourceQueue.class);
        channel.setSourceQueue(sourceQueue);

        source = mock(SourceConnector.class);
        ConnectorProperties sourceProperties = mock(ConnectorProperties.class, withSettings().extraInterfaces(SourceConnectorPropertiesInterface.class));
        when(((SourceConnectorPropertiesInterface) sourceProperties).getSourceConnectorProperties()).thenReturn(mock(SourceConnectorProperties.class));
        when(source.getConnectorProperties()).thenReturn(sourceProperties);
        when(source.isRespondAfterProcessing()).thenReturn(true);
        trackState(source);
        channel.setSourceConnector(source);

        lock1 = new ReentrantLock();
        lock2 = new ReentrantLock();
        queue1 = mock(DestinationQueue.class);
        queue2 = mock(DestinationQueue.class);
        when(queue1.getInvalidationLock()).thenReturn(lock1);
        when(queue2.getInvalidationLock()).thenReturn(lock2);
        dest1 = destination(1, queue1);
        dest2 = destination(2, queue2);

        DestinationChainProvider chainProvider = new DestinationChainProvider();
        chainProvider.addDestination(1, dest1);
        chainProvider.addDestination(2, dest2);
        channel.addDestinationChainProvider(chainProvider);

        dao = mock(DonkeyDao.class);
        when(dao.getNextMessageId(CHANNEL_ID)).thenReturn(NEW_MESSAGE_ID);
        daoFactory = mock(DonkeyDaoFactory.class);
        when(daoFactory.getDao()).thenReturn(dao);
        when(daoFactory.getDao(any(SerializerProvider.class))).thenReturn(dao);
        channel.setDaoFactory(daoFactory);
    }

    @After
    public void tearDown() throws Exception {
        try {
            if (channel.getCurrentState() != DeployedState.STOPPED) {
                channel.stop();
            }
        } finally {
            donkeyOverride.close();
        }

        assertEquals(2, Channel.DELETE_PERMIT.availablePermits());
    }

    private static DestinationConnector destination(int metaDataId, DestinationQueue queue) throws Exception {
        DestinationConnector destination = mock(DestinationConnector.class);
        when(destination.getMetaDataId()).thenReturn(metaDataId);
        when(destination.getQueue()).thenReturn(queue);
        trackState(destination);
        return destination;
    }

    private static void trackState(Connector connector) throws Exception {
        AtomicReference<DeployedState> state = new AtomicReference<DeployedState>(DeployedState.STOPPED);
        when(connector.getCurrentState()).thenAnswer(invocation -> state.get());
        doAnswer(invocation -> {
            state.set(DeployedState.STARTED);
            return null;
        }).when(connector).start();
        doAnswer(invocation -> {
            state.set(DeployedState.STOPPED);
            return null;
        }).when(connector).stop();
    }

    private void startChannel(Set<Integer> connectorsToStart) throws Exception {
        channel.start(connectorsToStart);
        clearInvocations(source, dest1, dest2, dao, daoFactory, sourceQueue, queue1, queue2);
    }

    private static Message message(Status... statusByMetaDataId) {
        Message message = new Message();
        message.setMessageId(MESSAGE_ID);
        message.setChannelId(CHANNEL_ID);
        for (int metaDataId = 0; metaDataId < statusByMetaDataId.length; metaDataId++) {
            message.getConnectorMessages().put(metaDataId, connectorMessage(metaDataId, statusByMetaDataId[metaDataId]));
        }
        return message;
    }

    private static ConnectorMessage connectorMessage(int metaDataId, Status status) {
        ConnectorMessage connectorMessage = new ConnectorMessage();
        connectorMessage.setMetaDataId(metaDataId);
        connectorMessage.setStatus(status);
        return connectorMessage;
    }

    private static MessageContent content(ContentType contentType, int metaDataId) {
        return new MessageContent(OTHER_CHANNEL_ID, 7L, metaDataId, contentType, "content", "HL7V2", false);
    }

    @Test
    public void removeAllMessages_stoppedChannel_deletesCommitsClosesThenInvalidatesQueues() throws Exception {
        channel.removeAllMessages(false, false);

        InOrder inOrder = inOrder(dao, sourceQueue, queue1, queue2);
        inOrder.verify(dao).deleteAllMessages(CHANNEL_ID);
        inOrder.verify(dao).commit();
        inOrder.verify(dao).close();
        inOrder.verify(sourceQueue).invalidate(true, false);
        inOrder.verify(queue1).invalidate(true, false);
        inOrder.verify(queue2).invalidate(true, false);
        verify(dao, never()).rollback();
        verify(dao, never()).resetStatistics(anyString(), any(), any());
    }

    @Test
    public void removeAllMessages_holdsOneDeletePermitWhileDeleting() throws Exception {
        AtomicInteger permitsWhileDeleting = new AtomicInteger(-1);
        doAnswer(invocation -> {
            permitsWhileDeleting.set(Channel.DELETE_PERMIT.availablePermits());
            return null;
        }).when(dao).deleteAllMessages(CHANNEL_ID);

        channel.removeAllMessages(false, false);

        assertEquals(1, permitsWhileDeleting.get());
    }

    @Test
    public void removeAllMessages_clearStatistics_resetsChannelAndEachConnectorBeforeCommit() throws Exception {
        channel.removeAllMessages(false, true);

        Set<Status> trackedStatuses = Statistics.getTrackedStatuses();
        InOrder inOrder = inOrder(dao);
        inOrder.verify(dao).deleteAllMessages(CHANNEL_ID);
        inOrder.verify(dao).resetStatistics(CHANNEL_ID, null, trackedStatuses);
        inOrder.verify(dao).resetStatistics(CHANNEL_ID, 0, trackedStatuses);
        inOrder.verify(dao).resetStatistics(CHANNEL_ID, 1, trackedStatuses);
        inOrder.verify(dao).resetStatistics(CHANNEL_ID, 2, trackedStatuses);
        inOrder.verify(dao).commit();
        verify(dao, times(4)).resetStatistics(anyString(), any(), any());
    }

    @Test
    public void removeAllMessages_notForcedWhileRunning_doesNothing() throws Exception {
        startChannel(null);

        channel.removeAllMessages(false, true);

        verifyNoInteractions(daoFactory, dao, source, dest1, dest2, sourceQueue, queue1, queue2);
        assertEquals(DeployedState.STARTED, channel.getCurrentState());
    }

    @Test
    public void removeAllMessages_forcedWhileRunning_stopsDeletesThenRestartsOnlyTheRunningConnectors() throws Exception {
        startChannel(Set.of(0, 1));

        channel.removeAllMessages(true, false);

        InOrder inOrder = inOrder(source, dest1, dao);
        inOrder.verify(source).stop();
        inOrder.verify(dest1).stop();
        inOrder.verify(dao).deleteAllMessages(CHANNEL_ID);
        inOrder.verify(dao).commit();
        inOrder.verify(dest1).start();
        inOrder.verify(source).start();
        verify(dest2, never()).start();
        assertEquals(DeployedState.STARTED, channel.getCurrentState());
    }

    @Test
    public void removeAllMessages_forcedWhilePaused_restartsDestinationsAndLeavesSourceStopped() throws Exception {
        startChannel(Set.of(1));
        assertEquals(DeployedState.PAUSED, channel.getCurrentState());

        channel.removeAllMessages(true, false);

        verify(dao).deleteAllMessages(CHANNEL_ID);
        verify(dest1).start();
        verify(dest2, never()).start();
        verify(source, never()).start();
        assertEquals(DeployedState.PAUSED, channel.getCurrentState());
    }

    @Test
    public void removeAllMessages_forcedOnStoppedChannel_deletesWithoutStartingConnectors() throws Exception {
        channel.removeAllMessages(true, false);

        verify(dao).deleteAllMessages(CHANNEL_ID);
        verify(source, never()).start();
        verify(dest1, never()).start();
        verify(dest2, never()).start();
        assertEquals(DeployedState.STOPPED, channel.getCurrentState());
    }

    @Test
    public void removeAllMessages_deleteFails_rollsBackClosesAndPropagates() throws Exception {
        IllegalStateException failure = new IllegalStateException("delete failed");
        doThrow(failure).when(dao).deleteAllMessages(CHANNEL_ID);

        IllegalStateException thrown = assertThrows(IllegalStateException.class, () -> channel.removeAllMessages(false, false));

        assertSame(failure, thrown);
        verify(dao).rollback();
        verify(dao).close();
        verify(dao, never()).commit();
    }

    @Test
    public void removeAllMessages_commitFails_rollsBackClosesAndPropagates() throws Exception {
        IllegalStateException failure = new IllegalStateException("commit failed");
        doThrow(failure).when(dao).commit();

        IllegalStateException thrown = assertThrows(IllegalStateException.class, () -> channel.removeAllMessages(false, false));

        assertSame(failure, thrown);
        verify(dao).rollback();
        verify(dao).close();
    }

    @Test
    public void invalidateQueues_holdsEachInvalidationLockWhileInvalidatingAndReleasesIt() {
        AtomicBoolean held1 = new AtomicBoolean();
        AtomicBoolean held2 = new AtomicBoolean();
        doAnswer(invocation -> {
            held1.set(lock1.isHeldByCurrentThread());
            return null;
        }).when(queue1).invalidate(true, false);
        doAnswer(invocation -> {
            held2.set(lock2.isHeldByCurrentThread());
            return null;
        }).when(queue2).invalidate(true, false);

        channel.invalidateQueues();

        assertTrue(held1.get());
        assertTrue(held2.get());
        assertFalse(lock1.isLocked());
        assertFalse(lock2.isLocked());
    }

    @Test
    public void invalidateQueues_invalidateThrows_releasesInvalidationLockAndPropagates() {
        IllegalStateException failure = new IllegalStateException("invalidate failed");
        doThrow(failure).when(queue1).invalidate(true, false);

        IllegalStateException thrown = assertThrows(IllegalStateException.class, () -> channel.invalidateQueues());

        assertSame(failure, thrown);
        assertFalse(lock1.isLocked());
    }

    @Test
    public void removeContent_storageDisabled_doesNothing() {
        channel.getStorageSettings().setEnabled(false);
        channel.getStorageSettings().setRemoveContentOnCompletion(true);
        channel.getStorageSettings().setRemoveAttachmentsOnCompletion(true);

        channel.removeContent(dao, message(Status.SENT), MESSAGE_ID, false, false);
        channel.removeContent(dao, message(Status.SENT), MESSAGE_ID, false, true);

        verifyNoInteractions(dao);
    }

    @Test
    public void removeContent_noRemovalOptionEnabled_doesNothing() {
        channel.removeContent(dao, message(Status.SENT), MESSAGE_ID, false, false);
        channel.removeContent(dao, message(Status.SENT), MESSAGE_ID, false, true);

        verifyNoInteractions(dao);
    }

    @Test
    public void removeContent_withoutCommit_messageNotCompleted_doesNothing() {
        channel.getStorageSettings().setRemoveContentOnCompletion(true);
        channel.getStorageSettings().setRemoveAttachmentsOnCompletion(true);

        channel.removeContent(dao, message(Status.SENT, Status.QUEUED), MESSAGE_ID, false, false);

        verifyNoInteractions(dao);
    }

    @Test
    public void removeContent_withoutCommit_nullMessage_doesNothing() {
        channel.getStorageSettings().setRemoveContentOnCompletion(true);

        channel.removeContent(dao, null, MESSAGE_ID, false, false);

        verifyNoInteractions(dao);
    }

    @Test
    public void removeContent_withoutCommit_completedMessage_deletesAllContentWithoutCommitting() {
        channel.getStorageSettings().setRemoveContentOnCompletion(true);

        channel.removeContent(dao, message(Status.TRANSFORMED, Status.SENT, Status.FILTERED), MESSAGE_ID, false, false);

        verify(dao).deleteMessageContent(CHANNEL_ID, MESSAGE_ID);
        verifyNoMoreInteractions(dao);
    }

    @Test
    public void removeContent_withoutCommit_onlyFiltered_deletesContentOfFilteredConnectorsOnly() {
        channel.getStorageSettings().setRemoveContentOnCompletion(true);
        channel.getStorageSettings().setRemoveOnlyFilteredOnCompletion(true);

        channel.removeContent(dao, message(Status.TRANSFORMED, Status.FILTERED, Status.SENT, Status.FILTERED), MESSAGE_ID, false, false);

        verify(dao).deleteMessageContentByMetaDataIds(CHANNEL_ID, MESSAGE_ID, Set.of(1, 3));
        verifyNoMoreInteractions(dao);
    }

    @Test
    public void removeContent_withoutCommit_onlyFilteredButNoneFiltered_deletesNothing() {
        channel.getStorageSettings().setRemoveContentOnCompletion(true);
        channel.getStorageSettings().setRemoveOnlyFilteredOnCompletion(true);

        channel.removeContent(dao, message(Status.TRANSFORMED, Status.SENT), MESSAGE_ID, false, false);

        verifyNoInteractions(dao);
    }

    @Test
    public void removeContent_withoutCommit_attachmentsOnly_deletesAttachmentsAndNotContent() {
        channel.getStorageSettings().setRemoveAttachmentsOnCompletion(true);

        channel.removeContent(dao, message(Status.SENT), MESSAGE_ID, false, false);

        verify(dao).deleteMessageAttachments(CHANNEL_ID, MESSAGE_ID);
        verifyNoMoreInteractions(dao);
    }

    @Test
    public void removeContent_withCommit_sourceInError_returnsWithoutQueryingStatuses() {
        channel.getStorageSettings().setRemoveContentOnCompletion(true);

        channel.removeContent(dao, message(Status.ERROR, Status.SENT), MESSAGE_ID, false, true);

        verifyNoInteractions(dao);
    }

    @Test
    public void removeContent_withCommit_destinationInErrorWithoutQueue_returnsWithoutQueryingStatuses() {
        channel.getStorageSettings().setRemoveContentOnCompletion(true);

        channel.removeContent(dao, message(Status.TRANSFORMED, Status.ERROR), MESSAGE_ID, false, true);

        verifyNoInteractions(dao);
    }

    @Test
    public void removeContent_withCommit_destinationInErrorWithQueue_checksStoredStatuses() {
        channel.getStorageSettings().setRemoveContentOnCompletion(true);
        when(dest1.isQueueEnabled()).thenReturn(true);
        when(dao.getConnectorMessageStatuses(CHANNEL_ID, MESSAGE_ID, false)).thenReturn(Map.of(0, Status.TRANSFORMED, 1, Status.SENT));

        channel.removeContent(dao, message(Status.TRANSFORMED, Status.ERROR), MESSAGE_ID, false, true);

        InOrder inOrder = inOrder(dao);
        inOrder.verify(dao).getConnectorMessageStatuses(CHANNEL_ID, MESSAGE_ID, false);
        inOrder.verify(dao).deleteMessageContent(CHANNEL_ID, MESSAGE_ID);
        inOrder.verify(dao).commit();
    }

    @Test
    public void removeContent_withCommit_allStoredStatusesCompleted_deletesThenCommits() {
        channel.getStorageSettings().setRemoveContentOnCompletion(true);
        channel.getStorageSettings().setRemoveAttachmentsOnCompletion(true);
        when(dao.getConnectorMessageStatuses(CHANNEL_ID, MESSAGE_ID, true)).thenReturn(Map.of(0, Status.TRANSFORMED, 1, Status.SENT, 2, Status.FILTERED));

        channel.removeContent(dao, null, MESSAGE_ID, true, true);

        InOrder inOrder = inOrder(dao);
        inOrder.verify(dao).getConnectorMessageStatuses(CHANNEL_ID, MESSAGE_ID, true);
        inOrder.verify(dao).deleteMessageContent(CHANNEL_ID, MESSAGE_ID);
        inOrder.verify(dao).deleteMessageAttachments(CHANNEL_ID, MESSAGE_ID);
        inOrder.verify(dao).commit();
        verifyNoMoreInteractions(dao);
    }

    @Test
    public void removeContent_withCommit_contentOnly_keepsAttachments() {
        channel.getStorageSettings().setRemoveContentOnCompletion(true);
        when(dao.getConnectorMessageStatuses(CHANNEL_ID, MESSAGE_ID, true)).thenReturn(Map.of(0, Status.TRANSFORMED, 1, Status.SENT));

        channel.removeContent(dao, null, MESSAGE_ID, true, true);

        verify(dao).deleteMessageContent(CHANNEL_ID, MESSAGE_ID);
        verify(dao, never()).deleteMessageAttachments(anyString(), anyLong());
    }

    @Test
    public void removeContent_withCommit_storedStatusNotCompleted_deletesNothingAndDoesNotCommit() {
        channel.getStorageSettings().setRemoveContentOnCompletion(true);
        when(dao.getConnectorMessageStatuses(CHANNEL_ID, MESSAGE_ID, false)).thenReturn(Map.of(0, Status.TRANSFORMED, 1, Status.QUEUED));

        channel.removeContent(dao, message(Status.TRANSFORMED, Status.SENT), MESSAGE_ID, false, true);

        verify(dao).getConnectorMessageStatuses(CHANNEL_ID, MESSAGE_ID, false);
        verifyNoMoreInteractions(dao);
    }

    @Test
    public void removeContent_withCommit_onlyFiltered_deletesFilteredContentThenCommits() {
        channel.getStorageSettings().setRemoveContentOnCompletion(true);
        channel.getStorageSettings().setRemoveOnlyFilteredOnCompletion(true);
        when(dao.getConnectorMessageStatuses(CHANNEL_ID, MESSAGE_ID, false)).thenReturn(Map.of(0, Status.SENT, 1, Status.FILTERED, 2, Status.TRANSFORMED));

        channel.removeContent(dao, null, MESSAGE_ID, false, true);

        InOrder inOrder = inOrder(dao);
        inOrder.verify(dao).deleteMessageContentByMetaDataIds(CHANNEL_ID, MESSAGE_ID, Set.of(1));
        inOrder.verify(dao).commit();
        verify(dao, never()).deleteMessageContent(anyString(), anyLong());
    }

    @Test
    public void removeContent_withCommit_onlyFilteredButNoneFiltered_doesNotDeleteOrCommit() {
        channel.getStorageSettings().setRemoveContentOnCompletion(true);
        channel.getStorageSettings().setRemoveOnlyFilteredOnCompletion(true);
        when(dao.getConnectorMessageStatuses(CHANNEL_ID, MESSAGE_ID, false)).thenReturn(Map.of(0, Status.SENT, 1, Status.TRANSFORMED));

        channel.removeContent(dao, null, MESSAGE_ID, false, true);

        verify(dao).getConnectorMessageStatuses(CHANNEL_ID, MESSAGE_ID, false);
        verifyNoMoreInteractions(dao);
    }

    @Test
    public void removeContent_withCommit_onlyFilteredWithAttachments_deletesAttachmentsEvenWhenNoneFiltered() {
        channel.getStorageSettings().setRemoveContentOnCompletion(true);
        channel.getStorageSettings().setRemoveOnlyFilteredOnCompletion(true);
        channel.getStorageSettings().setRemoveAttachmentsOnCompletion(true);
        when(dao.getConnectorMessageStatuses(CHANNEL_ID, MESSAGE_ID, false)).thenReturn(Map.of(0, Status.SENT));

        channel.removeContent(dao, null, MESSAGE_ID, false, true);

        InOrder inOrder = inOrder(dao);
        inOrder.verify(dao).deleteMessageAttachments(CHANNEL_ID, MESSAGE_ID);
        inOrder.verify(dao).commit();
        verify(dao, never()).deleteMessageContentByMetaDataIds(anyString(), anyLong(), any());
        verify(dao, never()).deleteMessageContent(anyString(), anyLong());
    }

    @Test
    public void removeContent_withCommit_statusQueryFails_doesNotPropagateAndDeletesNothing() {
        channel.getStorageSettings().setRemoveContentOnCompletion(true);
        when(dao.getConnectorMessageStatuses(CHANNEL_ID, MESSAGE_ID, false)).thenThrow(new IllegalStateException("query failed"));

        channel.removeContent(dao, null, MESSAGE_ID, false, true);

        verify(dao, never()).deleteMessageContent(anyString(), anyLong());
        verify(dao, never()).commit();
    }

    @Test
    public void importMessage_assignsNewIdFromDaoAndMarksProcessedInThisChannel() throws Exception {
        Message message = message(Status.SENT);
        message.setChannelId(OTHER_CHANNEL_ID);
        message.setProcessed(false);

        channel.importMessage(message, dao);

        assertEquals(Long.valueOf(NEW_MESSAGE_ID), message.getMessageId());
        assertEquals(CHANNEL_ID, message.getChannelId());
        assertEquals(SERVER_ID, message.getServerId());
        assertTrue(message.isProcessed());
        verify(dao).insertMessage(message);
    }

    @Test
    public void importMessage_importIdDefaultsToTheOriginalMessageId() throws Exception {
        Message message = message(Status.SENT);

        channel.importMessage(message, dao);

        assertEquals(Long.valueOf(MESSAGE_ID), message.getImportId());
    }

    @Test
    public void importMessage_existingImportIdIsKept() throws Exception {
        Message message = message(Status.SENT);
        message.setImportId(3L);

        channel.importMessage(message, dao);

        assertEquals(Long.valueOf(3L), message.getImportId());
    }

    @Test
    public void importMessage_fromAnotherChannel_recordsTheOriginalChannelAsImportChannel() throws Exception {
        Message message = message(Status.SENT);
        message.setChannelId(OTHER_CHANNEL_ID);

        channel.importMessage(message, dao);

        assertEquals(OTHER_CHANNEL_ID, message.getImportChannelId());
    }

    @Test
    public void importMessage_fromTheSameChannel_leavesImportChannelUnset() throws Exception {
        Message message = message(Status.SENT);

        channel.importMessage(message, dao);

        assertNull(message.getImportChannelId());
    }

    @Test
    public void importMessage_existingImportChannelIsKept() throws Exception {
        Message message = message(Status.SENT);
        message.setChannelId(OTHER_CHANNEL_ID);
        message.setImportChannelId("first-channel");

        channel.importMessage(message, dao);

        assertEquals("first-channel", message.getImportChannelId());
    }

    @Test
    public void importMessage_insertsEachConnectorMessageWithMapsAndWithoutStatistics() throws Exception {
        Message message = message(Status.SENT, Status.FILTERED);
        ConnectorMessage sourceMessage = message.getConnectorMessages().get(0);
        ConnectorMessage destinationMessage = message.getConnectorMessages().get(1);

        channel.importMessage(message, dao);

        verify(dao).insertConnectorMessage(sourceMessage, true, false);
        verify(dao).insertConnectorMessage(destinationMessage, true, false);
        for (ConnectorMessage connectorMessage : List.of(sourceMessage, destinationMessage)) {
            assertEquals(NEW_MESSAGE_ID, connectorMessage.getMessageId());
            assertEquals(CHANNEL_ID, connectorMessage.getChannelId());
            assertEquals(SERVER_ID, connectorMessage.getServerId());
        }
    }

    @Test
    public void importMessage_statusesThatAreNotFinalBecomeErrorAndFinalOnesAreKept() throws Exception {
        Message message = message(Status.RECEIVED, Status.QUEUED, Status.PENDING, Status.FILTERED, Status.TRANSFORMED, Status.SENT, Status.ERROR);

        channel.importMessage(message, dao);

        List<Status> imported = new ArrayList<Status>();
        for (ConnectorMessage connectorMessage : message.getConnectorMessages().values()) {
            imported.add(connectorMessage.getStatus());
        }
        assertEquals(List.of(Status.ERROR, Status.ERROR, Status.ERROR, Status.FILTERED, Status.TRANSFORMED, Status.SENT, Status.ERROR), imported);
    }

    @Test
    public void importMessage_sourceEncodedDisabled_storesOnlyDestinationEncoded() throws Exception {
        channel.getStorageSettings().setStoreSourceEncoded(false);
        Message message = message(Status.SENT, Status.SENT);
        MessageContent sourceEncoded = content(ContentType.ENCODED, 0);
        MessageContent destinationEncoded = content(ContentType.ENCODED, 1);
        message.getConnectorMessages().get(0).setEncoded(sourceEncoded);
        message.getConnectorMessages().get(1).setEncoded(destinationEncoded);

        channel.importMessage(message, dao);

        verify(dao).insertMessageContent(destinationEncoded);
        verify(dao, never()).insertMessageContent(sourceEncoded);
    }

    @Test
    public void importMessage_destinationEncodedDisabled_storesOnlySourceEncoded() throws Exception {
        channel.getStorageSettings().setStoreDestinationEncoded(false);
        Message message = message(Status.SENT, Status.SENT);
        MessageContent sourceEncoded = content(ContentType.ENCODED, 0);
        MessageContent destinationEncoded = content(ContentType.ENCODED, 1);
        message.getConnectorMessages().get(0).setEncoded(sourceEncoded);
        message.getConnectorMessages().get(1).setEncoded(destinationEncoded);

        channel.importMessage(message, dao);

        verify(dao).insertMessageContent(sourceEncoded);
        verify(dao, never()).insertMessageContent(destinationEncoded);
    }

    @Test
    public void importMessage_contentIsRewrittenToTheNewMessageAndThisChannel() throws Exception {
        Message message = message(Status.SENT);
        MessageContent raw = content(ContentType.RAW, 0);
        message.getConnectorMessages().get(0).setRaw(raw);

        channel.importMessage(message, dao);

        assertEquals(NEW_MESSAGE_ID, raw.getMessageId());
        assertEquals(CHANNEL_ID, raw.getChannelId());
        verify(dao).insertMessageContent(raw);
    }

    @Test
    public void importMessage_insertsEveryContentTypeTheStorageSettingsKeep() throws Exception {
        Message message = message(Status.SENT);
        ConnectorMessage source = message.getConnectorMessages().get(0);
        List<MessageContent> contents = new ArrayList<MessageContent>();
        for (ContentType type : new ContentType[] { ContentType.PROCESSED_RAW, ContentType.TRANSFORMED, ContentType.SENT, ContentType.RESPONSE, ContentType.RESPONSE_TRANSFORMED, ContentType.PROCESSED_RESPONSE }) {
            MessageContent content = content(type, 0);
            source.setMessageContent(content);
            contents.add(content);
        }

        channel.importMessage(message, dao);

        for (MessageContent content : contents) {
            verify(dao).insertMessageContent(content);
        }
    }

    @Test
    public void importMessage_contentDisabledInStorageSettings_isNotInserted() throws Exception {
        channel.getStorageSettings().setStoreRaw(false);
        Message message = message(Status.SENT);
        message.getConnectorMessages().get(0).setRaw(content(ContentType.RAW, 0));

        channel.importMessage(message, dao);

        verify(dao, never()).insertMessageContent(any());
    }

    @Test
    public void importMessage_metaDataIsInsertedOnlyForConnectorMessagesWithValues() throws Exception {
        List<MetaDataColumn> columns = new ArrayList<MetaDataColumn>();
        columns.add(new MetaDataColumn("PATIENT", MetaDataColumnType.STRING, "patient"));
        channel.setMetaDataColumns(columns);
        Message message = message(Status.SENT, Status.SENT);
        ConnectorMessage withoutMetaData = message.getConnectorMessages().get(0);
        ConnectorMessage withMetaData = message.getConnectorMessages().get(1);
        withMetaData.getMetaDataMap().put("PATIENT", "Jane");

        channel.importMessage(message, dao);

        verify(dao).insertMetaData(withMetaData, columns);
        verify(dao, never()).insertMetaData(eq(withoutMetaData), any());
    }

    @Test
    public void importMessage_attachmentsAreInsertedUnderTheNewMessageId() throws Exception {
        Message message = message(Status.SENT);
        Attachment first = new Attachment("1", new byte[0], "text/plain");
        Attachment second = new Attachment("2", new byte[0], "text/plain");
        message.setAttachments(List.of(first, second));

        channel.importMessage(message, dao);

        verify(dao).insertMessageAttachment(CHANNEL_ID, NEW_MESSAGE_ID, first);
        verify(dao).insertMessageAttachment(CHANNEL_ID, NEW_MESSAGE_ID, second);
    }

    @Test
    public void importMessage_withCallersDao_neitherCommitsNorClosesIt() throws Exception {
        channel.importMessage(message(Status.SENT), dao);

        verify(dao, never()).commit();
        verify(dao, never()).close();
    }

    @Test
    public void importMessage_withoutDao_importsCommitsAndCloses() throws Exception {
        Message message = message(Status.SENT);

        channel.importMessage(message);

        InOrder inOrder = inOrder(dao);
        inOrder.verify(dao).insertMessage(message);
        inOrder.verify(dao).commit();
        inOrder.verify(dao).close();
        verify(dao, never()).rollback();
    }

    @Test
    public void importMessage_withoutDao_insertFails_rollsBackClosesAndPropagates() throws Exception {
        IllegalStateException failure = new IllegalStateException("insert failed");
        doThrow(failure).when(dao).insertMessage(any(Message.class));

        IllegalStateException thrown = assertThrows(IllegalStateException.class, () -> channel.importMessage(message(Status.SENT)));

        assertSame(failure, thrown);
        verify(dao).rollback();
        verify(dao).close();
        verify(dao, never()).commit();
    }
}
