// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.server.queue;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.junit.Before;
import org.junit.Test;

import com.mirth.connect.donkey.model.message.ConnectorMessage;
import com.mirth.connect.donkey.model.message.Status;
import com.mirth.connect.donkey.server.data.DonkeyDao;
import com.mirth.connect.donkey.server.data.DonkeyDaoException;
import com.mirth.connect.donkey.server.data.DonkeyDaoFactory;

public class ConnectorMessageQueueDataSourceTest {

    private static final String CHANNEL_ID = "channel";
    private static final String SERVER_ID = "server";
    private static final int META_DATA_ID = 3;
    private static final Status STATUS = Status.PENDING;

    private DonkeyDao dao;
    private DonkeyDaoFactory daoFactory;

    @Before
    public void setUp() {
        dao = mock(DonkeyDao.class);
        daoFactory = mock(DonkeyDaoFactory.class);
        when(daoFactory.getDao()).thenReturn(dao);
    }

    private ConnectorMessageQueueDataSource dataSource(boolean rotate) {
        return new ConnectorMessageQueueDataSource(CHANNEL_ID, SERVER_ID, META_DATA_ID, STATUS, rotate, daoFactory);
    }

    private static ConnectorMessage message(long messageId) {
        ConnectorMessage connectorMessage = new ConnectorMessage();
        connectorMessage.setMessageId(messageId);
        return connectorMessage;
    }

    private void stubPage(Long min, Long max, int offset, int limit, long... messageIds) {
        List<ConnectorMessage> page = new ArrayList<ConnectorMessage>();
        for (long messageId : messageIds) {
            page.add(message(messageId));
        }
        when(dao.getConnectorMessages(CHANNEL_ID, SERVER_ID, META_DATA_ID, STATUS, offset, limit, min, max)).thenReturn(page);
    }

    private void verifyPageRead(int times, int offset, int limit, Long min, Long max) {
        verify(dao, times(times)).getConnectorMessages(CHANNEL_ID, SERVER_ID, META_DATA_ID, STATUS, offset, limit, min, max);
    }

    @Test
    public void getSizeReturnsTheDaoCountForTheConfiguredConnectorAndClosesTheDao() {
        when(dao.getConnectorMessageCount(CHANNEL_ID, SERVER_ID, META_DATA_ID, STATUS)).thenReturn(42);

        assertEquals(42, dataSource(false).getSize());

        verify(dao).close();
    }

    @Test
    public void getSizeClosesTheDaoWhenTheCountFails() {
        when(dao.getConnectorMessageCount(CHANNEL_ID, SERVER_ID, META_DATA_ID, STATUS)).thenThrow(new DonkeyDaoException("count failed"));

        DonkeyDaoException e = assertThrows(DonkeyDaoException.class, () -> dataSource(false).getSize());

        assertEquals("count failed", e.getMessage());
        verify(dao).close();
    }

    @Test
    public void getItemsPassesOffsetAndLimitWithoutAnIdRangeAndKeepsTheDaoOrder() {
        stubPage(null, null, 5, 7, 8, 3, 5);

        Map<Long, ConnectorMessage> items = dataSource(false).getItems(5, 7);

        assertEquals(Arrays.asList(8L, 3L, 5L), new ArrayList<Long>(items.keySet()));
        for (Map.Entry<Long, ConnectorMessage> entry : items.entrySet()) {
            assertEquals(entry.getKey().longValue(), entry.getValue().getMessageId());
        }
        verifyPageRead(1, 5, 7, null, null);
        verify(dao).close();
    }

    @Test
    public void getItemsClosesTheDaoWhenThePageReadFails() {
        when(dao.getConnectorMessages(CHANNEL_ID, SERVER_ID, META_DATA_ID, STATUS, 0, 10, null, null)).thenThrow(new DonkeyDaoException("page failed"));

        DonkeyDaoException e = assertThrows(DonkeyDaoException.class, () -> dataSource(false).getItems(0, 10));

        assertEquals("page failed", e.getMessage());
        verify(dao).close();
    }

    @Test
    public void getItemsReturnsAnEmptyMapWithoutRequeryingWhenRotationIsOff() {
        stubPage(null, null, 0, 10);

        assertTrue(dataSource(false).getItems(0, 10).isEmpty());

        verifyPageRead(1, 0, 10, null, null);
        verify(dao, never()).getConnectorMessages(CHANNEL_ID, SERVER_ID, META_DATA_ID, STATUS, 0, 10, 0L, null);
    }

    @Test
    public void getRotateThreadMapExistsOnlyWhenRotationIsOn() {
        assertNull(dataSource(false).getRotateThreadMap());
        assertTrue(dataSource(true).getRotateThreadMap().isEmpty());
    }

    @Test
    public void rotateQueueRestrictsLaterPagesToTheIdsAfterTheLastItemUpToTheMaxOfTheCycle() {
        when(dao.getConnectorMessageMaxMessageId(CHANNEL_ID, SERVER_ID, META_DATA_ID, STATUS)).thenReturn(20L);
        stubPage(11L, 20L, 0, 10, 12, 14);
        ConnectorMessageQueueDataSource dataSource = dataSource(true);
        dataSource.setLastItem(message(10));

        dataSource.rotateQueue();

        assertEquals(Arrays.asList(12L, 14L), new ArrayList<Long>(dataSource.getItems(0, 10).keySet()));
        verifyPageRead(1, 0, 10, 11L, 20L);
        verify(dao, times(2)).close();
    }

    @Test
    public void rotateQueueReadsTheMaxMessageIdOnlyOncePerCycleButMovesTheMinimum() {
        when(dao.getConnectorMessageMaxMessageId(CHANNEL_ID, SERVER_ID, META_DATA_ID, STATUS)).thenReturn(20L);
        stubPage(16L, 20L, 0, 10, 17);
        ConnectorMessageQueueDataSource dataSource = dataSource(true);
        dataSource.setLastItem(message(10));
        dataSource.rotateQueue();

        dataSource.setLastItem(message(15));

        verify(dao, times(1)).getConnectorMessageMaxMessageId(CHANNEL_ID, SERVER_ID, META_DATA_ID, STATUS);
        assertEquals(Arrays.asList(17L), new ArrayList<Long>(dataSource.getItems(0, 10).keySet()));
        verifyPageRead(1, 0, 10, 16L, 20L);
    }

    @Test
    public void rotateQueueClosesTheDaoWhenReadingTheMaxMessageIdFails() {
        when(dao.getConnectorMessageMaxMessageId(CHANNEL_ID, SERVER_ID, META_DATA_ID, STATUS)).thenThrow(new DonkeyDaoException("max failed"));
        ConnectorMessageQueueDataSource dataSource = dataSource(true);
        dataSource.setLastItem(message(10));

        assertThrows(DonkeyDaoException.class, dataSource::rotateQueue);

        verify(dao).close();
    }

    @Test
    public void setLastItemKeepsTheHighestMessageIdPlusOne() {
        when(dao.getConnectorMessageMaxMessageId(CHANNEL_ID, SERVER_ID, META_DATA_ID, STATUS)).thenReturn(50L);
        stubPage(31L, 50L, 0, 10, 40);
        ConnectorMessageQueueDataSource dataSource = dataSource(true);

        dataSource.setLastItem(message(30));
        dataSource.setLastItem(message(12));
        dataSource.rotateQueue();

        dataSource.getItems(0, 10);
        verifyPageRead(1, 0, 10, 31L, 50L);
    }

    @Test
    public void setLastItemMovesPastAMessageIdEqualToTheCurrentRotationPoint() {
        when(dao.getConnectorMessageMaxMessageId(CHANNEL_ID, SERVER_ID, META_DATA_ID, STATUS)).thenReturn(20L);
        stubPage(12L, 20L, 0, 10, 13);
        ConnectorMessageQueueDataSource dataSource = dataSource(true);

        dataSource.setLastItem(message(10));
        dataSource.setLastItem(message(11));
        dataSource.rotateQueue();

        dataSource.getItems(0, 10);
        verifyPageRead(1, 0, 10, 12L, 20L);
    }

    @Test
    public void isQueueRotatedIsTrueOnlyForARotatingSourceOnceTheQueueWasRotated() {
        when(dao.getConnectorMessageMaxMessageId(CHANNEL_ID, SERVER_ID, META_DATA_ID, STATUS)).thenReturn(20L);
        ConnectorMessageQueueDataSource rotating = dataSource(true);
        ConnectorMessageQueueDataSource notRotating = dataSource(false);

        assertFalse(rotating.isQueueRotated());

        rotating.getSize();
        assertFalse(rotating.isQueueRotated());

        rotating.setLastItem(message(10));
        assertFalse(rotating.isQueueRotated());

        rotating.rotateQueue();
        assertTrue(rotating.isQueueRotated());

        notRotating.setLastItem(message(10));
        notRotating.rotateQueue();
        assertFalse(notRotating.isQueueRotated());
    }

    @Test
    public void getSizeOnARotatingSourceStartsANewWindowFromTheBeginning() {
        when(dao.getConnectorMessageMaxMessageId(CHANNEL_ID, SERVER_ID, META_DATA_ID, STATUS)).thenReturn(20L);
        stubPage(0L, null, 0, 10, 1, 2);
        ConnectorMessageQueueDataSource dataSource = dataSource(true);
        dataSource.setLastItem(message(10));
        dataSource.rotateQueue();

        dataSource.getSize();

        assertFalse(dataSource.isQueueRotated());
        assertEquals(Arrays.asList(1L, 2L), new ArrayList<Long>(dataSource.getItems(0, 10).keySet()));
        verifyPageRead(1, 0, 10, 0L, null);
    }

    @Test
    public void getSizeOnARotatingSourceForgetsTheLastItemAndTheMaxOfTheCycle() {
        when(dao.getConnectorMessageMaxMessageId(CHANNEL_ID, SERVER_ID, META_DATA_ID, STATUS)).thenReturn(20L, 99L);
        stubPage(4L, 99L, 0, 10, 50);
        ConnectorMessageQueueDataSource dataSource = dataSource(true);
        dataSource.setLastItem(message(10));
        dataSource.rotateQueue();

        dataSource.getSize();
        dataSource.setLastItem(message(3));
        dataSource.rotateQueue();

        verify(dao, times(2)).getConnectorMessageMaxMessageId(CHANNEL_ID, SERVER_ID, META_DATA_ID, STATUS);
        assertEquals(Arrays.asList(50L), new ArrayList<Long>(dataSource.getItems(0, 10).keySet()));
        verifyPageRead(1, 0, 10, 4L, 99L);
    }

    @Test
    public void getSizeOnANonRotatingSourceReadsPagesWithoutAnIdRange() {
        stubPage(null, null, 0, 10, 1);
        ConnectorMessageQueueDataSource dataSource = dataSource(false);
        dataSource.setLastItem(message(10));
        dataSource.rotateQueue();

        dataSource.getSize();

        dataSource.getItems(0, 10);
        verifyPageRead(1, 0, 10, null, null);
    }

    @Test
    public void getItemsWithAnExhaustedWindowStartsANewCycleAndFlagsEveryRegisteredThread() {
        when(dao.getConnectorMessageMaxMessageId(CHANNEL_ID, SERVER_ID, META_DATA_ID, STATUS)).thenReturn(20L);
        stubPage(11L, 20L, 0, 10);
        stubPage(0L, null, 0, 10, 1, 2);
        ConnectorMessageQueueDataSource dataSource = dataSource(true);
        dataSource.getRotateThreadMap().put(101L, false);
        dataSource.getRotateThreadMap().put(102L, false);
        dataSource.setLastItem(message(10));
        dataSource.rotateQueue();

        Map<Long, ConnectorMessage> items = dataSource.getItems(0, 10);

        assertEquals(Arrays.asList(1L, 2L), new ArrayList<Long>(items.keySet()));
        assertEquals(Boolean.TRUE, dataSource.getRotateThreadMap().get(101L));
        assertEquals(Boolean.TRUE, dataSource.getRotateThreadMap().get(102L));
        verifyPageRead(1, 0, 10, 11L, 20L);
        verifyPageRead(1, 0, 10, 0L, null);
        verify(dao, times(2)).close();
    }

    @Test
    public void getItemsAfterANewCycleReadsPagesWithoutAnIdRangeUntilTheQueueIsRotatedAgain() {
        when(dao.getConnectorMessageMaxMessageId(CHANNEL_ID, SERVER_ID, META_DATA_ID, STATUS)).thenReturn(20L);
        stubPage(11L, 20L, 0, 10);
        stubPage(0L, null, 0, 10, 1, 2);
        ConnectorMessageQueueDataSource dataSource = dataSource(true);
        dataSource.setLastItem(message(10));
        dataSource.rotateQueue();
        dataSource.getItems(0, 10);

        dataSource.getItems(0, 10);

        verifyPageRead(1, 0, 10, 11L, 20L);
        verifyPageRead(2, 0, 10, 0L, null);
        assertFalse(dataSource.isQueueRotated());
    }

    @Test
    public void getItemsStartingANewCycleForgetsTheLastItem() {
        when(dao.getConnectorMessageMaxMessageId(CHANNEL_ID, SERVER_ID, META_DATA_ID, STATUS)).thenReturn(20L);
        stubPage(11L, 20L, 0, 10);
        stubPage(0L, null, 0, 10, 1, 2);
        stubPage(4L, 20L, 0, 10, 5);
        ConnectorMessageQueueDataSource dataSource = dataSource(true);
        dataSource.setLastItem(message(10));
        dataSource.rotateQueue();
        dataSource.getItems(0, 10);

        dataSource.setLastItem(message(3));
        dataSource.rotateQueue();

        assertEquals(Arrays.asList(5L), new ArrayList<Long>(dataSource.getItems(0, 10).keySet()));
        verifyPageRead(1, 0, 10, 4L, 20L);
    }

    @Test
    public void getItemsWithAnExhaustedWindowAndNothingQueuedLeavesTheThreadFlagsClear() {
        when(dao.getConnectorMessageMaxMessageId(CHANNEL_ID, SERVER_ID, META_DATA_ID, STATUS)).thenReturn(20L);
        stubPage(11L, 20L, 0, 10);
        stubPage(0L, null, 0, 10);
        ConnectorMessageQueueDataSource dataSource = dataSource(true);
        dataSource.getRotateThreadMap().put(101L, false);
        dataSource.setLastItem(message(10));
        dataSource.rotateQueue();

        Map<Long, ConnectorMessage> items = dataSource.getItems(0, 10);

        assertTrue(items.isEmpty());
        assertEquals(Boolean.FALSE, dataSource.getRotateThreadMap().get(101L));
        verifyPageRead(1, 0, 10, 0L, null);
    }

    @Test
    public void getItemsWithAFirstPageThatHasMessagesDoesNotRequeryOrFlagThreads() {
        stubPage(0L, null, 0, 10, 1);
        ConnectorMessageQueueDataSource dataSource = dataSource(true);
        dataSource.getRotateThreadMap().put(101L, false);
        dataSource.getSize();

        Map<Long, ConnectorMessage> items = dataSource.getItems(0, 10);

        assertEquals(Collections.singletonList(1L), new ArrayList<Long>(items.keySet()));
        assertEquals(Boolean.FALSE, dataSource.getRotateThreadMap().get(101L));
        verify(dao, times(1)).getConnectorMessages(CHANNEL_ID, SERVER_ID, META_DATA_ID, STATUS, 0, 10, 0L, null);
    }

    @Test
    public void getItemsClosesTheDaoWhenTheRequeryFails() {
        when(dao.getConnectorMessageMaxMessageId(CHANNEL_ID, SERVER_ID, META_DATA_ID, STATUS)).thenReturn(20L);
        stubPage(11L, 20L, 0, 10);
        when(dao.getConnectorMessages(CHANNEL_ID, SERVER_ID, META_DATA_ID, STATUS, 0, 10, 0L, null)).thenThrow(new DonkeyDaoException("requery failed"));
        ConnectorMessageQueueDataSource dataSource = dataSource(true);
        dataSource.setLastItem(message(10));
        dataSource.rotateQueue();

        assertThrows(DonkeyDaoException.class, () -> dataSource.getItems(0, 10));

        verify(dao, times(2)).close();
    }
}
