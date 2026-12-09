// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.server.data.passthru;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import com.mirth.connect.donkey.model.channel.MetaDataColumn;
import com.mirth.connect.donkey.model.message.ConnectorMessage;
import com.mirth.connect.donkey.model.message.Message;
import com.mirth.connect.donkey.model.message.MessageContent;
import com.mirth.connect.donkey.model.message.Status;
import com.mirth.connect.donkey.model.message.attachment.Attachment;
import com.mirth.connect.donkey.server.channel.Statistics;
import com.mirth.connect.donkey.server.controllers.ChannelController;
import com.mirth.connect.donkey.server.data.StatisticsUpdater;

/**
 * A PassthruDao stores nothing: every write is a no-op except the ones that feed the in-memory
 * statistics, which are applied to the engine's statistics on commit and handed to the
 * StatisticsUpdater.
 */
public class PassthruDaoTest {

    private static class RecordingUpdater implements StatisticsUpdater {
        final List<Map<String, Map<Integer, Map<Status, Long>>>> snapshots = new ArrayList<Map<String, Map<Integer, Map<Status, Long>>>>();
        final List<Boolean> emptyAtCall = new ArrayList<Boolean>();

        @Override
        public void update(Statistics statistics) {
            snapshots.add(statistics.getStats());
            emptyAtCall.add(statistics.isEmpty());
        }
    }

    private MockedStatic<ChannelController> channelControllerStatic;
    private ChannelController channelController;
    private Statistics current;
    private Statistics total;
    private RecordingUpdater updater;
    private PassthruDao dao;

    @Before
    public void setUp() {
        current = new Statistics(false);
        total = new Statistics(false);
        channelController = mock(ChannelController.class);
        when(channelController.getStatistics()).thenReturn(current);
        when(channelController.getTotalStatistics()).thenReturn(total);
        channelControllerStatic = Mockito.mockStatic(ChannelController.class);
        channelControllerStatic.when(ChannelController::getInstance).thenReturn(channelController);
        updater = new RecordingUpdater();
        dao = newDao();
    }

    @After
    public void tearDown() {
        channelControllerStatic.close();
    }

    private PassthruDao newDao() {
        PassthruDao created = new PassthruDao();
        created.setStatisticsUpdater(updater);
        return created;
    }

    private static ConnectorMessage connectorMessage(String channelId, int metaDataId, Status status) {
        return new ConnectorMessage(channelId, channelId + "-name", 11L, metaDataId, "srv-1", Calendar.getInstance(), status);
    }

    private static long count(Statistics statistics, String channelId, Integer metaDataId, Status status) {
        return statistics.getConnectorStats(channelId, metaDataId).get(status);
    }

    private static void seed(Statistics statistics, String channelId, int metaDataId, Status status, long amount) {
        statistics.update(channelId, metaDataId, Collections.singletonMap(status, amount));
    }

    @Test
    public void insertConnectorMessageWithUpdateStats_countsTheStatusOnCommitOnly() {
        dao.insertConnectorMessage(connectorMessage("ch-1", 1, Status.SENT), false, true);

        assertEquals(0L, count(current, "ch-1", 1, Status.SENT));
        assertEquals(0L, count(total, "ch-1", 1, Status.SENT));

        dao.commit();

        assertEquals(1L, count(current, "ch-1", 1, Status.SENT));
        assertEquals(1L, count(total, "ch-1", 1, Status.SENT));
        assertEquals(1L, count(current, "ch-1", null, Status.SENT));
        assertEquals(0L, count(current, "ch-1", 1, Status.ERROR));
    }

    @Test
    public void insertConnectorMessageWithoutUpdateStats_changesNoStatistics() {
        dao.insertConnectorMessage(connectorMessage("ch-1", 1, Status.SENT), true, false);
        dao.commit();

        assertEquals(0L, count(current, "ch-1", 1, Status.SENT));
        assertEquals(0L, count(total, "ch-1", 1, Status.SENT));
        assertTrue(updater.emptyAtCall.get(0));
    }

    @Test
    public void updateStatus_countsTheNewStatusAndDecrementsThePreviousOne() {
        dao.insertConnectorMessage(connectorMessage("ch-1", 1, Status.ERROR), false, true);
        dao.commit();

        dao.updateStatus(connectorMessage("ch-1", 1, Status.SENT), Status.ERROR);
        dao.commit();

        assertEquals(0L, count(current, "ch-1", 1, Status.ERROR));
        assertEquals(1L, count(current, "ch-1", 1, Status.SENT));
        assertEquals(0L, count(total, "ch-1", 1, Status.ERROR));
        assertEquals(1L, count(total, "ch-1", 1, Status.SENT));
    }

    @Test
    public void updateStatus_doesNotDecrementReceived() {
        dao.insertConnectorMessage(connectorMessage("ch-1", 1, Status.RECEIVED), false, true);
        dao.commit();

        dao.updateStatus(connectorMessage("ch-1", 1, Status.SENT), Status.RECEIVED);
        dao.commit();

        assertEquals(1L, count(current, "ch-1", 1, Status.RECEIVED));
        assertEquals(1L, count(current, "ch-1", 1, Status.SENT));
        assertEquals(1L, count(total, "ch-1", 1, Status.RECEIVED));
    }

    @Test
    public void rollback_discardsUncommittedCounts() {
        dao.insertConnectorMessage(connectorMessage("ch-1", 1, Status.SENT), false, true);
        dao.rollback();
        dao.commit();

        assertEquals(0L, count(current, "ch-1", 1, Status.SENT));
        assertEquals(0L, count(total, "ch-1", 1, Status.SENT));
        assertTrue(updater.emptyAtCall.get(0));
    }

    @Test
    public void commit_handsTheTransactionCountsToTheUpdaterThenClearsThem() {
        dao.insertConnectorMessage(connectorMessage("ch-1", 1, Status.SENT), false, true);

        dao.commit();

        assertEquals(1, updater.snapshots.size());
        assertEquals(Long.valueOf(1L), updater.snapshots.get(0).get("ch-1").get(1).get(Status.SENT));

        dao.commit();

        assertEquals(2, updater.snapshots.size());
        assertTrue(updater.emptyAtCall.get(1));
        assertEquals(1L, count(current, "ch-1", 1, Status.SENT));
        assertEquals(1L, count(total, "ch-1", 1, Status.SENT));
    }

    @Test
    public void commit_withoutAStatisticsUpdaterStillUpdatesTheStatistics() {
        PassthruDao noUpdater = new PassthruDao();

        noUpdater.insertConnectorMessage(connectorMessage("ch-1", 2, Status.ERROR), false, true);
        noUpdater.commit();

        assertEquals(1L, count(current, "ch-1", 2, Status.ERROR));
        assertEquals(1L, count(total, "ch-1", 2, Status.ERROR));
    }

    @Test
    public void resetStatistics_zeroesOnlyTheNamedStatusesOfThatConnectorInTheCurrentStatistics() {
        seed(current, "ch-1", 1, Status.ERROR, 3L);
        seed(current, "ch-1", 1, Status.SENT, 2L);
        seed(current, "ch-1", 2, Status.ERROR, 4L);
        seed(total, "ch-1", 1, Status.ERROR, 3L);

        dao.resetStatistics("ch-1", 1, new HashSet<Status>(Arrays.asList(Status.ERROR)));
        dao.commit();

        assertEquals(0L, count(current, "ch-1", 1, Status.ERROR));
        assertEquals(2L, count(current, "ch-1", 1, Status.SENT));
        assertEquals(4L, count(current, "ch-1", 2, Status.ERROR));
        assertEquals(3L, count(total, "ch-1", 1, Status.ERROR));
    }

    @Test
    public void resetStatistics_appliesEveryResetInTheTransaction() {
        seed(current, "ch-1", 1, Status.ERROR, 3L);
        seed(current, "ch-1", 2, Status.ERROR, 4L);

        dao.resetStatistics("ch-1", 1, new HashSet<Status>(Arrays.asList(Status.ERROR)));
        dao.resetStatistics("ch-1", 2, new HashSet<Status>(Arrays.asList(Status.ERROR)));
        dao.commit();

        assertEquals(0L, count(current, "ch-1", 1, Status.ERROR));
        assertEquals(0L, count(current, "ch-1", 2, Status.ERROR));
    }

    @Test
    public void removeChannel_dropsThatChannelFromCurrentAndTotalStatisticsIncludingSameTransactionCounts() {
        seed(current, "ch-1", 1, Status.SENT, 5L);
        seed(current, "ch-2", 1, Status.SENT, 2L);
        seed(total, "ch-1", 1, Status.SENT, 5L);
        seed(total, "ch-2", 1, Status.SENT, 2L);

        dao.insertConnectorMessage(connectorMessage("ch-1", 1, Status.SENT), false, true);
        dao.removeChannel("ch-1");
        dao.commit();

        assertFalse(current.getStats().containsKey("ch-1"));
        assertFalse(total.getStats().containsKey("ch-1"));
        assertEquals(2L, count(current, "ch-2", 1, Status.SENT));
        assertEquals(2L, count(total, "ch-2", 1, Status.SENT));
    }

    @Test
    public void commit_whenTheControllerHasNoStatisticsLoadedStillReportsToTheUpdater() {
        when(channelController.getStatistics()).thenReturn(null);
        when(channelController.getTotalStatistics()).thenReturn(null);
        PassthruDao unloaded = newDao();

        unloaded.removeChannel("ch-1");
        unloaded.commit();

        assertEquals(1, updater.snapshots.size());
        assertTrue(updater.emptyAtCall.get(0));
    }

    @Test
    public void storageWrites_doNotChangeStatistics() {
        seed(current, "ch-1", 1, Status.SENT, 2L);
        seed(total, "ch-1", 1, Status.SENT, 2L);
        Map<String, Map<Integer, Map<Status, Long>>> currentBefore = current.getStats();
        Map<String, Map<Integer, Map<Status, Long>>> totalBefore = total.getStats();
        ConnectorMessage cm = connectorMessage("ch-1", 1, Status.ERROR);
        List<MetaDataColumn> columns = Collections.singletonList(mock(MetaDataColumn.class));
        Set<Integer> metaDataIds = new HashSet<Integer>(Arrays.asList(1, 2));
        Attachment attachment = new Attachment("a-1", new byte[] { 1 }, "text/plain");
        MessageContent content = mock(MessageContent.class);

        dao.insertMessage(mock(Message.class));
        dao.insertMessageContent(content);
        dao.insertMessageAttachment("ch-1", 11L, attachment);
        dao.updateMessageAttachment("ch-1", 11L, attachment);
        dao.insertMetaData(cm, columns);
        dao.storeMetaData(cm, columns);
        dao.storeMessageContent(content);
        dao.addChannelStatistics(mock(Statistics.class));
        dao.updateSendAttempts(cm);
        dao.updateErrors(cm);
        dao.updateMaps(cm);
        dao.updateSourceMap(cm);
        dao.updateResponseMap(cm);
        dao.markAsProcessed("ch-1", 11L);
        dao.resetMessage("ch-1", 11L);
        dao.createChannel("ch-1", 5L);
        dao.checkAndCreateChannelTables();
        dao.deleteAllMessages("ch-1");
        dao.deleteMessageContent("ch-1", 11L);
        dao.deleteMessageContentByMetaDataIds("ch-1", 11L, metaDataIds);
        dao.deleteMessageAttachments("ch-1", 11L);
        dao.addMetaDataColumn("ch-1", columns.get(0));
        dao.removeMetaDataColumn("ch-1", "col-1");
        dao.deleteMessage("ch-1", 11L);
        dao.deleteConnectorMessages("ch-1", 11L, metaDataIds);
        dao.deleteMessageStatistics("ch-1", 11L, metaDataIds);
        dao.insertMessageContentBatch(Collections.singletonList(content));
        dao.commit();

        assertEquals(currentBefore, current.getStats());
        assertEquals(totalBefore, total.getStats());
        assertTrue(updater.emptyAtCall.get(0));
    }

    @Test
    public void reads_reportNoStoredData() {
        assertFalse(dao.initTableStructure());
        assertTrue(dao.getLocalChannelIds().isEmpty());
        assertEquals(Long.valueOf(1L), dao.selectMaxLocalChannelId());
        assertEquals(1L, dao.getMaxMessageId("ch-1"));
        assertEquals(1L, dao.getMinMessageId("ch-1"));
        assertEquals(1L, dao.getNextMessageId("ch-1"));
        assertTrue(dao.getMessageAttachment("ch-1", 11L).isEmpty());
        assertNotNull(dao.getMessageAttachment("ch-1", "a-1", 11L));
        assertTrue(dao.getPendingConnectorMessages("ch-1", "srv-1", 5, 6L).isEmpty());
        assertTrue(dao.getMessages("ch-1", Arrays.asList(1L, 2L)).isEmpty());
        assertTrue(dao.getConnectorMessages("ch-1", "srv-1", 1, Status.SENT, 0, 5, 1L, 9L).isEmpty());
        assertTrue(dao.getConnectorMessages("ch-1", 11L, Arrays.asList(0, 1)).isEmpty());
        assertEquals(0, dao.getConnectorMessageCount("ch-1", "srv-1", 1, Status.SENT));
        assertEquals(0L, dao.getConnectorMessageMaxMessageId("ch-1", "srv-1", 1, Status.SENT));
        assertTrue(dao.getConnectorMessageStatuses("ch-1", 11L, true).isEmpty());
        assertTrue(dao.getUnfinishedMessages("ch-1", "srv-1", 5, 6L).isEmpty());
        assertTrue(dao.getMetaDataColumns("ch-1").isEmpty());
        assertTrue(dao.getPortsInUse().isEmpty());

        Statistics channelStatistics = dao.getChannelStatistics("srv-1");
        Statistics totalStatistics = dao.getChannelTotalStatistics("srv-1");
        assertNotNull(channelStatistics);
        assertTrue(channelStatistics.isEmpty());
        assertNotNull(totalStatistics);
        assertTrue(totalStatistics.isEmpty());
    }

    @Test
    public void isClosed_isFalseUntilCloseIsCalled() {
        assertFalse(dao.isClosed());

        dao.close();

        assertTrue(dao.isClosed());
    }
}
