// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine

package com.mirth.connect.server.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.net.URL;
import java.net.URLClassLoader;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Properties;

import org.junit.Test;

import com.mirth.connect.donkey.model.DatabaseConstants;
import com.mirth.connect.model.DatabaseSettings;

public class JtdsSupportTest {

    @Test
    public void toMicrosoftUrl_HostPortDatabase() {
        assertEquals("jdbc:sqlserver://db:1433;databaseName=mirthdb", JtdsSupport.toMicrosoftUrl("jdbc:jtds:sqlserver://db:1433/mirthdb"));
    }

    @Test
    public void toMicrosoftUrl_OptionalParts() {
        assertEquals("jdbc:sqlserver://db", JtdsSupport.toMicrosoftUrl("jdbc:jtds:sqlserver://db"));
        assertEquals("jdbc:sqlserver://db:1433", JtdsSupport.toMicrosoftUrl("jdbc:jtds:sqlserver://db:1433/"));
        assertEquals("jdbc:sqlserver://db;databaseName=mirthdb", JtdsSupport.toMicrosoftUrl(" JDBC:JTDS:SQLSERVER://db/mirthdb; "));
    }

    @Test
    public void toMicrosoftUrl_NotTranslated() {
        // Properties need a person: names and defaults differ between the drivers
        assertNull(JtdsSupport.toMicrosoftUrl("jdbc:jtds:sqlserver://db:1433/mirthdb;instance=SQLEXPRESS"));
        assertNull(JtdsSupport.toMicrosoftUrl("jdbc:jtds:sqlserver://db\\SQLEXPRESS/mirthdb"));
        // The Microsoft driver can't talk to Sybase
        assertNull(JtdsSupport.toMicrosoftUrl("jdbc:jtds:sybase://db:5000/mirthdb"));
        assertNull(JtdsSupport.toMicrosoftUrl("jdbc:sqlserver://db;databaseName=mirthdb"));
        assertNull(JtdsSupport.toMicrosoftUrl(null));
    }

    @Test
    public void getPropertyNames_NamesOnly() {
        assertEquals(Arrays.asList("instance", "domain", "password"), JtdsSupport.getPropertyNames("jdbc:jtds:sqlserver://db/mirthdb;instance=X; domain = CORP;password=s3cret;"));
        assertEquals(Collections.emptyList(), JtdsSupport.getPropertyNames("jdbc:jtds:sqlserver://db/mirthdb"));
    }

    @Test
    public void getJtdsUrlProperties() {
        Properties properties = new Properties();
        properties.setProperty(DatabaseConstants.DATABASE_DRIVER, DatabaseSettings.JTDS_DRIVER);
        properties.setProperty(DatabaseConstants.DATABASE_READONLY_DRIVER, DatabaseSettings.JTDS_DRIVER);
        assertEquals(Arrays.asList(DatabaseConstants.DATABASE_URL), JtdsSupport.getJtdsUrlProperties(properties));

        properties.setProperty(DatabaseConstants.DATABASE_ENABLE_READ_WRITE_SPLIT, "true");
        assertEquals(Arrays.asList(DatabaseConstants.DATABASE_URL, DatabaseConstants.DATABASE_READONLY_URL), JtdsSupport.getJtdsUrlProperties(properties));

        properties.setProperty(DatabaseConstants.DATABASE_DRIVER, "com.microsoft.sqlserver.jdbc.SQLServerDriver");
        assertEquals(Arrays.asList(DatabaseConstants.DATABASE_READONLY_URL), JtdsSupport.getJtdsUrlProperties(properties));
    }

    @Test
    public void getMissingServerDriverMessage_SimpleUrl() {
        Properties properties = new Properties();
        properties.setProperty(DatabaseConstants.DATABASE_URL, "jdbc:jtds:sqlserver://db:1433/mirthdb");
        String message = JtdsSupport.getMissingServerDriverMessage(properties, Arrays.asList(DatabaseConstants.DATABASE_URL));

        assertTrue(message, message.contains("database.url = jdbc:sqlserver://db:1433;databaseName=mirthdb"));
        assertTrue(message, message.contains("custom-lib"));
        assertTrue(message, message.contains("trustServerCertificate=true"));
        assertTrue(message, message.contains(JtdsSupport.DOC_URL));
    }

    @Test
    public void getMissingServerDriverMessage_PropertiesNeverIncludeValues() {
        Properties properties = new Properties();
        properties.setProperty(DatabaseConstants.DATABASE_URL, "jdbc:jtds:sqlserver://db/mirthdb;user=sa;password=s3cret");
        // Read-only URL unset: the read-only pool uses database.url
        List<String> urlProperties = Arrays.asList(DatabaseConstants.DATABASE_URL, DatabaseConstants.DATABASE_READONLY_URL);
        String message = JtdsSupport.getMissingServerDriverMessage(properties, urlProperties);

        assertFalse(message, message.contains("s3cret"));
        assertFalse(message, message.contains("db/mirthdb"));
        assertTrue(message, message.contains("rewrite database.url"));
        assertTrue(message, message.contains("rewrite database-readonly.url"));
        assertTrue(message, message.contains("[user, password]"));
    }

    @Test
    public void explainMissingDriver() {
        ClassNotFoundException original = new ClassNotFoundException("x");

        ClassNotFoundException explained = JtdsSupport.explainMissingDriver(" " + DatabaseSettings.JTDS_DRIVER, original);
        assertSame(original, explained.getCause());
        assertTrue(explained.getMessage(), explained.getMessage().contains("no longer included"));
        assertTrue(explained.getMessage(), explained.getMessage().contains("library resources"));

        assertSame(original, JtdsSupport.explainMissingDriver("org.postgresql.Driver", original));
        assertSame(original, JtdsSupport.explainMissingDriver(null, original));
    }

    @Test
    public void isDriverAvailable_NotBundled() throws Exception {
        try (URLClassLoader empty = new URLClassLoader(new URL[0], null)) {
            assertFalse(JtdsSupport.isDriverAvailable(empty));
        }
        // Guards against the jar coming back through a dependency
        assertFalse(JtdsSupport.isDriverAvailable(getClass().getClassLoader()));
    }
}
