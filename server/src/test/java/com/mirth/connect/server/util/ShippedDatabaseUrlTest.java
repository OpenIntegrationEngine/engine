// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine

package com.mirth.connect.server.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.InputStream;
import java.util.Properties;

import org.junit.Test;

/**
 * Checks the shipped H2 URL. WRITE_DELAY=0 and LOCK_TIMEOUT=60000 are explained in the comment above
 * database.url in conf/mirth.properties. The test copy of mirth.properties must use the same database
 * settings, so tests run the way a default server does.
 */
public class ShippedDatabaseUrlTest {

    @Test
    public void shippedDatabaseIsEmbeddedH2WithItsReliabilitySettings() throws Exception {
        Properties shipped = ShippedDatabaseUrl.loadShipped();
        String url = shipped.getProperty("database.url");

        assertEquals("h2", shipped.getProperty("database"));
        assertTrue(url, url.startsWith("jdbc:h2:file:${dir.appdata}/mirthdb;"));
        assertTrue("WRITE_DELAY=0 writes each commit before it returns; without it a crash loses the last half second of commits: " + url,
                url.contains(";WRITE_DELAY=0"));
        assertTrue("LOCK_TIMEOUT=60000 waits up to 60 seconds for a locked row; H2's default gives up after 2 seconds: " + url,
                url.contains(";LOCK_TIMEOUT=60000"));
    }

    @Test
    public void testCopyUsesTheShippedDatabaseSettings() throws Exception {
        Properties shipped = ShippedDatabaseUrl.loadShipped();
        Properties testCopy = new Properties();

        try (InputStream in = getClass().getResourceAsStream("/mirth.properties")) {
            testCopy.load(in);
        }

        for (String key : new String[] { "database", "database.url", "database.username", "database.password" }) {
            assertEquals("src/test/resources/mirth.properties must match conf/mirth.properties: " + key, shipped.getProperty(key), testCopy.getProperty(key));
        }
    }
}
