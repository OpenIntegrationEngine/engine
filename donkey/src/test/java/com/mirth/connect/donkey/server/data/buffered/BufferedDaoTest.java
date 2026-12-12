// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.server.data.buffered;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import org.junit.Before;
import org.junit.Test;
import org.mockito.InOrder;

import com.mirth.connect.donkey.model.channel.MetaDataColumn;
import com.mirth.connect.donkey.model.channel.Ports;
import com.mirth.connect.donkey.model.message.ConnectorMessage;
import com.mirth.connect.donkey.model.message.Message;
import com.mirth.connect.donkey.model.message.MessageContent;
import com.mirth.connect.donkey.model.message.Status;
import com.mirth.connect.donkey.model.message.attachment.Attachment;
import com.mirth.connect.donkey.server.channel.Statistics;
import com.mirth.connect.donkey.server.data.DonkeyDao;
import com.mirth.connect.donkey.server.data.DonkeyDaoFactory;
import com.mirth.connect.donkey.server.data.StatisticsUpdater;
import com.mirth.connect.donkey.util.SerializerProvider;

/**
 * A BufferedDao queues writes and replays them, in call order, on a single delegate DAO that is
 * opened, committed and closed at commit time. Reads go straight to a fresh delegate and never
 * flush queued writes.
 */
public class BufferedDaoTest {

    private DonkeyDaoFactory delegateFactory;
    private DonkeyDao delegate;
    private SerializerProvider serializerProvider;
    private StatisticsUpdater updater;
    private BufferedDaoFactory factory;
    private DonkeyDao dao;

    @Before
    public void setUp() {
        delegateFactory = mock(DonkeyDaoFactory.class);
        delegate = mock(DonkeyDao.class);
        serializerProvider = mock(SerializerProvider.class);
        updater = mock(StatisticsUpdater.class);
        when(delegateFactory.getDao(serializerProvider)).thenReturn(delegate);
        factory = new BufferedDaoFactory(delegateFactory, serializerProvider, updater);
        dao = factory.getDao();
    }

    private static Set<Integer> ids(Integer... values) {
        return new HashSet<Integer>(Arrays.asList(values));
    }

    @Test
    public void writes_doNotReachTheDelegateBeforeCommit() {
        dao.insertMessage(mock(Message.class));
        dao.deleteMessage("ch-1", 11L);
        dao.createChannel("ch-2", 22L);

        verifyNoInteractions(delegateFactory, delegate);
    }

    @Test
    public void commit_replaysBufferedWritesInCallOrder() {
        Message message = mock(Message.class);
        ConnectorMessage cm1 = mock(ConnectorMessage.class);
        MessageContent content1 = mock(MessageContent.class);
        MessageContent batchItem = mock(MessageContent.class);
        List<MessageContent> batch = Collections.singletonList(batchItem);
        Attachment insertedAttachment = new Attachment("a-1", new byte[] { 1 }, "text/plain");
        Attachment updatedAttachment = new Attachment("a-2", new byte[] { 2 }, "text/xml");
        ConnectorMessage cm2 = mock(ConnectorMessage.class);
        List<MetaDataColumn> insertColumns = Collections.singletonList(mock(MetaDataColumn.class));
        ConnectorMessage cm3 = mock(ConnectorMessage.class);
        List<MetaDataColumn> storeColumns = Collections.singletonList(mock(MetaDataColumn.class));
        MessageContent content2 = mock(MessageContent.class);
        Statistics statistics = mock(Statistics.class);
        ConnectorMessage cm4 = mock(ConnectorMessage.class);
        ConnectorMessage cm5 = mock(ConnectorMessage.class);
        ConnectorMessage cm6 = mock(ConnectorMessage.class);
        ConnectorMessage cm7 = mock(ConnectorMessage.class);
        ConnectorMessage cm8 = mock(ConnectorMessage.class);
        ConnectorMessage cm9 = mock(ConnectorMessage.class);
        Set<Integer> deleteConnectorIds = ids(3);
        Set<Integer> deleteStatisticsIds = ids(4, 5);
        Set<Integer> deleteContentIds = ids(6);
        MetaDataColumn addedColumn = mock(MetaDataColumn.class);
        Set<Status> resetStatuses = new HashSet<Status>(Arrays.asList(Status.SENT));

        dao.insertMessage(message);
        dao.insertConnectorMessage(cm1, true, false);
        dao.insertMessageContent(content1);
        dao.insertMessageContentBatch(batch);
        dao.insertMessageAttachment("ch-1", 11L, insertedAttachment);
        dao.updateMessageAttachment("ch-2", 22L, updatedAttachment);
        dao.insertMetaData(cm2, insertColumns);
        dao.storeMetaData(cm3, storeColumns);
        dao.storeMessageContent(content2);
        dao.addChannelStatistics(statistics);
        dao.updateSendAttempts(cm4);
        dao.updateStatus(cm5, Status.ERROR);
        dao.updateErrors(cm6);
        dao.updateMaps(cm7);
        dao.updateSourceMap(cm8);
        dao.updateResponseMap(cm9);
        dao.markAsProcessed("ch-1", 12L);
        dao.resetMessage("ch-2", 23L);
        dao.deleteMessage("ch-1", 13L);
        dao.deleteConnectorMessages("ch-2", 24L, deleteConnectorIds);
        dao.deleteMessageStatistics("ch-1", 14L, deleteStatisticsIds);
        dao.deleteAllMessages("ch-2");
        dao.deleteMessageContent("ch-1", 15L);
        dao.deleteMessageContentByMetaDataIds("ch-2", 25L, deleteContentIds);
        dao.deleteMessageAttachments("ch-1", 16L);
        dao.createChannel("ch-2", 99L);
        dao.removeChannel("ch-1");
        dao.addMetaDataColumn("ch-2", addedColumn);
        dao.removeMetaDataColumn("ch-1", "col-1");
        dao.resetStatistics("ch-2", 7, resetStatuses);
        dao.resetAllStatistics("ch-1");

        dao.commit();

        InOrder order = inOrder(delegate);
        order.verify(delegate).insertMessage(message);
        order.verify(delegate).insertConnectorMessage(cm1, true, false);
        order.verify(delegate).insertMessageContent(content1);
        order.verify(delegate).insertMessageContentBatch(batch);
        order.verify(delegate).insertMessageAttachment("ch-1", 11L, insertedAttachment);
        order.verify(delegate).updateMessageAttachment("ch-2", 22L, updatedAttachment);
        order.verify(delegate).insertMetaData(cm2, insertColumns);
        order.verify(delegate).storeMetaData(cm3, storeColumns);
        order.verify(delegate).storeMessageContent(content2);
        order.verify(delegate).addChannelStatistics(statistics);
        order.verify(delegate).updateSendAttempts(cm4);
        order.verify(delegate).updateStatus(cm5, Status.ERROR);
        order.verify(delegate).updateErrors(cm6);
        order.verify(delegate).updateMaps(cm7);
        order.verify(delegate).updateSourceMap(cm8);
        order.verify(delegate).updateResponseMap(cm9);
        order.verify(delegate).markAsProcessed("ch-1", 12L);
        order.verify(delegate).resetMessage("ch-2", 23L);
        order.verify(delegate).deleteMessage("ch-1", 13L);
        order.verify(delegate).deleteConnectorMessages("ch-2", 24L, deleteConnectorIds);
        order.verify(delegate).deleteMessageStatistics("ch-1", 14L, deleteStatisticsIds);
        order.verify(delegate).deleteAllMessages("ch-2");
        order.verify(delegate).deleteMessageContent("ch-1", 15L);
        order.verify(delegate).deleteMessageContentByMetaDataIds("ch-2", 25L, deleteContentIds);
        order.verify(delegate).deleteMessageAttachments("ch-1", 16L);
        order.verify(delegate).createChannel("ch-2", 99L);
        order.verify(delegate).removeChannel("ch-1");
        order.verify(delegate).addMetaDataColumn("ch-2", addedColumn);
        order.verify(delegate).removeMetaDataColumn("ch-1", "col-1");
        order.verify(delegate).resetStatistics("ch-2", 7, resetStatuses);
        order.verify(delegate).resetAllStatistics("ch-1");
        order.verify(delegate).commit();
        order.verify(delegate).close();
        verify(delegateFactory, times(1)).getDao(serializerProvider);
    }

    @Test
    public void commit_replaysInCallOrderNotWriteTypeOrder() {
        Message message = mock(Message.class);

        dao.deleteMessage("ch-1", 11L);
        dao.insertMessage(message);
        dao.commit();

        InOrder order = inOrder(delegate);
        order.verify(delegate).deleteMessage("ch-1", 11L);
        order.verify(delegate).insertMessage(message);
        order.verify(delegate).commit();
    }

    @Test
    public void commit_withoutDurabilityCommitsTheDelegateWithoutDurabilityFlag() {
        dao.deleteMessage("ch-1", 11L);
        dao.commit();

        verify(delegate).commit();
        verify(delegate, never()).commit(true);
        verify(delegate, never()).commit(false);
    }

    @Test
    public void commitTrue_commitsTheDelegateDurably() {
        dao.deleteMessage("ch-1", 11L);
        dao.commit(true);

        verify(delegate).commit(true);
        verify(delegate, never()).commit(false);
        verify(delegate, never()).commit();
    }

    @Test
    public void commitFalse_commitsTheDelegateNonDurably() {
        dao.deleteMessage("ch-1", 11L);
        dao.commit(false);

        verify(delegate).commit(false);
        verify(delegate, never()).commit(true);
        verify(delegate, never()).commit();
    }

    @Test
    public void commit_withNothingBufferedNeverOpensADelegate() {
        dao.commit();
        dao.commit(true);

        verifyNoInteractions(delegateFactory);
    }

    @Test
    public void commit_emptiesTheBufferSoWritesReplayOnce() {
        dao.deleteMessage("ch-1", 11L);
        dao.commit();
        dao.commit();

        verify(delegateFactory, times(1)).getDao(serializerProvider);
        verify(delegate, times(1)).deleteMessage("ch-1", 11L);
        verify(delegate, times(1)).commit();
    }

    @Test
    public void rollback_discardsBufferedWrites() {
        dao.deleteMessage("ch-1", 11L);
        dao.rollback();
        dao.commit();

        verifyNoInteractions(delegateFactory);
    }

    @Test
    public void isClosed_isFalseUntilCloseIsCalled() {
        assertFalse(dao.isClosed());

        dao.close();

        assertTrue(dao.isClosed());
    }

    @Test
    public void commit_afterCloseOpensNoDelegate() {
        dao.deleteMessage("ch-1", 11L);
        dao.close();

        dao.commit();

        verifyNoInteractions(delegateFactory);
    }

    @Test
    public void commit_whenAReplayedWriteThrowsRethrowsRollsBackAndClosesWithoutCommitting() {
        RuntimeException failure = new RuntimeException("write failed");
        doThrow(failure).when(delegate).deleteMessage("ch-1", 11L);
        dao.deleteMessage("ch-1", 11L);

        try {
            dao.commit();
            fail("expected the delegate failure to propagate");
        } catch (RuntimeException e) {
            assertSame(failure, e);
        }

        InOrder order = inOrder(delegate);
        order.verify(delegate).rollback();
        order.verify(delegate).close();
        verify(delegate, never()).commit();
        verify(delegate, never()).commit(anyBoolean());
    }

    @Test
    public void commit_whenTheDelegateCommitThrowsRethrowsRollsBackAndCloses() {
        RuntimeException failure = new RuntimeException("commit failed");
        doThrow(failure).when(delegate).commit();
        dao.deleteMessage("ch-1", 11L);

        try {
            dao.commit();
            fail("expected the delegate failure to propagate");
        } catch (RuntimeException e) {
            assertSame(failure, e);
        }

        InOrder order = inOrder(delegate);
        order.verify(delegate).commit();
        order.verify(delegate).rollback();
        order.verify(delegate).close();
    }

    @Test
    public void commit_whenRollbackAlsoThrowsTheOriginalExceptionPropagatesAndTheDelegateIsClosed() {
        RuntimeException failure = new RuntimeException("commit failed");
        doThrow(failure).when(delegate).commit();
        doThrow(new IllegalStateException("rollback failed")).when(delegate).rollback();
        dao.deleteMessage("ch-1", 11L);

        try {
            dao.commit();
            fail("expected the delegate failure to propagate");
        } catch (RuntimeException e) {
            assertSame(failure, e);
        }

        verify(delegate).rollback();
        verify(delegate).close();
    }

    @Test
    public void delegate_receivesTheFactoryDefaultSettingsBeforeAnyReplayedWrite() {
        dao.deleteMessage("ch-1", 11L);
        dao.commit();

        InOrder order = inOrder(delegate);
        order.verify(delegate).setEncryptData(false, false, false);
        order.verify(delegate).setDecryptData(true);
        order.verify(delegate).setStatisticsUpdater(updater);
        order.verify(delegate).deleteMessage("ch-1", 11L);
        order.verify(delegate).commit();
    }

    @Test
    public void delegate_receivesTheSettingsChangedOnTheFactoryBeforeGetDao() {
        StatisticsUpdater other = mock(StatisticsUpdater.class);
        boolean[][] triples = { { true, false, false }, { false, true, false }, { false, false, true } };

        for (boolean[] t : triples) {
            factory.setEncryptData(t[0], t[1], t[2]);
            factory.setDecryptData(false);
            factory.setStatisticsUpdater(other);
            DonkeyDao created = factory.getDao();
            created.deleteMessage("ch-1", 11L);
            created.commit();

            verify(delegate).setEncryptData(t[0], t[1], t[2]);
        }

        verify(delegate, times(3)).setDecryptData(false);
        verify(delegate, times(3)).setStatisticsUpdater(other);
        verify(delegate, never()).setDecryptData(true);
        verify(delegate, never()).setStatisticsUpdater(updater);
    }

    @Test
    public void delegate_receivesTheSettingsChangedOnTheDaoAfterCreation() {
        StatisticsUpdater other = mock(StatisticsUpdater.class);
        boolean[][] triples = { { true, false, false }, { false, true, false }, { false, false, true } };

        for (boolean[] t : triples) {
            dao.setEncryptData(t[0], t[1], t[2]);
            dao.setDecryptData(false);
            dao.setStatisticsUpdater(other);
            dao.deleteMessage("ch-1", 11L);
            dao.commit();

            verify(delegate).setEncryptData(t[0], t[1], t[2]);
        }

        verify(delegate, times(3)).setDecryptData(false);
        verify(delegate, times(3)).setStatisticsUpdater(other);
        verify(delegate, never()).setDecryptData(true);
        verify(delegate, never()).setStatisticsUpdater(updater);
    }

    private <T> void assertReadGoesStraightToAFreshDelegate(Function<DonkeyDao, T> read, T expected) {
        when(read.apply(delegate)).thenReturn(expected);

        T actual = read.apply(dao);

        assertEquals(expected, actual);
        verify(delegateFactory, times(1)).getDao(serializerProvider);
        verify(delegate).setEncryptData(false, false, false);
        verify(delegate).setDecryptData(true);
        verify(delegate).setStatisticsUpdater(updater);
        verify(delegate).close();
        verify(delegate, never()).commit();
        verify(delegate, never()).commit(true);
        verify(delegate, never()).commit(false);
    }

    @Test
    public void initTableStructure_readsFromAFreshDelegate() {
        assertReadGoesStraightToAFreshDelegate(d -> d.initTableStructure(), true);
    }

    @Test
    public void getLocalChannelIds_readsFromAFreshDelegate() {
        Map<String, Long> ids = new HashMap<String, Long>();
        ids.put("ch-1", 5L);
        assertReadGoesStraightToAFreshDelegate(d -> d.getLocalChannelIds(), ids);
    }

    @Test
    public void selectMaxLocalChannelId_readsFromAFreshDelegate() {
        assertReadGoesStraightToAFreshDelegate(d -> d.selectMaxLocalChannelId(), 77L);
    }

    @Test
    public void getMaxMessageId_readsFromAFreshDelegate() {
        assertReadGoesStraightToAFreshDelegate(d -> d.getMaxMessageId("ch-1"), 101L);
    }

    @Test
    public void getMinMessageId_readsFromAFreshDelegate() {
        assertReadGoesStraightToAFreshDelegate(d -> d.getMinMessageId("ch-2"), 102L);
    }

    @Test
    public void getMessageAttachmentsByMessageId_readsFromAFreshDelegate() {
        List<Attachment> attachments = Collections.singletonList(new Attachment("a-1", new byte[] { 1 }, "text/plain"));
        assertReadGoesStraightToAFreshDelegate(d -> d.getMessageAttachment("ch-1", 11L), attachments);
    }

    @Test
    public void getMessageAttachmentByAttachmentId_readsFromAFreshDelegate() {
        Attachment attachment = new Attachment("a-2", new byte[] { 2 }, "text/xml");
        assertReadGoesStraightToAFreshDelegate(d -> d.getMessageAttachment("ch-2", "a-2", 22L), attachment);
    }

    @Test
    public void getPendingConnectorMessages_readsFromAFreshDelegate() {
        List<Message> messages = Collections.singletonList(mock(Message.class));
        assertReadGoesStraightToAFreshDelegate(d -> d.getPendingConnectorMessages("ch-1", "srv-1", 13, 14L), messages);
    }

    @Test
    public void getMessages_readsFromAFreshDelegate() {
        List<Message> messages = Collections.singletonList(mock(Message.class));
        assertReadGoesStraightToAFreshDelegate(d -> d.getMessages("ch-2", Arrays.asList(21L, 22L)), messages);
    }

    @Test
    public void getConnectorMessagesByStatus_readsFromAFreshDelegate() {
        List<ConnectorMessage> messages = Collections.singletonList(mock(ConnectorMessage.class));
        assertReadGoesStraightToAFreshDelegate(d -> d.getConnectorMessages("ch-1", "srv-1", 3, Status.ERROR, 4, 5, 6L, 7L), messages);
    }

    @Test
    public void getConnectorMessagesWithContentFlag_readsFromAFreshDelegate() {
        List<ConnectorMessage> messages = Collections.singletonList(mock(ConnectorMessage.class));
        assertReadGoesStraightToAFreshDelegate(d -> d.getConnectorMessages("ch-2", 33L, ids(1, 2), true), messages);
    }

    @Test
    public void getConnectorMessagesByMetaDataIds_readsFromAFreshDelegate() {
        Map<Integer, ConnectorMessage> messages = new HashMap<Integer, ConnectorMessage>();
        messages.put(1, mock(ConnectorMessage.class));
        assertReadGoesStraightToAFreshDelegate(d -> d.getConnectorMessages("ch-1", 34L, Arrays.asList(1, 2)), messages);
    }

    @Test
    public void getConnectorMessageCount_readsFromAFreshDelegate() {
        assertReadGoesStraightToAFreshDelegate(d -> d.getConnectorMessageCount("ch-1", "srv-1", 2, Status.SENT), 41);
    }

    @Test
    public void getConnectorMessageMaxMessageId_readsFromAFreshDelegate() {
        assertReadGoesStraightToAFreshDelegate(d -> d.getConnectorMessageMaxMessageId("ch-2", "srv-2", 3, Status.FILTERED), 4242L);
    }

    @Test
    public void getConnectorMessageStatuses_readsFromAFreshDelegate() {
        Map<Integer, Status> statuses = new HashMap<Integer, Status>();
        statuses.put(0, Status.QUEUED);
        assertReadGoesStraightToAFreshDelegate(d -> d.getConnectorMessageStatuses("ch-1", 35L, true), statuses);
    }

    @Test
    public void getUnfinishedMessages_readsFromAFreshDelegate() {
        List<Message> messages = Collections.singletonList(mock(Message.class));
        assertReadGoesStraightToAFreshDelegate(d -> d.getUnfinishedMessages("ch-2", "srv-2", 15, 16L), messages);
    }

    @Test
    public void getMetaDataColumns_readsFromAFreshDelegate() {
        List<MetaDataColumn> columns = Collections.singletonList(mock(MetaDataColumn.class));
        assertReadGoesStraightToAFreshDelegate(d -> d.getMetaDataColumns("ch-1"), columns);
    }

    @Test
    public void getChannelStatistics_readsFromAFreshDelegate() {
        assertReadGoesStraightToAFreshDelegate(d -> d.getChannelStatistics("srv-1"), mock(Statistics.class));
    }

    @Test
    public void getChannelTotalStatistics_readsFromAFreshDelegate() {
        assertReadGoesStraightToAFreshDelegate(d -> d.getChannelTotalStatistics("srv-2"), mock(Statistics.class));
    }

    @Test
    public void getPortsInUse_readsFromAFreshDelegate() {
        List<Ports> ports = Collections.singletonList(new Ports("ch-1", "name-1", "6661"));
        assertReadGoesStraightToAFreshDelegate(d -> d.getPortsInUse(), ports);
    }

    @Test
    public void getNextMessageId_commitsTheDelegateBeforeClosingIt() {
        when(delegate.getNextMessageId("ch-1")).thenReturn(55L);

        long id = dao.getNextMessageId("ch-1");

        assertEquals(55L, id);
        InOrder order = inOrder(delegate);
        order.verify(delegate).getNextMessageId("ch-1");
        order.verify(delegate).commit();
        order.verify(delegate).close();
    }

    @Test
    public void read_closesTheDelegateEvenWhenItThrows() {
        RuntimeException failure = new RuntimeException("read failed");
        when(delegate.getMaxMessageId("ch-1")).thenThrow(failure);

        try {
            dao.getMaxMessageId("ch-1");
            fail("expected the delegate failure to propagate");
        } catch (RuntimeException e) {
            assertSame(failure, e);
        }

        verify(delegate).close();
    }

    @Test
    public void read_leavesBufferedWritesQueuedForTheNextCommit() {
        Message message = mock(Message.class);
        dao.insertMessage(message);

        dao.getMaxMessageId("ch-1");

        verify(delegate, never()).insertMessage(message);
        verify(delegate, never()).commit();

        dao.commit();

        verify(delegate, times(1)).insertMessage(message);
        verify(delegate, times(1)).commit();
    }
}
