// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.server.controllers;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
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
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.InOrder;

import com.mirth.connect.donkey.model.channel.Ports;
import com.mirth.connect.donkey.model.message.Status;
import com.mirth.connect.donkey.server.Donkey;
import com.mirth.connect.donkey.server.channel.Statistics;
import com.mirth.connect.donkey.server.data.DonkeyDao;
import com.mirth.connect.donkey.server.data.DonkeyDaoException;
import com.mirth.connect.donkey.server.data.DonkeyDaoFactory;
import com.mirth.connect.donkey.testing.StaticOverride;

/** ChannelController commits on success, rolls back on failure, and always closes the DAO. */
public class ChannelControllerTransactionTest {

    private StaticOverride donkeyOverride;
    private DonkeyDaoFactory writeFactory;
    private DonkeyDaoFactory readOnlyFactory;
    private DonkeyDao writeDao;
    private DonkeyDao readOnlyDao;
    private ChannelController controller;

    @Before
    public void setUp() {
        Donkey donkey = mock(Donkey.class);
        writeFactory = mock(DonkeyDaoFactory.class);
        readOnlyFactory = mock(DonkeyDaoFactory.class);
        writeDao = mock(DonkeyDao.class);
        readOnlyDao = mock(DonkeyDao.class);
        when(donkey.getDaoFactory()).thenReturn(writeFactory);
        when(donkey.getReadOnlyDaoFactory()).thenReturn(readOnlyFactory);
        when(writeFactory.getDao()).thenReturn(writeDao);
        when(readOnlyFactory.getDao()).thenReturn(readOnlyDao);

        donkeyOverride = StaticOverride.install(Donkey.class, "instance", donkey);
        controller = new ChannelController();
    }

    @After
    public void tearDown() {
        donkeyOverride.close();
    }

    private static Map<String, Long> localIds(String... channelIds) {
        Map<String, Long> ids = new LinkedHashMap<>();
        long next = 1;
        for (String channelId : channelIds) {
            ids.put(channelId, next++);
        }
        return ids;
    }

    @Test
    public void removeChannel_commitsThenClosesWithoutRollback() {
        controller.removeChannel("c1");

        InOrder order = inOrder(writeDao);
        order.verify(writeDao).removeChannel("c1");
        order.verify(writeDao).commit();
        order.verify(writeDao).close();
        verify(writeDao, never()).rollback();
        verifyNoInteractions(readOnlyFactory);
    }

    @Test
    public void removeChannel_rollsBackAndClosesWhenTheDaoFails() {
        RuntimeException failure = new DonkeyDaoException("remove failed");
        doThrow(failure).when(writeDao).removeChannel("c1");

        assertSame(failure, assertThrows(DonkeyDaoException.class, () -> controller.removeChannel("c1")));

        InOrder order = inOrder(writeDao);
        order.verify(writeDao).rollback();
        order.verify(writeDao).close();
        verify(writeDao, never()).commit();
    }

    @Test
    public void removeChannel_stillClosesAndPropagatesTheOriginalFailureWhenRollbackThrows() {
        RuntimeException failure = new DonkeyDaoException("remove failed");
        doThrow(failure).when(writeDao).removeChannel("c1");
        doThrow(new IllegalStateException("rollback failed")).when(writeDao).rollback();

        assertSame(failure, assertThrows(RuntimeException.class, () -> controller.removeChannel("c1")));

        verify(writeDao).rollback();
        verify(writeDao).close();
    }

    @Test
    public void resetStatistics_commitsAfterEachConnectorThenClosesOnce() {
        Map<String, List<Integer>> connectors = new LinkedHashMap<>();
        connectors.put("A", Arrays.asList(0, 1));
        connectors.put("B", Arrays.asList(2));
        Set<Status> statuses = EnumSet.of(Status.RECEIVED, Status.ERROR);

        controller.resetStatistics(connectors, statuses);

        InOrder order = inOrder(writeDao);
        order.verify(writeDao).resetStatistics("A", 0, statuses);
        order.verify(writeDao).commit();
        order.verify(writeDao).resetStatistics("A", 1, statuses);
        order.verify(writeDao).commit();
        order.verify(writeDao).resetStatistics("B", 2, statuses);
        order.verify(writeDao).commit();
        order.verify(writeDao).close();
        verify(writeDao, times(3)).commit();
        verify(writeDao, times(1)).close();
        verify(writeDao, never()).rollback();
    }

    @Test
    public void resetStatistics_rollsBackWhenALaterConnectorFailsAfterAnEarlierCommit() {
        Map<String, List<Integer>> connectors = new LinkedHashMap<>();
        connectors.put("A", Arrays.asList(0, 1));
        Set<Status> statuses = EnumSet.of(Status.RECEIVED);
        RuntimeException failure = new DonkeyDaoException("reset failed");
        doThrow(failure).when(writeDao).resetStatistics("A", 1, statuses);

        assertSame(failure, assertThrows(DonkeyDaoException.class, () -> controller.resetStatistics(connectors, statuses)));

        InOrder order = inOrder(writeDao);
        order.verify(writeDao).commit();
        order.verify(writeDao).rollback();
        order.verify(writeDao).close();
        verify(writeDao, times(1)).commit();
    }

    @Test
    public void resetAllStatistics_commitsAfterEachChannelThenCloses() {
        when(writeDao.getLocalChannelIds()).thenReturn(localIds("A", "B"));

        controller.resetAllStatistics();

        InOrder order = inOrder(writeDao);
        order.verify(writeDao).resetAllStatistics("A");
        order.verify(writeDao).commit();
        order.verify(writeDao).resetAllStatistics("B");
        order.verify(writeDao).commit();
        order.verify(writeDao).close();
        verify(writeDao, times(2)).commit();
        verify(writeDao, never()).rollback();
    }

    @Test
    public void deleteAllMessages_skipsTheDeleteForAnUnknownChannelButStillCommitsAndCloses() {
        when(writeDao.getLocalChannelIds()).thenReturn(localIds("other"));

        controller.deleteAllMessages("unknown");

        verify(writeDao, never()).deleteAllMessages("unknown");
        InOrder order = inOrder(writeDao);
        order.verify(writeDao).commit();
        order.verify(writeDao).close();
        verify(writeDao, never()).rollback();
    }

    @Test
    public void deleteAllMessages_deletesThenCommitsForAKnownChannel() {
        when(writeDao.getLocalChannelIds()).thenReturn(localIds("known"));

        controller.deleteAllMessages("known");

        InOrder order = inOrder(writeDao);
        order.verify(writeDao).deleteAllMessages("known");
        order.verify(writeDao).commit();
        order.verify(writeDao).close();
        verify(writeDao, never()).rollback();
    }

    @Test
    public void deleteAllMessages_rollsBackAndClosesWhenTheDeleteFails() {
        when(writeDao.getLocalChannelIds()).thenReturn(localIds("known"));
        RuntimeException failure = new DonkeyDaoException("delete failed");
        doThrow(failure).when(writeDao).deleteAllMessages("known");

        assertSame(failure, assertThrows(DonkeyDaoException.class, () -> controller.deleteAllMessages("known")));

        InOrder order = inOrder(writeDao);
        order.verify(writeDao).rollback();
        order.verify(writeDao).close();
        verify(writeDao, never()).commit();
    }

    @Test
    public void getStatisticsFromStorage_readsFromTheReadOnlyDaoForTheServerAndCloses() {
        Statistics stats = new Statistics(false);
        when(readOnlyDao.getChannelStatistics("server-1")).thenReturn(stats);

        assertSame(stats, controller.getStatisticsFromStorage("server-1"));

        verify(readOnlyDao).close();
        verifyNoInteractions(writeFactory);
    }

    @Test
    public void getTotalStatisticsFromStorage_readsFromTheReadOnlyDaoForTheServerAndCloses() {
        Statistics stats = new Statistics(false);
        when(readOnlyDao.getChannelTotalStatistics("server-1")).thenReturn(stats);

        assertSame(stats, controller.getTotalStatisticsFromStorage("server-1"));

        verify(readOnlyDao).close();
        verifyNoInteractions(writeFactory);
    }

    @Test
    public void getPortsInUse_readsFromTheReadOnlyDaoAndCloses() {
        List<Ports> ports = Collections.singletonList(new Ports());
        when(readOnlyDao.getPortsInUse()).thenReturn(ports);

        assertSame(ports, controller.getPortsInUse());

        verify(readOnlyDao).close();
        verifyNoInteractions(writeFactory);
    }

    @Test
    public void getConnectorMessageCount_forwardsEveryArgumentToTheReadOnlyDaoAndCloses() {
        when(readOnlyDao.getConnectorMessageCount("c1", "server-1", 3, Status.QUEUED)).thenReturn(42);

        assertEquals(42, controller.getConnectorMessageCount("c1", "server-1", 3, Status.QUEUED));

        verify(readOnlyDao).close();
        verifyNoInteractions(writeFactory);
    }

    @Test
    public void loadStatistics_loadsBothStatisticsFromTheWriteDaoForTheServerAndCloses() {
        Statistics current = new Statistics(false);
        Statistics total = new Statistics(false);
        when(writeDao.getChannelStatistics("server-1")).thenReturn(current);
        when(writeDao.getChannelTotalStatistics("server-1")).thenReturn(total);

        controller.loadStatistics("server-1");

        assertSame(current, controller.getStatistics());
        assertSame(total, controller.getTotalStatistics());
        verify(writeDao).close();
        verifyNoInteractions(readOnlyFactory);
    }

    @Test
    public void channelExists_isTrueOnlyForAChannelInTheLocalIdMap() {
        when(writeDao.getLocalChannelIds()).thenReturn(localIds("known"));

        assertTrue(controller.channelExists("known"));
        assertFalse(controller.channelExists("unknown"));

        verify(writeDao, times(2)).close();
        verifyNoInteractions(readOnlyFactory);
    }
}
