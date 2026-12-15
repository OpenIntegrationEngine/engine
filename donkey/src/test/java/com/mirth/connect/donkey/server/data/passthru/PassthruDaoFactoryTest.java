// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.server.data.passthru;

import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import com.mirth.connect.donkey.server.controllers.ChannelController;
import com.mirth.connect.donkey.server.data.DonkeyDao;
import com.mirth.connect.donkey.server.data.StatisticsUpdater;
import com.mirth.connect.donkey.util.SerializerProvider;

/**
 * A PassthruDaoFactory creates a new PassthruDao on every call, carrying the factory's current
 * StatisticsUpdater, and has no connection pool.
 */
public class PassthruDaoFactoryTest {

    private MockedStatic<ChannelController> channelControllerStatic;

    @Before
    public void setUp() {
        channelControllerStatic = Mockito.mockStatic(ChannelController.class);
        channelControllerStatic.when(ChannelController::getInstance).thenReturn(mock(ChannelController.class));
    }

    @After
    public void tearDown() {
        channelControllerStatic.close();
    }

    @Test
    public void getDao_returnsANewDaoCarryingTheConstructorUpdater() {
        StatisticsUpdater updater = mock(StatisticsUpdater.class);
        PassthruDaoFactory factory = new PassthruDaoFactory(updater);

        PassthruDao first = factory.getDao();
        PassthruDao second = factory.getDao();

        assertNotSame(first, second);
        assertSame(updater, first.getStatisticsUpdater());
        assertSame(updater, second.getStatisticsUpdater());
    }

    @Test
    public void getDao_usesTheLatestUpdaterSet() {
        StatisticsUpdater constructorUpdater = mock(StatisticsUpdater.class);
        StatisticsUpdater laterUpdater = mock(StatisticsUpdater.class);
        PassthruDaoFactory factory = new PassthruDaoFactory(constructorUpdater);

        factory.setStatisticsUpdater(laterUpdater);

        assertSame(laterUpdater, factory.getDao().getStatisticsUpdater());
    }

    @Test
    public void getDao_withTheNoArgConstructorHasNoUpdater() {
        assertNull(new PassthruDaoFactory().getDao().getStatisticsUpdater());
    }

    @Test
    public void getDaoWithSerializerProvider_returnsANewPassthruDaoCarryingTheUpdater() {
        StatisticsUpdater updater = mock(StatisticsUpdater.class);
        PassthruDaoFactory factory = new PassthruDaoFactory(updater);
        SerializerProvider serializerProvider = mock(SerializerProvider.class);

        DonkeyDao first = factory.getDao(serializerProvider);
        DonkeyDao second = factory.getDao(serializerProvider);

        assertTrue(first instanceof PassthruDao);
        assertNotSame(first, second);
        assertSame(updater, ((PassthruDao) first).getStatisticsUpdater());
    }

    @Test
    public void getConnectionPool_isNull() {
        assertNull(new PassthruDaoFactory().getConnectionPool());
    }
}
