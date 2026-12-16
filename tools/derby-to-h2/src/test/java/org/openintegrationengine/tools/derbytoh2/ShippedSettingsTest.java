// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine

package org.openintegrationengine.tools.derbytoh2;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

import org.junit.Test;

/**
 * H2 stores some URL settings in the database file. The tool opens the new database with the ones
 * the shipped database.url sets, so the file it writes holds what an engine-created one would. This
 * fails when conf/mirth.properties gains or changes a setting the tool doesn't account for.
 */
public class ShippedSettingsTest {

    /**
     * Settings in the shipped database.url that apply only to the connection that names them, so
     * the tool doesn't need them.
     */
    private static final Set<String> CONNECTION_SETTINGS = Set.of("DB_CLOSE_ON_EXIT", "LOCK_TIMEOUT");

    @Test
    public void theToolStoresWhatTheShippedUrlStores() throws IOException {
        Map<String, String> shipped = shippedUrlSettings();

        for (Map.Entry<String, String> setting : shipped.entrySet()) {
            if (!CONNECTION_SETTINGS.contains(setting.getKey())) {
                assertEquals("shipped setting " + setting.getKey() + "; add it to H2Target.STORED_SETTINGS, or to "
                        + "CONNECTION_SETTINGS if H2 does not keep it in the file", setting.getValue(),
                        H2Target.STORED_SETTINGS.get(setting.getKey()));
            }
        }
        for (Map.Entry<String, String> setting : H2Target.STORED_SETTINGS.entrySet()) {
            assertEquals("the shipped database.url's " + setting.getKey(), setting.getValue(), shipped.get(setting.getKey()));
        }
    }

    private static Map<String, String> shippedUrlSettings() throws IOException {
        String shipped = System.getProperty("oie.shippedMirthProperties");
        assertNotNull("Run through Gradle, which sets oie.shippedMirthProperties.", shipped);
        Properties properties = new Properties();
        try (InputStream in = Files.newInputStream(Path.of(shipped))) {
            properties.load(in);
        }
        String url = properties.getProperty("database.url");
        assertTrue(url, url.startsWith("jdbc:h2:file:"));

        Map<String, String> settings = new LinkedHashMap<>();
        String[] parts = url.split(";");
        for (int i = 1; i < parts.length; i++) {
            String[] keyValue = parts[i].split("=", 2);
            settings.put(keyValue[0].trim().toUpperCase(Locale.ROOT), keyValue.length > 1 ? keyValue[1].trim() : "");
        }
        return settings;
    }
}
