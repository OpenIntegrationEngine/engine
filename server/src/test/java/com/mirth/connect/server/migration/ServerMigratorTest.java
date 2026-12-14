// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: 2026 Tony Germano <tony@germano.name>

package com.mirth.connect.server.migration;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.mirth.connect.client.core.Version;
import com.mirth.connect.model.util.MigrationException;

/**
 * Runs {@link ServerMigrator#migrate()} against an embedded H2 file database set up the way the
 * shipped mirth.properties sets it up. The database already has a schema, so the version recorded
 * in SCHEMA_INFO decides what happens.
 */
public class ServerMigratorTest {

    /** Looks like a version from a newer release, which is how an unknown version shows up. */
    private static final String UNRECOGNIZED_VERSION = "99.0.0";

    private Connection connection;

    /** Holds the database file. */
    @Rule
    public TemporaryFolder databaseDir = new TemporaryFolder();

    @Before
    public void setUp() throws Exception {
        // The shipped database.url form and blank credentials; closing the connection closes the file.
        String url = "jdbc:h2:file:" + new File(databaseDir.getRoot(), "mirthdb").getAbsolutePath() + ";DB_CLOSE_ON_EXIT=FALSE;WRITE_DELAY=0;LOCK_TIMEOUT=60000";
        connection = DriverManager.getConnection(url, "", "");

        // An existing CONFIGURATION table means the schema is installed and must be migrated.
        // VALUE is a reserved word in H2, so the column is quoted as in h2-database.sql.
        execute("CREATE TABLE CONFIGURATION (CATEGORY VARCHAR(255) NOT NULL, NAME VARCHAR(255) NOT NULL, \"VALUE\" CLOB)");
        execute("CREATE TABLE SCHEMA_INFO (VERSION VARCHAR(40))");
    }

    @After
    public void tearDown() throws Exception {
        if (connection != null) {
            connection.close();
        }
    }

    @Test
    public void testLatestVersionIsLeftUnchanged() throws Exception {
        setSchemaVersion(Version.getLatest().getSchemaVersion());

        newMigrator().migrate();

        assertEquals(Version.getLatest().getSchemaVersion(), getOnlySchemaVersion());
    }

    @Test
    public void testUnrecognizedVersionIsRejected() throws Exception {
        assertNull("UNRECOGNIZED_VERSION is now a real version; pick another", Version.fromString(UNRECOGNIZED_VERSION));
        setSchemaVersion(UNRECOGNIZED_VERSION);

        MigrationException e = assertThrows(MigrationException.class, () -> newMigrator().migrate());

        assertTrue(e.getMessage(), e.getMessage().contains("\"" + UNRECOGNIZED_VERSION + "\""));
        assertEquals(UNRECOGNIZED_VERSION, getOnlySchemaVersion());
    }

    private ServerMigrator newMigrator() {
        ServerMigrator migrator = new ServerMigrator();
        migrator.setConnection(connection);
        migrator.setDatabaseType("h2");
        return migrator;
    }

    private void setSchemaVersion(String version) throws SQLException {
        execute("INSERT INTO SCHEMA_INFO (VERSION) VALUES ('" + version + "')");
    }

    /** Fails if SCHEMA_INFO does not hold exactly one row. */
    private String getOnlySchemaVersion() throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet resultSet = statement.executeQuery("SELECT VERSION FROM SCHEMA_INFO")) {
            assertTrue("SCHEMA_INFO is empty", resultSet.next());
            String version = resultSet.getString(1);
            assertFalse("SCHEMA_INFO has more than one row", resultSet.next());
            return version;
        }
    }

    private void execute(String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }
}
