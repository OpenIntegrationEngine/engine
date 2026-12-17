// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine

package com.mirth.connect.server.util;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

/**
 * The database settings of the shipped conf/mirth.properties, for tests that open an embedded H2
 * database the way a default server does, so the URL's settings are written in that file only.
 */
public final class ShippedDatabaseUrl {

    /** The shipped configuration, relative to the server project, where Gradle runs the tests. */
    public static final File SHIPPED_MIRTH_PROPERTIES = new File("conf/mirth.properties");

    private ShippedDatabaseUrl() {}

    public static Properties loadShipped() throws IOException {
        Properties properties = new Properties();

        try (InputStream in = new FileInputStream(SHIPPED_MIRTH_PROPERTIES)) {
            properties.load(in);
        }

        return properties;
    }

    /** The shipped H2 database.url with its database file moved to mirthdb in the given directory. */
    public static String h2In(File directory) throws IOException {
        String url = loadShipped().getProperty("database.url");
        int settings = url.indexOf(';');

        return "jdbc:h2:file:" + new File(directory, "mirthdb").getAbsolutePath() + (settings < 0 ? "" : url.substring(settings));
    }
}
