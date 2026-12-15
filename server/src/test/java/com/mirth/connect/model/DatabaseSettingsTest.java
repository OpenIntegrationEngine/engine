/*
 * Copyright (c) Mirth Corporation. All rights reserved.
 * 
 * http://www.mirthcorp.com
 * 
 * The software in this package is published under the terms of the MPL license a copy of which has
 * been included with this distribution in the LICENSE.txt file.
 */

package com.mirth.connect.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.util.Properties;

import org.junit.Test;

import com.mirth.connect.donkey.model.DatabaseConstants;

public class DatabaseSettingsTest {

    @Test
    public void getMappedDatabaseDriver_NullDriver_InvalidDatabase() throws Exception {
        DatabaseSettings databaseSettings = new DatabaseSettings();
        databaseSettings.setDatabase("dummy");
        databaseSettings.setDatabaseDriver(null);
        assertNull(databaseSettings.getMappedDatabaseDriver());
    }

    @Test
    public void getMappedDatabaseDriver_BlankDriver_ValidDatabase() throws Exception {
        DatabaseSettings databaseSettings = new DatabaseSettings();
        databaseSettings.setDatabase("postgres");
        databaseSettings.setDatabaseDriver(" ");
        assertEquals("org.postgresql.Driver", databaseSettings.getMappedDatabaseDriver());
    }

    @Test
    public void getMappedDatabaseDriver_NonBlankDriver() throws Exception {
        DatabaseSettings databaseSettings = new DatabaseSettings();
        databaseSettings.setDatabase("mysql");
        databaseSettings.setDatabaseDriver("test");
        assertEquals("test", databaseSettings.getMappedDatabaseDriver());
    }

    @Test
    public void getMappedReadOnlyDatabaseDriver_NullDriver_NullRODriver_NullDatabaseRO() throws Exception {
        DatabaseSettings databaseSettings = spy(new DatabaseSettings());
        databaseSettings.setDatabase("oracle");
        databaseSettings.setDatabaseDriver(null);
        databaseSettings.setDatabaseReadOnly(null);
        databaseSettings.setDatabaseReadOnlyDriver(null);
        assertEquals("oracle.jdbc.OracleDriver", databaseSettings.getMappedReadOnlyDatabaseDriver());
        verify(databaseSettings, times(1)).getMappedDatabaseDriver();
    }

    @Test
    public void getMappedReadOnlyDatabaseDriver_NullDriver_NullRODriver_InvalidDatabaseRO() throws Exception {
        DatabaseSettings databaseSettings = spy(new DatabaseSettings());
        databaseSettings.setDatabase("oracle");
        databaseSettings.setDatabaseDriver(null);
        databaseSettings.setDatabaseReadOnly("dummy");
        databaseSettings.setDatabaseReadOnlyDriver(null);
        assertNull(databaseSettings.getMappedReadOnlyDatabaseDriver());
        verify(databaseSettings, times(0)).getMappedDatabaseDriver();
    }

    @Test
    public void getMappedReadOnlyDatabaseDriver_NullDriver_NullRODriver_DifferentDatabaseRO() throws Exception {
        DatabaseSettings databaseSettings = spy(new DatabaseSettings());
        databaseSettings.setDatabase("oracle");
        databaseSettings.setDatabaseDriver(null);
        databaseSettings.setDatabaseReadOnly("mysql");
        databaseSettings.setDatabaseReadOnlyDriver(null);
        assertEquals("com.mysql.cj.jdbc.Driver", databaseSettings.getMappedReadOnlyDatabaseDriver());
        verify(databaseSettings, times(0)).getMappedDatabaseDriver();
    }

    @Test
    public void getMappedReadOnlyDatabaseDriver_NullDriver_NullRODriver_ValidDatabaseRO() throws Exception {
        DatabaseSettings databaseSettings = spy(new DatabaseSettings());
        databaseSettings.setDatabase("oracle");
        databaseSettings.setDatabaseDriver(null);
        databaseSettings.setDatabaseReadOnly("sqlserver");
        databaseSettings.setDatabaseReadOnlyDriver(null);
        assertEquals(MSSQL_DRIVER, databaseSettings.getMappedReadOnlyDatabaseDriver());
        verify(databaseSettings, times(0)).getMappedDatabaseDriver();
    }

    @Test
    public void getMappedReadOnlyDatabaseDriver_NonBlankRODriver() throws Exception {
        DatabaseSettings databaseSettings = spy(new DatabaseSettings());
        databaseSettings.setDatabase("oracle");
        databaseSettings.setDatabaseDriver(null);
        databaseSettings.setDatabaseReadOnly(null);
        databaseSettings.setDatabaseReadOnlyDriver("test");
        assertEquals("test", databaseSettings.getMappedReadOnlyDatabaseDriver());
        verify(databaseSettings, times(0)).getMappedDatabaseDriver();
    }

    @Test
    public void sqlServer_DefaultsToMicrosoftDriverWithJdbc4() throws Exception {
        Properties properties = sqlServer("jdbc:sqlserver://localhost:1433;databaseName=mirthdb", null).getProperties();
        assertEquals(MSSQL_DRIVER, properties.getProperty(DatabaseConstants.DATABASE_DRIVER));
        assertEquals("true", properties.getProperty(DatabaseConstants.DATABASE_JDBC4));
    }

    @Test
    public void sqlServer_JtdsUrlWithoutDriver_SelectsJtdsWithoutJdbc4() throws Exception {
        Properties properties = sqlServer(" JDBC:JTDS:sqlserver://localhost:1433/mirthdb", null).getProperties();
        assertEquals(DatabaseSettings.JTDS_DRIVER, properties.getProperty(DatabaseConstants.DATABASE_DRIVER));
        assertEquals("false", properties.getProperty(DatabaseConstants.DATABASE_JDBC4));
        assertEquals("SELECT 1", properties.getProperty(DatabaseConstants.DATABASE_TEST_QUERY));
    }

    @Test
    public void sqlServer_ExplicitJtdsDriver_NotJdbc4() throws Exception {
        Properties properties = sqlServer("jdbc:jtds:sqlserver://localhost/mirthdb", DatabaseSettings.JTDS_DRIVER).getProperties();
        assertEquals("false", properties.getProperty(DatabaseConstants.DATABASE_JDBC4));
    }

    @Test
    public void sqlServer_ExplicitMicrosoftDriver_Jdbc4() throws Exception {
        // Was false before 4.8.0 because the flag followed the database name, not the driver
        Properties properties = sqlServer("jdbc:sqlserver://localhost;databaseName=mirthdb", MSSQL_DRIVER).getProperties();
        assertEquals("true", properties.getProperty(DatabaseConstants.DATABASE_JDBC4));
    }

    @Test
    public void readOnly_FollowsItsOwnUrl() throws Exception {
        DatabaseSettings jtdsReadOnly = sqlServer("jdbc:sqlserver://primary;databaseName=mirthdb", null);
        jtdsReadOnly.setDatabaseReadOnlyUrl("jdbc:jtds:sqlserver://replica/mirthdb");
        Properties properties = jtdsReadOnly.getProperties();
        assertEquals(MSSQL_DRIVER, properties.getProperty(DatabaseConstants.DATABASE_DRIVER));
        assertEquals(DatabaseSettings.JTDS_DRIVER, properties.getProperty(DatabaseConstants.DATABASE_READONLY_DRIVER));
        assertEquals("true", properties.getProperty(DatabaseConstants.DATABASE_JDBC4));
        assertEquals("false", properties.getProperty(DatabaseConstants.DATABASE_READONLY_JDBC4));

        DatabaseSettings microsoftReadOnly = sqlServer("jdbc:jtds:sqlserver://primary/mirthdb", null);
        microsoftReadOnly.setDatabaseReadOnlyUrl("jdbc:sqlserver://replica;databaseName=mirthdb");
        properties = microsoftReadOnly.getProperties();
        assertEquals(DatabaseSettings.JTDS_DRIVER, properties.getProperty(DatabaseConstants.DATABASE_DRIVER));
        assertEquals(MSSQL_DRIVER, properties.getProperty(DatabaseConstants.DATABASE_READONLY_DRIVER));
        assertEquals("true", properties.getProperty(DatabaseConstants.DATABASE_READONLY_JDBC4));
    }

    @Test
    public void readOnly_WithoutUrl_InheritsInferredDriver() throws Exception {
        DatabaseSettings databaseSettings = sqlServer("jdbc:jtds:sqlserver://primary/mirthdb", null);
        assertEquals(DatabaseSettings.JTDS_DRIVER, databaseSettings.getMappedReadOnlyDatabaseDriver());
        assertEquals("false", databaseSettings.getProperties().getProperty(DatabaseConstants.DATABASE_READONLY_JDBC4));
    }

    private static final String MSSQL_DRIVER = "com.microsoft.sqlserver.jdbc.SQLServerDriver";

    private static DatabaseSettings sqlServer(String url, String driver) {
        DatabaseSettings databaseSettings = new DatabaseSettings();
        databaseSettings.setDatabase("sqlserver");
        databaseSettings.setDatabaseUrl(url);
        databaseSettings.setDatabaseDriver(driver);
        return databaseSettings;
    }
}
