// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine

package com.mirth.connect.server.util;

import static com.mirth.connect.model.DatabaseSettings.JTDS_DRIVER;

import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.commons.lang3.StringUtils;

import com.mirth.connect.donkey.model.DatabaseConstants;
import com.mirth.connect.model.DatabaseSettings;

/**
 * Helpers for the removal of the bundled jTDS driver in 4.8.0. jTDS still works if the user
 * supplies the jar, so these explain what to do rather than forbid it.
 */
public final class JtdsSupport {

    public static final String DOC_PATH = "docs/jtds-removal.md";
    public static final String DOC_URL = "https://github.com/OpenIntegrationEngine/engine/blob/main/server/docs/jtds-removal.md";

    /*
     * Only the plain host[:port][/database] form is translated. Anything with ;properties needs a
     * person to decide: jTDS and Microsoft names and defaults differ, notably for encryption,
     * instances and domain authentication.
     */
    private static final Pattern SIMPLE_URL = Pattern.compile("(?i)^jdbc:jtds:sqlserver://([^:/;\\\\\\s]+)(?::(\\d+))?(?:/([^;/\\s]+))?/?(;.*)?$");
    private static final Pattern PROPERTY_NAME = Pattern.compile(";\\s*([^=;]+?)\\s*=");

    private JtdsSupport() {}

    public static String seeDocs() {
        return "See " + DOC_PATH + " in the installation directory, or " + DOC_URL;
    }

    public static boolean isDriverAvailable(ClassLoader classLoader) {
        try {
            Class.forName(JTDS_DRIVER, false, classLoader);
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    /**
     * Returns the equivalent Microsoft driver URL for a jTDS SQL Server URL without properties, or
     * null if the URL can't be translated safely.
     */
    public static String toMicrosoftUrl(String jtdsUrl) {
        Matcher matcher = SIMPLE_URL.matcher(StringUtils.trimToEmpty(jtdsUrl));
        if (!matcher.matches() || StringUtils.isNotBlank(StringUtils.removeStart(matcher.group(4), ";"))) {
            return null;
        }

        StringBuilder url = new StringBuilder("jdbc:sqlserver://").append(matcher.group(1));
        if (matcher.group(2) != null) {
            url.append(':').append(matcher.group(2));
        }
        if (matcher.group(3) != null) {
            url.append(";databaseName=").append(matcher.group(3));
        }
        return url.toString();
    }

    /**
     * Returns the names, never the values, of the ;properties in a jTDS URL. The values can
     * include a password.
     */
    static List<String> getPropertyNames(String jtdsUrl) {
        List<String> names = new ArrayList<String>();
        String url = StringUtils.trimToEmpty(jtdsUrl);
        int start = url.indexOf(';');
        if (start >= 0) {
            Matcher matcher = PROPERTY_NAME.matcher(url.substring(start));
            while (matcher.find()) {
                names.add(matcher.group(1));
            }
        }
        return names;
    }

    /**
     * Returns the database properties (as produced by {@link DatabaseSettings#getProperties()})
     * whose pool would use jTDS: database.url, and database-readonly.url when the read/write split
     * is enabled.
     */
    public static List<String> getJtdsUrlProperties(Properties dbProperties) {
        List<String> urlProperties = new ArrayList<String>();
        if (JTDS_DRIVER.equals(dbProperties.getProperty(DatabaseConstants.DATABASE_DRIVER))) {
            urlProperties.add(DatabaseConstants.DATABASE_URL);
        }
        if (Boolean.parseBoolean(dbProperties.getProperty(DatabaseConstants.DATABASE_ENABLE_READ_WRITE_SPLIT)) && JTDS_DRIVER.equals(dbProperties.getProperty(DatabaseConstants.DATABASE_READONLY_DRIVER))) {
            urlProperties.add(DatabaseConstants.DATABASE_READONLY_URL);
        }
        return urlProperties;
    }

    /**
     * Explains how to start the server when mirth.properties selects jTDS but the jar is not
     * present. Never includes URL property values.
     */
    public static String getMissingServerDriverMessage(Properties dbProperties, List<String> urlProperties) {
        StringBuilder message = new StringBuilder();
        message.append("The jTDS SQL Server driver (").append(JTDS_DRIVER).append(") is no longer included with Open Integration Engine, and it was not found in custom-lib. mirth.properties still uses it.");

        for (String urlProperty : urlProperties) {
            String url = dbProperties.getProperty(urlProperty);
            if (StringUtils.isBlank(url) && DatabaseConstants.DATABASE_READONLY_URL.equals(urlProperty)) {
                url = dbProperties.getProperty(DatabaseConstants.DATABASE_URL);
            }

            String microsoftUrl = toMicrosoftUrl(url);
            if (microsoftUrl != null) {
                message.append(" To switch to the Microsoft driver, set ").append(urlProperty).append(" = ").append(microsoftUrl).append('.');
            } else {
                message.append(" To switch to the Microsoft driver, rewrite ").append(urlProperty).append(" in jdbc:sqlserver:// form");
                List<String> names = getPropertyNames(url);
                if (!names.isEmpty()) {
                    message.append("; its jTDS properties ").append(names).append(" have different names or defaults in the Microsoft driver");
                }
                message.append('.');
            }
        }

        message.append(" The Microsoft driver encrypts connections and validates the server certificate by default; add ;trustServerCertificate=true only for a server with a self-signed certificate.");
        message.append(" To keep using jTDS instead, put the jTDS jar in custom-lib and set database.driver = ").append(JTDS_DRIVER).append('.');
        message.append(' ').append(seeDocs()).append('.');
        return message.toString();
    }

    public static String getUnsupportedServerDriverWarning() {
        return "The OIE database is using a user-supplied jTDS driver (" + JTDS_DRIVER + "). jTDS is no longer included or supported, and lacks the TLS fix the bundled copy had; switch to the Microsoft SQL Server driver. " + seeDocs() + ".";
    }

    /**
     * Wraps a failure to load a connector's driver class with directions when the class is jTDS.
     * Returns the original exception for any other driver.
     */
    public static ClassNotFoundException explainMissingDriver(String driver, ClassNotFoundException e) {
        if (!JTDS_DRIVER.equals(StringUtils.trim(driver))) {
            return e;
        }

        return new ClassNotFoundException("The jTDS driver (" + JTDS_DRIVER + ") is no longer included with Open Integration Engine. Switch to the Microsoft SQL Server driver (com.microsoft.sqlserver.jdbc.SQLServerDriver, jdbc:sqlserver:// URL), or add the jTDS jar to this channel's library resources. " + seeDocs() + ".", e);
    }
}
