// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.Arrays;
import java.util.Calendar;
import java.util.List;
import java.util.Properties;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;

import com.mirth.connect.donkey.model.DatabaseConstants;
import com.mirth.connect.donkey.server.channel.Channel;
import com.mirth.connect.donkey.server.controllers.ChannelController;
import com.mirth.connect.donkey.server.data.DonkeyStatisticsUpdater;
import com.mirth.connect.donkey.server.data.jdbc.ConnectionPool;
import com.mirth.connect.donkey.server.data.jdbc.JdbcDao;
import com.mirth.connect.donkey.server.data.jdbc.JdbcDaoFactory;
import com.mirth.connect.donkey.server.data.jdbc.XmlQuerySource;
import com.mirth.connect.donkey.server.data.jdbc.XmlQuerySource.XmlQuerySourceException;
import com.mirth.connect.donkey.server.event.EventDispatcher;
import com.mirth.connect.donkey.testing.StaticOverride;
import com.mirth.connect.donkey.util.Serializer;
import com.mirth.connect.donkey.util.SerializerProvider;

/**
 * Tests Donkey's engine start and stop and the order of its deployed channels, with the database
 * layer mocked because the query XML files live in donkey/donkeydbconf, not on the test classpath.
 */
public class DonkeyTest {
    private static final String SERVER_ID = "server-1";

    private final Donkey donkey = new Donkey();
    private final Properties properties = new Properties();
    private final JdbcDaoFactory writeFactory = mock(JdbcDaoFactory.class);
    private final JdbcDaoFactory readFactory = mock(JdbcDaoFactory.class);
    private final ConnectionPool writePool = mock(ConnectionPool.class);
    private final ConnectionPool readPool = mock(ConnectionPool.class);
    private final JdbcDao dao = mock(JdbcDao.class);
    private final JdbcDao readDao = mock(JdbcDao.class);
    private final ChannelController channelController = mock(ChannelController.class);
    private final Encryptor encryptor = mock(Encryptor.class);
    private final EventDispatcher eventDispatcher = mock(EventDispatcher.class);
    private final DonkeyConfiguration configuration = new DonkeyConfiguration("appdata", properties, encryptor, eventDispatcher, SERVER_ID);

    private boolean queryLoadFails;
    private List<?> updaterArguments;
    private MockedConstruction<XmlQuerySource> querySources;
    private MockedConstruction<DonkeyStatisticsUpdater> updaters;
    private MockedStatic<JdbcDaoFactory> jdbcDaoFactories;
    private StaticOverride connectionPoolsOverride;
    private StaticOverride channelControllerOverride;

    @Before
    public void setUp() throws Exception {
        properties.setProperty(DatabaseConstants.DATABASE, "main");
        properties.setProperty(DatabaseConstants.DATABASE_ENABLE_READ_WRITE_SPLIT, "true");

        querySources = mockConstruction(XmlQuerySource.class, (querySource, context) -> {
            if (queryLoadFails) {
                doThrow(querySource.new XmlQuerySourceException("bad query file", null)).when(querySource).load(any());
            }
        });
        updaters = mockConstruction(DonkeyStatisticsUpdater.class, (updater, context) -> updaterArguments = context.arguments());
        jdbcDaoFactories = mockStatic(JdbcDaoFactory.class);
        jdbcDaoFactories.when(() -> JdbcDaoFactory.getInstance(any(String.class))).thenReturn(writeFactory, readFactory);

        DonkeyConnectionPools connectionPools = mock(DonkeyConnectionPools.class);
        when(connectionPools.getConnectionPool()).thenReturn(writePool);
        when(connectionPools.getReadOnlyConnectionPool()).thenReturn(readPool);
        connectionPoolsOverride = StaticOverride.install(DonkeyConnectionPools.class, "instance", connectionPools);
        channelControllerOverride = StaticOverride.install(ChannelController.class, "instance", channelController);

        when(writeFactory.getDao()).thenReturn(dao);
        when(readFactory.getDao()).thenReturn(readDao);
    }

    @After
    public void tearDown() {
        try {
            if (channelControllerOverride != null) {
                channelControllerOverride.close();
            }
        } finally {
            try {
                if (connectionPoolsOverride != null) {
                    connectionPoolsOverride.close();
                }
            } finally {
                try {
                    if (jdbcDaoFactories != null) {
                        jdbcDaoFactories.close();
                    }
                } finally {
                    try {
                        if (updaters != null) {
                            updaters.close();
                        }
                    } finally {
                        if (querySources != null) {
                            querySources.close();
                        }
                    }
                }
            }
        }
    }

    @Test
    public void startEngine_throwsStartExceptionAndCreatesNoDaoFactoryWhenTheQueriesFailToLoad() {
        queryLoadFails = true;

        assertThrows(StartException.class, () -> donkey.startEngine(configuration));

        assertFalse(donkey.isRunning());
        jdbcDaoFactories.verify(() -> JdbcDaoFactory.getInstance(any()), never());
    }

    @Test
    public void startEngine_loadsTheDefaultQueriesThenTheDatabaseSpecificQueries() throws Exception {
        donkey.startEngine(configuration);

        XmlQuerySource querySource = querySources.constructed().get(0);
        InOrder order = inOrder(querySource);
        order.verify(querySource).load("default.xml");
        order.verify(querySource).load("main.xml");
        order.verifyNoMoreInteractions();
    }

    @Test
    public void startEngine_usesOneDaoFactoryForReadsAndWritesWhenTheSplitIsOff() throws Exception {
        properties.remove(DatabaseConstants.DATABASE_ENABLE_READ_WRITE_SPLIT);

        donkey.startEngine(configuration);

        assertSame(writeFactory, donkey.getDaoFactory());
        assertSame(donkey.getDaoFactory(), donkey.getReadOnlyDaoFactory());
        jdbcDaoFactories.verify(() -> JdbcDaoFactory.getInstance(any(String.class)), times(1));
    }

    @Test
    public void startEngine_buildsTheReadOnlyFactoryForTheWriteDatabaseWhenNoReadOnlyDatabaseIsSet() throws Exception {
        donkey.startEngine(configuration);

        jdbcDaoFactories.verify(() -> JdbcDaoFactory.getInstance("main"), times(2));
        assertSame(writeFactory, donkey.getDaoFactory());
        assertSame(readFactory, donkey.getReadOnlyDaoFactory());
        verify(writeFactory).setConnectionPool(writePool);
        verify(readFactory).setConnectionPool(readPool);
    }

    @Test
    public void startEngine_buildsTheReadOnlyFactoryForTheConfiguredReadOnlyDatabase() throws Exception {
        properties.setProperty(DatabaseConstants.DATABASE_READONLY, "replica");

        donkey.startEngine(configuration);

        jdbcDaoFactories.verify(() -> JdbcDaoFactory.getInstance("main"), times(1));
        jdbcDaoFactories.verify(() -> JdbcDaoFactory.getInstance("replica"), times(1));
        assertSame(readFactory, donkey.getReadOnlyDaoFactory());
    }

    @Test
    public void startEngine_configuresEachFactoryWithTheServerIdAndTheSharedQuerySource() throws Exception {
        donkey.startEngine(configuration);

        XmlQuerySource querySource = querySources.constructed().get(0);
        for (JdbcDaoFactory factory : Arrays.asList(writeFactory, readFactory)) {
            verify(factory).setStatsServerId(SERVER_ID);
            verify(factory).setQuerySource(querySource);
        }
    }

    @Test
    public void startEngine_givesBothFactoriesOneSerializerProviderThatFollowsTheDonkeySerializer() throws Exception {
        donkey.startEngine(configuration);

        ArgumentCaptor<SerializerProvider> writeProvider = ArgumentCaptor.forClass(SerializerProvider.class);
        ArgumentCaptor<SerializerProvider> readProvider = ArgumentCaptor.forClass(SerializerProvider.class);
        verify(writeFactory).setSerializerProvider(writeProvider.capture());
        verify(readFactory).setSerializerProvider(readProvider.capture());
        assertSame(writeProvider.getValue(), readProvider.getValue());

        Serializer original = donkey.getSerializer();
        assertSame(original, writeProvider.getValue().getSerializer(0));

        Serializer replacement = mock(Serializer.class);
        donkey.setSerializer(replacement);
        assertSame(replacement, writeProvider.getValue().getSerializer(0));
    }

    @Test
    public void startEngine_commitsTwiceWhenTheTableStructureWasInitialized() throws Exception {
        when(dao.initTableStructure()).thenReturn(true);

        donkey.startEngine(configuration);

        InOrder order = inOrder(dao);
        order.verify(dao).initTableStructure();
        order.verify(dao).commit();
        order.verify(dao).checkAndCreateChannelTables();
        order.verify(dao).commit();
        order.verify(dao).close();
        verify(dao, times(2)).commit();
        verify(dao, never()).rollback();
        verifyNoInteractions(readDao);
    }

    @Test
    public void startEngine_commitsOnceWhenTheTableStructureAlreadyExisted() throws Exception {
        when(dao.initTableStructure()).thenReturn(false);

        donkey.startEngine(configuration);

        InOrder order = inOrder(dao);
        order.verify(dao).checkAndCreateChannelTables();
        order.verify(dao).commit();
        order.verify(dao).close();
        verify(dao, times(1)).commit();
        verify(dao, never()).rollback();
        verifyNoInteractions(readDao);
    }

    @Test
    public void startEngine_rollsBackAndClosesTheDaoWhenCreatingChannelTablesFails() throws Exception {
        doThrow(new RuntimeException("no tables")).when(dao).checkAndCreateChannelTables();

        donkey.startEngine(configuration);

        InOrder order = inOrder(dao);
        order.verify(dao).rollback();
        order.verify(dao).close();
        verify(dao, never()).commit();
        verifyNoInteractions(readDao);
    }

    @Test
    public void startEngine_loadsStatisticsAndExposesTheConfiguredCollaborators() throws Exception {
        donkey.startEngine(configuration);

        verify(channelController).loadStatistics(SERVER_ID);
        assertSame(configuration, donkey.getConfiguration());
        assertSame(encryptor, donkey.getEncryptor());
        assertSame(eventDispatcher, donkey.getEventDispatcher());
    }

    @Test
    public void startEngine_startsTheStatisticsUpdaterWithTheConfiguredInterval() throws Exception {
        properties.setProperty("donkey.statsupdateinterval", "250");

        donkey.startEngine(configuration);

        DonkeyStatisticsUpdater updater = updaters.constructed().get(0);
        assertEquals(Arrays.asList(writeFactory, 250), updaterArguments);
        verify(updater).start();
        assertSame(updater, donkey.getStatisticsUpdater());
        assertTrue(donkey.isRunning());
    }

    @Test
    public void startEngine_usesTheDefaultUpdateIntervalWhenTheSettingIsMissing() throws Exception {
        donkey.startEngine(configuration);

        assertEquals(Arrays.asList(writeFactory, DonkeyStatisticsUpdater.DEFAULT_UPDATE_INTERVAL), updaterArguments);
    }

    @Test
    public void startEngine_usesTheDefaultUpdateIntervalWhenTheSettingIsNotANumber() throws Exception {
        properties.setProperty("donkey.statsupdateinterval", "x");

        donkey.startEngine(configuration);

        assertEquals(Arrays.asList(writeFactory, DonkeyStatisticsUpdater.DEFAULT_UPDATE_INTERVAL), updaterArguments);
    }

    @Test
    public void stopEngine_shutsDownTheStatisticsUpdaterAndStopsRunning() throws Exception {
        donkey.startEngine(configuration);

        donkey.stopEngine();

        verify(updaters.constructed().get(0)).shutdown();
        assertFalse(donkey.isRunning());
    }

    @Test
    public void stopEngine_doesNothingOnAnEngineThatNeverStarted() {
        donkey.stopEngine();

        assertFalse(donkey.isRunning());
    }

    @Test
    public void getDeployedChannelIds_ordersChannelsByAscendingDeployDate() {
        addChannel("b", 4000);
        addChannel("d", 3000);
        addChannel("a", 2000);
        addChannel("c", 1000);

        assertEquals(Arrays.asList("c", "a", "d", "b"), Arrays.asList(donkey.getDeployedChannelIds().toArray()));
    }

    private void addChannel(String channelId, long deployTimeMillis) {
        Calendar deployDate = Calendar.getInstance();
        deployDate.setTimeInMillis(deployTimeMillis);

        Channel channel = mock(Channel.class);
        when(channel.getChannelId()).thenReturn(channelId);
        when(channel.getDeployDate()).thenReturn(deployDate);
        donkey.getDeployedChannels().put(channelId, channel);
    }
}
