// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.server;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.instanceOf;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.Properties;
import java.util.logging.Logger;

import org.junit.Before;
import org.junit.Test;

import com.mirth.connect.donkey.model.DatabaseConstants;
import com.mirth.connect.donkey.server.data.jdbc.ConnectionPool;
import com.mirth.connect.donkey.server.data.jdbc.HikariConnectionPool;
import com.zaxxer.hikari.HikariDataSource;

/**
 * Builds the write and read-only JDBC connection pools from the database properties, falling back
 * to the write settings for any read-only setting that is not configured.
 */
public class DonkeyConnectionPoolsTest {

    public static class TestDriver implements Driver {
        @Override
        public Connection connect(String url, Properties info) throws SQLException {
            throw new SQLException("not connectable");
        }

        @Override
        public boolean acceptsURL(String url) {
            return false;
        }

        @Override
        public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) {
            return new DriverPropertyInfo[0];
        }

        @Override
        public int getMajorVersion() {
            return 1;
        }

        @Override
        public int getMinorVersion() {
            return 0;
        }

        @Override
        public boolean jdbcCompliant() {
            return false;
        }

        @Override
        public Logger getParentLogger() throws SQLFeatureNotSupportedException {
            throw new SQLFeatureNotSupportedException();
        }
    }

    private static final String TEST_DRIVER = TestDriver.class.getName();

    private ConnectionPool writePool;
    private ConnectionPool readPool;
    private DonkeyConnectionPools pools;

    @Before
    public void setUp() throws Exception {
        writePool = mock(ConnectionPool.class);
        readPool = mock(ConnectionPool.class);
        pools = spy(new DonkeyConnectionPools());
        doReturn(writePool).when(pools).createConnectionPool(any(), any(), any(), any(), any(), anyBoolean(), any(), anyInt(), eq(false));
        doReturn(readPool).when(pools).createConnectionPool(any(), any(), any(), any(), any(), anyBoolean(), any(), anyInt(), eq(true));
    }

    private static Properties writeProperties() {
        Properties properties = new Properties();
        properties.setProperty(DatabaseConstants.DATABASE, "writedb");
        properties.setProperty(DatabaseConstants.DATABASE_DRIVER, "write.Driver");
        properties.setProperty(DatabaseConstants.DATABASE_URL, "jdbc:write://host/db");
        properties.setProperty(DatabaseConstants.DATABASE_USERNAME, "writeuser");
        properties.setProperty(DatabaseConstants.DATABASE_PASSWORD, "writepass");
        properties.setProperty(DatabaseConstants.DATABASE_JDBC4, "true");
        properties.setProperty(DatabaseConstants.DATABASE_TEST_QUERY, "select write");
        properties.setProperty(DatabaseConstants.DATABASE_MAX_CONNECTIONS, "5");
        return properties;
    }

    private static Properties allReadOnlyProperties() {
        Properties properties = writeProperties();
        properties.setProperty(DatabaseConstants.DATABASE_ENABLE_READ_WRITE_SPLIT, "true");
        properties.setProperty(DatabaseConstants.DATABASE_READONLY, "readdb");
        properties.setProperty(DatabaseConstants.DATABASE_READONLY_DRIVER, "read.Driver");
        properties.setProperty(DatabaseConstants.DATABASE_READONLY_URL, "jdbc:read://host/db");
        properties.setProperty(DatabaseConstants.DATABASE_READONLY_USERNAME, "readuser");
        properties.setProperty(DatabaseConstants.DATABASE_READONLY_PASSWORD, "readpass");
        properties.setProperty(DatabaseConstants.DATABASE_READONLY_JDBC4, "false");
        properties.setProperty(DatabaseConstants.DATABASE_READONLY_TEST_QUERY, "select read");
        properties.setProperty(DatabaseConstants.DATABASE_READONLY_MAX_CONNECTIONS, "7");
        return properties;
    }

    private void verifyWritePoolCreatedOnce() throws Exception {
        verify(pools, times(1)).createConnectionPool(eq("writedb"), eq("write.Driver"), eq("jdbc:write://host/db"), eq("writeuser"), eq("writepass"), eq(true), eq("select write"), eq(5), eq(false));
    }

    private void verifyNoPoolCreated() throws Exception {
        verify(pools, never()).createConnectionPool(any(), any(), any(), any(), any(), anyBoolean(), any(), anyInt(), anyBoolean());
    }

    @Test
    public void init_usesOnlyTheWritePoolWhenTheSplitPropertyIsAbsent() throws Exception {
        Properties properties = writeProperties();
        properties.setProperty(DatabaseConstants.DATABASE_READONLY_URL, "jdbc:read://host/db");

        pools.init(properties);

        verifyWritePoolCreatedOnce();
        verify(pools, times(1)).createConnectionPool(any(), any(), any(), any(), any(), anyBoolean(), any(), anyInt(), anyBoolean());
        assertSame(writePool, pools.getConnectionPool());
        assertSame(writePool, pools.getReadOnlyConnectionPool());
    }

    @Test
    public void init_usesOnlyTheWritePoolWhenTheSplitPropertyIsFalse() throws Exception {
        Properties properties = allReadOnlyProperties();
        properties.setProperty(DatabaseConstants.DATABASE_ENABLE_READ_WRITE_SPLIT, "false");

        pools.init(properties);

        verifyWritePoolCreatedOnce();
        verify(pools, times(1)).createConnectionPool(any(), any(), any(), any(), any(), anyBoolean(), any(), anyInt(), anyBoolean());
        assertSame(writePool, pools.getConnectionPool());
        assertSame(writePool, pools.getReadOnlyConnectionPool());
    }

    @Test
    public void init_readOnlyPoolFallsBackToEveryWriteValueWhenNoReadOnlyKeysAreSet() throws Exception {
        Properties properties = writeProperties();
        properties.setProperty(DatabaseConstants.DATABASE_ENABLE_READ_WRITE_SPLIT, "true");

        pools.init(properties);

        verifyWritePoolCreatedOnce();
        verify(pools, times(1)).createConnectionPool(eq("writedb"), eq("write.Driver"), eq("jdbc:write://host/db"), eq("writeuser"), eq("writepass"), eq(true), eq("select write"), eq(5), eq(true));
        verify(pools, times(2)).createConnectionPool(any(), any(), any(), any(), any(), anyBoolean(), any(), anyInt(), anyBoolean());
        assertSame(writePool, pools.getConnectionPool());
        assertSame(readPool, pools.getReadOnlyConnectionPool());
    }

    @Test
    public void init_readOnlyPoolUsesEveryConfiguredReadOnlyValue() throws Exception {
        pools.init(allReadOnlyProperties());

        verifyWritePoolCreatedOnce();
        verify(pools, times(1)).createConnectionPool(eq("readdb"), eq("read.Driver"), eq("jdbc:read://host/db"), eq("readuser"), eq("readpass"), eq(false), eq("select read"), eq(7), eq(true));
        verify(pools, times(2)).createConnectionPool(any(), any(), any(), any(), any(), anyBoolean(), any(), anyInt(), anyBoolean());
        assertSame(writePool, pools.getConnectionPool());
        assertSame(readPool, pools.getReadOnlyConnectionPool());
    }

    @Test
    public void init_failsNamingMaxConnectionsWhenItIsMissing() throws Exception {
        Properties properties = writeProperties();
        properties.remove(DatabaseConstants.DATABASE_MAX_CONNECTIONS);

        RuntimeException e = assertThrows(RuntimeException.class, () -> pools.init(properties));

        assertTrue(e.getCause().getMessage().contains(DatabaseConstants.DATABASE_MAX_CONNECTIONS));
        verifyNoPoolCreated();
    }

    @Test
    public void init_failsNamingMaxConnectionsWhenItIsNotANumber() throws Exception {
        Properties properties = writeProperties();
        properties.setProperty(DatabaseConstants.DATABASE_MAX_CONNECTIONS, "abc");

        RuntimeException e = assertThrows(RuntimeException.class, () -> pools.init(properties));

        assertTrue(e.getCause().getMessage().contains(DatabaseConstants.DATABASE_MAX_CONNECTIONS));
        verifyNoPoolCreated();
    }

    @Test
    public void init_failsNamingTheReadOnlyMaxConnectionsWhenItIsNotANumber() throws Exception {
        Properties properties = allReadOnlyProperties();
        properties.setProperty(DatabaseConstants.DATABASE_READONLY_MAX_CONNECTIONS, "abc");

        RuntimeException e = assertThrows(RuntimeException.class, () -> pools.init(properties));

        assertTrue(e.getCause().getMessage().contains(DatabaseConstants.DATABASE_READONLY_MAX_CONNECTIONS));
        verify(pools, never()).createConnectionPool(any(), any(), any(), any(), any(), anyBoolean(), any(), anyInt(), eq(true));
    }

    @Test
    public void createConnectionPool_failsWithClassNotFoundWhenTheDriverClassIsMissing() {
        ClassNotFoundException e = assertThrows(ClassNotFoundException.class, () -> new DonkeyConnectionPools().createConnectionPool("db", "no.such.Driver", "jdbc:x", "u", "p", true, null, 1, false));

        assertTrue(e.getMessage().contains("no.such.Driver"));
    }

    @Test
    public void init_wrapsAMissingDriverClassInARuntimeException() {
        Properties properties = writeProperties();
        properties.setProperty(DatabaseConstants.DATABASE_DRIVER, "no.such.Driver");

        RuntimeException e = assertThrows(RuntimeException.class, () -> new DonkeyConnectionPools().init(properties));

        assertThat(e.getCause(), instanceOf(ClassNotFoundException.class));
    }

    @Test
    public void createConnectionPool_configuresTheHikariDataSourceAndSetsTheTestQueryWhenNotJdbc4() throws Exception {
        ConnectionPool pool = new DonkeyConnectionPools().createConnectionPool("db", TEST_DRIVER, "jdbc:test://host/db", "someuser", "somepass", false, "select 1", 9, true);

        assertThat(pool, instanceOf(HikariConnectionPool.class));
        assertThat(pool.getDataSource(), instanceOf(HikariDataSource.class));
        try (HikariDataSource dataSource = (HikariDataSource) pool.getDataSource()) {
            assertEquals(TEST_DRIVER, dataSource.getDriverClassName());
            assertEquals("jdbc:test://host/db", dataSource.getJdbcUrl());
            assertEquals("someuser", dataSource.getUsername());
            assertEquals("somepass", dataSource.getPassword());
            assertEquals(9, dataSource.getMaximumPoolSize());
            assertTrue(dataSource.isReadOnly());
            assertEquals("select 1", dataSource.getConnectionTestQuery());
        }
    }

    @Test
    public void createConnectionPool_leavesTheTestQueryUnsetWhenJdbc4AndMarksTheWritePoolReadWrite() throws Exception {
        ConnectionPool pool = new DonkeyConnectionPools().createConnectionPool("db", TEST_DRIVER, "jdbc:test://host/db", "someuser", "somepass", true, "select 1", 3, false);

        try (HikariDataSource dataSource = (HikariDataSource) pool.getDataSource()) {
            assertEquals(3, dataSource.getMaximumPoolSize());
            assertFalse(dataSource.isReadOnly());
            assertNull(dataSource.getConnectionTestQuery());
        }
    }
}
