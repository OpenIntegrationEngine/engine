// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.server.controllers;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.sql.SQLException;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.InOrder;

import com.mirth.connect.donkey.server.Donkey;
import com.mirth.connect.donkey.server.data.DonkeyDao;
import com.mirth.connect.donkey.server.data.DonkeyDaoException;
import com.mirth.connect.donkey.server.data.DonkeyDaoFactory;
import com.mirth.connect.donkey.testing.StaticOverride;

/** Resolves a channel's local ID, creating the channel storage on first use and retrying duplicate-key races. */
public class ChannelControllerLocalChannelIdTest {
    private static final String CHANNEL_ID = "channel-1";

    private final DonkeyDaoFactory writeFactory = mock(DonkeyDaoFactory.class);
    private final DonkeyDaoFactory readFactory = mock(DonkeyDaoFactory.class);
    private final DonkeyDao writeDao = mock(DonkeyDao.class);
    private final DonkeyDao readDao = mock(DonkeyDao.class);

    private StaticOverride donkeyOverride;
    private ChannelController controller;

    @Before
    public void setUp() {
        Donkey donkey = mock(Donkey.class);
        when(donkey.getDaoFactory()).thenReturn(writeFactory);
        when(donkey.getReadOnlyDaoFactory()).thenReturn(readFactory);
        when(writeFactory.getDao()).thenReturn(writeDao);
        when(readFactory.getDao()).thenReturn(readDao);
        when(writeDao.getLocalChannelIds()).thenReturn(Collections.emptyMap());
        when(readDao.getLocalChannelIds()).thenReturn(Collections.emptyMap());

        donkeyOverride = StaticOverride.install(Donkey.class, "instance", donkey);
        controller = new ChannelController();
    }

    @After
    public void tearDown() {
        donkeyOverride.close();
    }

    private static Map<String, Long> idsWith(String channelId, long localId) {
        Map<String, Long> ids = new HashMap<>();
        ids.put(channelId, localId);
        return ids;
    }

    @Test
    public void getLocalChannelId_looksUpAnExistingIdOnTheWriteFactoryWithoutCreatingAChannel() {
        when(writeDao.getLocalChannelIds()).thenReturn(idsWith(CHANNEL_ID, 42L));

        assertEquals(Long.valueOf(42L), controller.getLocalChannelId(CHANNEL_ID));

        verify(writeDao).close();
        verify(writeDao, never()).selectMaxLocalChannelId();
        verify(writeDao, never()).createChannel(any(), anyLong());
        verify(writeFactory, times(1)).getDao();
        verifyNoInteractions(readFactory, readDao);
    }

    @Test
    public void getLocalChannelId_readOnlyLooksUpOnTheReadOnlyFactoryAndNeverTouchesTheWriteFactory() {
        when(readDao.getLocalChannelIds()).thenReturn(idsWith(CHANNEL_ID, 42L));

        assertEquals(Long.valueOf(42L), controller.getLocalChannelId(CHANNEL_ID, true));

        verify(readDao).close();
        verifyNoInteractions(writeFactory, writeDao);
    }

    @Test
    public void getLocalChannelId_readOnlyStillCreatesTheChannelOnTheWriteFactory() {
        when(writeDao.selectMaxLocalChannelId()).thenReturn(7L);

        assertEquals(Long.valueOf(8L), controller.getLocalChannelId(CHANNEL_ID, true));

        verify(readDao).getLocalChannelIds();
        verify(readDao).close();
        verify(readDao, never()).createChannel(any(), anyLong());
        verify(writeDao).createChannel(CHANNEL_ID, 8L);
        verify(writeDao, never()).getLocalChannelIds();
    }

    @Test
    public void initChannelStorage_createsAMissingChannelOnTheWriteFactory() {
        when(writeDao.selectMaxLocalChannelId()).thenReturn(7L);

        controller.initChannelStorage(CHANNEL_ID);

        verify(writeDao).createChannel(CHANNEL_ID, 8L);
        verifyNoInteractions(readFactory, readDao);
    }

    @Test
    public void getLocalChannelId_startsAtOneWhenNoChannelExists() {
        when(writeDao.selectMaxLocalChannelId()).thenReturn(null);

        assertEquals(Long.valueOf(1L), controller.getLocalChannelId(CHANNEL_ID));

        InOrder order = inOrder(writeDao);
        order.verify(writeDao).createChannel(CHANNEL_ID, 1L);
        order.verify(writeDao).commit();
        order.verify(writeDao).close();
        verify(writeDao, never()).rollback();
    }

    @Test
    public void getLocalChannelId_usesTheMaxLocalIdPlusOne() {
        when(writeDao.selectMaxLocalChannelId()).thenReturn(7L);

        assertEquals(Long.valueOf(8L), controller.getLocalChannelId(CHANNEL_ID));

        verify(writeDao).createChannel(CHANNEL_ID, 8L);
        verify(writeDao).commit();
        verify(writeDao, never()).rollback();
    }

    @Test
    public void getLocalChannelId_rollsBackClosesAndPropagatesWhenCreateFailsWithANonSqlCause() {
        DonkeyDaoException failure = new DonkeyDaoException(new RuntimeException("boom"));
        when(writeDao.selectMaxLocalChannelId()).thenReturn(7L);
        doThrow(failure).when(writeDao).createChannel(CHANNEL_ID, 8L);

        assertSame(failure, assertThrows(DonkeyDaoException.class, () -> controller.getLocalChannelId(CHANNEL_ID, true)));

        InOrder order = inOrder(writeDao);
        order.verify(writeDao).rollback();
        order.verify(writeDao).close();
        verify(writeDao, never()).commit();
        verify(writeDao, times(1)).createChannel(any(), anyLong());
    }

    @Test(timeout = 5000)
    public void getLocalChannelId_retriesAfterADuplicateKeySqlState23000() {
        assertRetriesAfterDuplicateKey(new SQLException("failed", "23000"));
    }

    @Test(timeout = 5000)
    public void getLocalChannelId_retriesAfterADuplicateKeySqlState23505() {
        assertRetriesAfterDuplicateKey(new SQLException("failed", "23505"));
    }

    @Test(timeout = 5000)
    public void getLocalChannelId_retriesAfterADuplicateMessageInAnyCase() {
        assertRetriesAfterDuplicateKey(new SQLException("Violation: DuPLiCate entry for key", "42000"));
    }

    @Test(timeout = 5000)
    public void getLocalChannelId_retriesAfterAUniqueConstraintMessageInAnyCase() {
        assertRetriesAfterDuplicateKey(new SQLException("Violated UNIQUE Constraint SYS_C001", "42000"));
    }

    private void assertRetriesAfterDuplicateKey(SQLException duplicateKey) {
        when(writeDao.selectMaxLocalChannelId()).thenReturn(4L, 5L);
        doThrow(new DonkeyDaoException(duplicateKey)).doNothing().when(writeDao).createChannel(any(), anyLong());

        assertEquals("ID from the second attempt for " + duplicateKey, Long.valueOf(6L), controller.getLocalChannelId(CHANNEL_ID));

        verify(writeDao).createChannel(CHANNEL_ID, 5L);
        verify(writeDao).createChannel(CHANNEL_ID, 6L);
        verify(writeDao, times(1)).commit();
        verify(writeDao, times(1)).rollback();
    }

    @Test(timeout = 5000)
    public void getLocalChannelId_givesUpAfterThreeDuplicateKeyAttemptsAndRethrowsTheLastException() {
        DonkeyDaoException failure = new DonkeyDaoException(new SQLException("failed", "23505"));
        doThrow(failure).when(writeDao).createChannel(any(), anyLong());

        assertSame(failure, assertThrows(DonkeyDaoException.class, () -> controller.getLocalChannelId(CHANNEL_ID)));

        verify(writeDao, times(3)).createChannel(any(), anyLong());
        verify(writeDao, never()).commit();
    }

    @Test(timeout = 5000)
    public void getLocalChannelId_rethrowsANonDuplicateSqlExceptionAfterOneAttempt() {
        DonkeyDaoException failure = new DonkeyDaoException(new SQLException("syntax error", "42000"));
        doThrow(failure).when(writeDao).createChannel(any(), anyLong());

        assertSame(failure, assertThrows(DonkeyDaoException.class, () -> controller.getLocalChannelId(CHANNEL_ID)));

        verify(writeDao, times(1)).createChannel(any(), anyLong());
    }

    @Test(timeout = 5000)
    public void getLocalChannelId_rethrowsASqlExceptionWithNoStateAndNoMessageAfterOneAttempt() {
        DonkeyDaoException failure = new DonkeyDaoException(new SQLException());
        doThrow(failure).when(writeDao).createChannel(any(), anyLong());

        assertSame(failure, assertThrows(DonkeyDaoException.class, () -> controller.getLocalChannelId(CHANNEL_ID)));

        verify(writeDao, times(1)).createChannel(any(), anyLong());
    }

    @Test(timeout = 5000)
    public void getLocalChannelId_rethrowsWhenTheCauseIsNotAnSqlExceptionAfterOneAttempt() {
        DonkeyDaoException failure = new DonkeyDaoException("Duplicate entry", new IllegalStateException("Duplicate entry"));
        doThrow(failure).when(writeDao).createChannel(any(), anyLong());

        assertSame(failure, assertThrows(DonkeyDaoException.class, () -> controller.getLocalChannelId(CHANNEL_ID)));

        verify(writeDao, times(1)).createChannel(any(), anyLong());
    }

    @Test(timeout = 5000)
    public void getLocalChannelId_rethrowsWhenTheExceptionHasNoCauseAfterOneAttempt() {
        DonkeyDaoException failure = new DonkeyDaoException("Duplicate entry");
        doThrow(failure).when(writeDao).createChannel(any(), anyLong());

        assertSame(failure, assertThrows(DonkeyDaoException.class, () -> controller.getLocalChannelId(CHANNEL_ID)));

        verify(writeDao, times(1)).createChannel(any(), anyLong());
    }
}
