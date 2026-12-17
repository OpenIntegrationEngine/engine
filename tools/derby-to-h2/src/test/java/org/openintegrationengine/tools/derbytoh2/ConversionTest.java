// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine

package org.openintegrationengine.tools.derbytoh2;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.Date;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Time;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TimeZone;
import java.util.TreeSet;

import org.junit.Test;

import com.mirth.connect.client.core.Version;

/**
 * Converts Derby databases built the way OIE 4.7.0 built them and checks the H2 result value by
 * value, plus the indexes, the id counters, the constraints of tables that aren't the engine's, and
 * the check the tool makes after reopening the database. ConversionRefusalTest has the refusals.
 */
public class ConversionTest extends ConversionTestBase {

    @Test
    public void copiesEveryTableValueForValue() throws Exception {
        try (DerbyFixture derby = DerbyFixture.create(derbyPath)) {
            populate(derby);
        }
        Map<String, List<String>> before = derbyContents();
        Set<String> derbyIndexes = derbyIndexes(false);
        Set<String> derbyConstraintIndexes = derbyIndexes(true);

        String output = convert();

        assertTrue(Files.exists(H2Target.dataFile(h2Path)));
        assertFalse(Files.exists(h2Path.resolveSibling("mirthdb.converting.mv.db")));
        assertThat(output, containsString("America/Chicago"));
        assertThat(output, containsString("Checked after reopening"));
        Set<String> copiedTables = new TreeSet<>(before.keySet());
        copiedTables.removeIf(name -> name.equals("SCHEMA_INFO") || name.startsWith("D_MSQ"));
        long copiedRows = copiedTables.stream().mapToLong(name -> before.get(name).size()).sum();
        assertThat(output, containsString(String.format("Copied %,d rows from %d tables.", copiedRows, copiedTables.size())));

        Map<String, List<String>> after = derbyContents();
        assertEquals("the Derby tables are unchanged", before, after);

        try (Connection h2 = openH2()) {
            for (Map.Entry<String, List<String>> table : before.entrySet()) {
                String name = table.getKey();
                if (name.equals("SCHEMA_INFO") || name.startsWith("D_MSQ")) {
                    continue;
                }
                assertEquals("rows of " + name, table.getValue(),
                        TableContents.rows(h2, Sql.quote(name), derbyColumns(name)));
            }
            assertEquals("the version the engine writes", Version.getLatest().getSchemaVersion(),
                    string(h2, "SELECT VERSION FROM SCHEMA_INFO"));

            // The _ in PL_AB matches any character in a metadata search: PLXAB's keys and index stay PLXAB's.
            assertEquals(0, number(h2, "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS WHERE TABLE_NAME = 'PL_AB'"));
            assertEquals(0, number(h2, "SELECT COUNT(*) FROM INFORMATION_SCHEMA.INDEXES WHERE TABLE_NAME = 'PL_AB'"));
            assertEquals(2, number(h2, "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS WHERE TABLE_NAME = 'PLXAB' "
                    + "AND CONSTRAINT_TYPE IN ('PRIMARY KEY', 'FOREIGN KEY')"));

            // Derby's message sequence tables became H2 sequences; every other table is there, and nothing more.
            Set<String> expectedTables = new TreeSet<>(before.keySet());
            expectedTables.removeIf(name -> name.startsWith("D_MSQ"));
            assertEquals(expectedTables, strings(h2, "SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA = 'PUBLIC'"));

            // Every index Derby had is there by name; the ones Derby made for constraints are not
            // copied, because H2 makes its own.
            Set<String> h2Indexes = strings(h2, "SELECT TABLE_NAME || '.' || INDEX_NAME FROM INFORMATION_SCHEMA.INDEXES "
                    + "WHERE TABLE_SCHEMA = 'PUBLIC'");
            Set<String> missing = new TreeSet<>(derbyIndexes);
            missing.removeAll(h2Indexes);
            assertEquals("Derby's indexes missing in H2", Set.of(), missing);
            Set<String> copiedConstraintIndexes = new TreeSet<>(derbyConstraintIndexes);
            copiedConstraintIndexes.retainAll(h2Indexes);
            assertEquals("indexes Derby made for constraints, copied as indexes", Set.of(), copiedConstraintIndexes);
            // The indexes Donkey gives a channel's tables, listed here because the fixture makes the
            // Derby ones with the same code the tool uses.
            Set<String> channelIndexes = new TreeSet<>(Set.of("D_M1.D_M1_INDEX1", "D_MM1.D_MM1_INDEX1", "D_MM1.D_MM1_INDEX2",
                    "D_MM1.D_MM1_INDEX3", "D_MM1.D_MM1_FKI", "D_MC1.D_MC1_FKI", "D_MA1.D_MA1_INDEX1", "D_MA1.D_MA1_FKI",
                    "D_MS1.D_MS1_INDEX1"));
            channelIndexes.removeAll(h2Indexes);
            assertEquals("channel 1's indexes missing in H2", Set.of(), channelIndexes);

            // The shipped database.url sets WRITE_DELAY=0, and the database the tool made keeps it.
            assertEquals("0", string(h2, "SELECT SETTING_VALUE FROM INFORMATION_SCHEMA.SETTINGS WHERE SETTING_NAME = 'WRITE_DELAY'"));
        }
    }

    /**
     * The old engine wrote in Chicago time; the tool runs where the default zone is UTC and is told
     * --timezone America/Chicago.
     */
    @Test
    public void readsDerbyDatesInTheGivenZone() throws Exception {
        try (DerbyFixture derby = DerbyFixture.create(derbyPath)) {
            populate(derby);
        }
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        convert();

        try (Connection h2 = openH2(); Statement statement = h2.createStatement();
                ResultSet rs = statement.executeQuery("SELECT DATE_CREATED FROM EVENT WHERE ID = 1")) {
            rs.next();
            OffsetDateTime created = rs.getObject(1, OffsetDateTime.class);
            assertEquals(LocalDateTime.of(2026, 6, 1, 12, 0).atOffset(ZoneOffset.ofHours(-5)).toInstant(), created.toInstant());
        }
    }

    /**
     * Derby timestamps hold nanoseconds; H2's, like PostgreSQL's, hold microseconds. The engine
     * writes milliseconds, so only data written some other way loses anything.
     */
    @Test
    public void roundsNanosecondsToMicroseconds() throws Exception {
        try (DerbyFixture derby = DerbyFixture.create(derbyPath)) {
            derby.execute("INSERT INTO PERSON_PASSWORD (PERSON_ID, PASSWORD, PASSWORD_DATE) VALUES (1, 'digest', ?)",
                    Timestamp.valueOf("2025-12-31 23:59:59.123456789"));
        }
        convert();

        try (Connection h2 = openH2(); Statement statement = h2.createStatement();
                ResultSet rs = statement.executeQuery("SELECT PASSWORD_DATE FROM PERSON_PASSWORD")) {
            rs.next();
            assertEquals(123_457_000, rs.getObject(1, OffsetDateTime.class).getNano());
        }
    }

    @Test
    public void restartsEveryIdCounterPastTheCopiedRows() throws Exception {
        try (DerbyFixture derby = DerbyFixture.create(derbyPath)) {
            populate(derby);
        }
        convert();

        try (Connection h2 = openH2()) {
            // Derby's next values were ahead of the largest ids: the third event, person and role were deleted.
            assertEquals(4, number(h2, "SELECT NEXT VALUE FOR EVENT_SEQUENCE"));
            assertEquals(4, number(h2, "SELECT NEXT VALUE FOR PERSON_SEQUENCE"));
            assertEquals(2, number(h2, "SELECT NEXT VALUE FOR DEBUG_USAGE_SEQUENCE"));
            // Channel 1's Derby counter said 10 with messages up to 3; channel 2 had none.
            assertEquals(10, number(h2, "SELECT NEXTVAL('D_MSQ1')"));
            assertEquals(1, number(h2, "SELECT NEXTVAL('D_MSQ2')"));

            try (Statement statement = h2.createStatement()) {
                statement.executeUpdate("INSERT INTO RBAC_ROLE (NAME) VALUES ('new')");
                assertEquals(4, number(h2, "SELECT ID FROM RBAC_ROLE WHERE NAME = 'new'"));
                statement.executeUpdate("INSERT INTO SENTINEL_MONITOR (THRESHOLD, \"KEY\") VALUES (1.5, 'k3')");
                assertEquals(11, number(h2, "SELECT MAX(ID) FROM SENTINEL_MONITOR"));
                statement.executeUpdate("INSERT INTO PLUGIN_LOG (MESSAGE) VALUES ('d')");
                assertEquals(4, number(h2, "SELECT ID FROM PLUGIN_LOG WHERE MESSAGE = 'd'"));
            }
        }
    }

    /**
     * Derby's counters behind the data: the largest copied id decides where each counter starts.
     */
    @Test
    public void startsACounterPastTheLargestIdWhenDerbysIsBehind() throws Exception {
        try (DerbyFixture derby = DerbyFixture.create(derbyPath)) {
            for (String name : new String[] { "first", "second" }) {
                derby.execute("INSERT INTO EVENT (DATE_CREATED, NAME, EVENT_LEVEL, OUTCOME, USER_ID) "
                        + "VALUES (NULL, ?, 'INFORMATION', 'SUCCESS', 1)", name);
            }
            derby.execute("ALTER TABLE EVENT ALTER COLUMN ID RESTART WITH 1");
            derby.addChannel(1, "6f1f3c1e-6a43-4c4e-9c35-3f5b5b8f0a01", Map.of());
            for (long id = 1; id <= 3; id++) {
                derby.execute("INSERT INTO D_M1 (ID, SERVER_ID, PROCESSED) VALUES (?, 'server-1', true)", id);
            }
            derby.execute("UPDATE D_MSQ1 SET ID = 2");
        }
        convert();

        try (Connection h2 = openH2()) {
            assertEquals(3, number(h2, "SELECT NEXT VALUE FOR EVENT_SEQUENCE"));
            assertEquals(4, number(h2, "SELECT NEXTVAL('D_MSQ1')"));
        }
    }

    /**
     * After reopening, the tool compares each table's row count with Derby and reads each id
     * counter back. A row deleted and a counter moved behind its back are what that check reports.
     */
    @Test
    public void theCheckAfterReopeningReportsMissingRowsAndMovedCounters() throws Exception {
        try (DerbyFixture derby = DerbyFixture.create(derbyPath)) {
            derby.addChannel(1, "6f1f3c1e-6a43-4c4e-9c35-3f5b5b8f0a01", Map.of());
            for (long id = 1; id <= 2; id++) {
                derby.execute("INSERT INTO D_M1 (ID, SERVER_ID, PROCESSED) VALUES (?, 'server-1', true)", id);
            }
            derby.execute("CREATE TABLE plugin_log (message VARCHAR(10), id INTEGER GENERATED ALWAYS AS IDENTITY PRIMARY KEY)");
            derby.execute("INSERT INTO plugin_log (message) VALUES ('a')");
            derby.execute("INSERT INTO plugin_log (message) VALUES ('b')");
        }
        convert();

        try (DerbySource derby = DerbySource.open(derbyPath); H2Target h2 = H2Target.open(h2Path, "", "")) {
            List<IdCounters.Counter> counters = IdCounters.restart(h2, derby, derby.tables(), Map.of("D_M1", "D_MSQ1"));
            List<String> tables = List.of("PERSON", "D_M1");
            assertEquals(List.of(), Conversion.differences(derby, h2, tables, counters, Map.of()));

            h2.execute("DELETE FROM D_M1 WHERE ID = 2");
            h2.execute("ALTER SEQUENCE D_MSQ1 RESTART WITH 1");
            h2.execute("ALTER TABLE PLUGIN_LOG ALTER COLUMN ID RESTART WITH 1");
            assertEquals(List.of("D_M1 has 2 rows in Derby and 1 in H2", "PLUGIN_LOG.ID starts at 1, expected 3",
                    "sequence D_MSQ1 starts at 1, expected 3"), Conversion.differences(derby, h2, tables, counters, Map.of()));
        }
    }

    @Test
    public void keepsTheConstraintsAndDefaultsOfOtherTables() throws Exception {
        try (DerbyFixture derby = DerbyFixture.create(derbyPath)) {
            populate(derby);
        }
        convert();

        try (Connection h2 = openH2(); Statement statement = h2.createStatement()) {
            try {
                statement.executeUpdate("INSERT INTO RBAC_ROLE (NAME) VALUES ('admins')");
                fail("the unique constraint on RBAC_ROLE.NAME was not copied");
            } catch (SQLException e) {
                assertEquals("23505", e.getSQLState());
            }

            try {
                statement.executeUpdate("INSERT INTO RBAC_ROLE_PERMISSION (ROLE_ID) VALUES (2)");
                fail("NOT NULL on RBAC_ROLE_PERMISSION.PERMISSION was not copied");
            } catch (SQLException e) {
                assertEquals("23502", e.getSQLState());
            }

            statement.executeUpdate("DELETE FROM RBAC_ROLE WHERE NAME = 'admins'");
            assertEquals("ON DELETE CASCADE was copied", 0,
                    number(h2, "SELECT COUNT(*) FROM RBAC_ROLE_PERMISSION WHERE PERMISSION = 'viewChannels'"));

            statement.executeUpdate("INSERT INTO SENTINEL_MONITOR (THRESHOLD, \"KEY\") VALUES (2, 'k2')");
            try (ResultSet rs = statement.executeQuery("SELECT ENABLED, STATE, CREATED_AT, UPDATED_AT FROM SENTINEL_MONITOR "
                    + "WHERE THRESHOLD = 2")) {
                rs.next();
                assertTrue(rs.getBoolean(1));
                assertEquals("INSUFFICIENT_DATA", rs.getString(2));
                assertNotNull(rs.getTimestamp(3));
                assertNotNull("Derby's DEFAULT CURRENT TIMESTAMP", rs.getTimestamp(4));
            }

            // Derby's unique index took one NULL key; H2's must refuse a second, as Derby did.
            try {
                statement.executeUpdate("INSERT INTO SENTINEL_MONITOR (THRESHOLD) VALUES (3)");
                fail("a second NULL in the unique index on KEY was accepted");
            } catch (SQLException e) {
                assertEquals("23505", e.getSQLState());
            }

            assertEquals(1, number(h2, "SELECT COUNT(*) FROM INFORMATION_SCHEMA.INDEXES WHERE TABLE_NAME = 'SENTINEL_MONITOR' "
                    + "AND INDEX_NAME = 'SENTINEL_MONITOR_STATE'"));

            Map<String, String> customTypes = new LinkedHashMap<>();
            try (ResultSet rs = statement.executeQuery("SELECT COLUMN_NAME, DATA_TYPE FROM INFORMATION_SCHEMA.COLUMNS "
                    + "WHERE TABLE_NAME = 'D_MCM1' ORDER BY ORDINAL_POSITION")) {
                while (rs.next()) {
                    customTypes.put(rs.getString(1), rs.getString(2));
                }
            }
            assertEquals(Map.of("METADATA_ID", "INTEGER", "MESSAGE_ID", "BIGINT", "SOURCE", "CHARACTER VARYING",
                    "AMOUNT", "NUMERIC", "FLAG", "BOOLEAN", "SEEN_AT", "TIMESTAMP"), customTypes);

            // Plugin columns keep their exact size: a decimal's precision and scale, the others' length.
            Map<String, String> sizes = new LinkedHashMap<>();
            try (ResultSet rs = statement.executeQuery("SELECT COLUMN_NAME, DATA_TYPE, NUMERIC_PRECISION, NUMERIC_SCALE, "
                    + "CHARACTER_MAXIMUM_LENGTH FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_NAME = 'SENTINEL_MONITOR' "
                    + "AND COLUMN_NAME IN ('THRESHOLD', 'STATE', 'KEY', 'TOKEN') ORDER BY ORDINAL_POSITION")) {
                while (rs.next()) {
                    sizes.put(rs.getString(1), rs.getString(2) + " " + (rs.getString(5) != null ? rs.getString(5)
                            : rs.getString(3) + "," + rs.getString(4)));
                }
            }
            assertEquals(Map.of("THRESHOLD", "NUMERIC 10,3", "STATE", "CHARACTER VARYING 32", "KEY", "CHARACTER VARYING 10",
                    "TOKEN", "BINARY VARYING 16"), sizes);

            // A plugin table's key into the engine's PERSON table.
            try {
                statement.executeUpdate("INSERT INTO PLUGIN_AUDIT (PERSON_ID, NOTE) VALUES (99, 'nobody')");
                fail("the key from PLUGIN_AUDIT into PERSON was not copied");
            } catch (SQLException e) {
                assertEquals("23506", e.getSQLState());
            }
            statement.executeUpdate("DELETE FROM PERSON WHERE USERNAME = 'jane'");
            assertEquals("ON DELETE CASCADE into PERSON was copied", 0, number(h2, "SELECT COUNT(*) FROM PLUGIN_AUDIT"));
        }
    }

    /**
     * Derby puts tables in a schema named after the user that created them, so a server with a
     * database.username in mirth.properties has its tables outside APP.
     */
    @Test
    public void convertsADatabaseWhoseTablesAreInAnotherSchema() throws Exception {
        try (DerbyFixture derby = DerbyFixture.create(derbyPath, "oie")) {
            derby.execute("UPDATE CONFIGURATION SET VALUE = 'in schema OIE' WHERE NAME = 'smtp.auth'");
            derby.addChannel(1, "6f1f3c1e-6a43-4c4e-9c35-3f5b5b8f0a01", Map.of("SOURCE", "String"));
            derby.execute("INSERT INTO D_M1 (ID, SERVER_ID, PROCESSED) VALUES (1, 'server-1', true)");
        }
        String output = convert();
        assertThat(output, containsString("schema OIE"));

        try (Connection h2 = openH2()) {
            assertEquals("in schema OIE", string(h2, "SELECT \"VALUE\" FROM CONFIGURATION WHERE NAME = 'smtp.auth'"));
            assertEquals(1, number(h2, "SELECT COUNT(*) FROM D_M1"));
        }
    }

    @Test
    public void acceptsADatabaseFrom452AndWritesTheCurrentVersion() throws Exception {
        try (DerbyFixture derby = DerbyFixture.create(derbyPath)) {
            derby.execute("UPDATE SCHEMA_INFO SET VERSION = '4.5.2'");
        }
        convert();

        try (Connection h2 = openH2()) {
            assertEquals(Version.getLatest().getSchemaVersion(), string(h2, "SELECT VERSION FROM SCHEMA_INFO"));
        }
    }

    private void populate(DerbyFixture derby) throws SQLException {
        // Server tables. The script already added the admin user (id 1) and default settings.
        derby.execute("INSERT INTO PERSON (USERNAME, FIRSTNAME, LAST_LOGIN, LOGGED_IN, USERCONSENT) VALUES (?, ?, ?, 1, true)",
                "jane", "Jäne Ünïcode", Timestamp.valueOf("2026-03-08 03:30:00"));
        derby.execute("INSERT INTO PERSON (USERNAME, LOGGED_IN) VALUES ('temporary', 0)");
        derby.execute("DELETE FROM PERSON WHERE USERNAME = 'temporary'");
        derby.execute("INSERT INTO PERSON_PASSWORD (PERSON_ID, PASSWORD, PASSWORD_DATE) VALUES (1, 'digest-1', ?)",
                Timestamp.valueOf("2025-12-31 23:59:59.123456"));
        derby.execute("INSERT INTO PERSON_PASSWORD (PERSON_ID, PASSWORD, PASSWORD_DATE) VALUES (2, 'digest-2', NULL)");
        derby.execute("INSERT INTO PERSON_PREFERENCE (PERSON_ID, NAME, VALUE) VALUES (2, 'firstlogin', 'false')");

        derby.execute("INSERT INTO EVENT (DATE_CREATED, NAME, EVENT_LEVEL, OUTCOME, ATTRIBUTES, USER_ID, IP_ADDRESS, SERVER_ID) "
                + "VALUES (?, 'summer', 'INFORMATION', 'SUCCESS', 'a=1', 1, '10.0.0.1', 'server-1')",
                Timestamp.valueOf("2026-06-01 12:00:00"));
        // 01:30 happens twice in Chicago that night; Derby can't tell which, and neither could the old engine.
        derby.execute("INSERT INTO EVENT (DATE_CREATED, NAME, EVENT_LEVEL, OUTCOME, USER_ID) "
                + "VALUES (?, 'clocks go back', 'WARNING', 'FAILURE', 2)", Timestamp.valueOf("2026-11-01 01:30:00"));
        derby.execute("INSERT INTO EVENT (DATE_CREATED, NAME, EVENT_LEVEL, OUTCOME, USER_ID) "
                + "VALUES (NULL, 'deleted', 'INFORMATION', 'SUCCESS', 1)");
        derby.execute("DELETE FROM EVENT WHERE ID = 3");

        derby.execute("INSERT INTO CHANNEL (ID, NAME, REVISION, CHANNEL) VALUES (?, 'ADT in', 3, ?)",
                "6f1f3c1e-6a43-4c4e-9c35-3f5b5b8f0a01", "<channel>" + "x".repeat(200_000) + "</channel>");
        derby.execute("INSERT INTO SCRIPT (GROUP_ID, ID, SCRIPT) VALUES ('Global', 'Deploy', 'return;')");
        derby.execute("INSERT INTO ALERT (ID, NAME, ALERT) VALUES ('0b6c1f2e-3d4a-4b5c-8d7e-9f0a1b2c3d4e', 'errors', '<alert/>')");
        derby.execute("INSERT INTO CODE_TEMPLATE_LIBRARY (ID, NAME, REVISION, LIBRARY) VALUES ('l1', 'Library', 1, '<lib/>')");
        derby.execute("INSERT INTO CODE_TEMPLATE (ID, NAME, REVISION, CODE_TEMPLATE) VALUES ('t1', 'Template', 1, '<t/>')");
        derby.execute("INSERT INTO CHANNEL_GROUP (ID, NAME, REVISION, CHANNEL_GROUP) VALUES ('g1', 'Group', 1, '<g/>')");
        derby.execute("INSERT INTO CONFIGURATION (CATEGORY, NAME, VALUE) VALUES ('core', 'server.name', 'Ünïcode ✓')");
        derby.execute("INSERT INTO DEBUGGER_USAGE (SERVER_ID, DUPP_COUNT, INVOCATION_COUNT) VALUES ('server-1', 2, 7)");

        // Channel 1 with messages and custom metadata; channel 2 never received anything.
        Map<String, String> customMetaData = new LinkedHashMap<>();
        customMetaData.put("SOURCE", "String");
        customMetaData.put("AMOUNT", "Number");
        customMetaData.put("FLAG", "Boolean");
        customMetaData.put("SEEN_AT", "Timestamp");
        derby.addChannel(1, "6f1f3c1e-6a43-4c4e-9c35-3f5b5b8f0a01", customMetaData);
        derby.addChannel(2, "9d8e7c6b-5a49-4838-a7b6-c5d4e3f2a1b0", Map.of());

        String odd = "NUL[\u0000] lone[\uD800] pair[\uD83D\uDE00] backslash[^~\\&] crlf[\r\n] umlaut[ß]";
        // A lone surrogate in a long value too, in case H2 stores long values differently.
        String large = "MSH|^~\\&|" + "0123456789".repeat(150_000) + "lone[\uD800]" + "0123456789".repeat(150_000);
        byte[] attachment = new byte[1_000_000];
        new Random(42).nextBytes(attachment);
        for (long id = 1; id <= 3; id++) {
            derby.execute("INSERT INTO D_M1 (ID, SERVER_ID, RECEIVED_DATE, PROCESSED, ORIGINAL_ID) VALUES (?, 'server-1', ?, ?, ?)",
                    id, Timestamp.valueOf("2026-02-0" + id + " 08:00:00.5"), id != 3, id == 2 ? 1L : null);
            derby.execute("INSERT INTO D_MM1 (ID, MESSAGE_ID, SERVER_ID, RECEIVED_DATE, STATUS, CONNECTOR_NAME, SEND_ATTEMPTS, "
                    + "SEND_DATE, CHAIN_ID, ORDER_ID) VALUES (0, ?, 'server-1', ?, 'T', 'Source', 1, NULL, 0, 0)",
                    id, Timestamp.valueOf("2026-02-0" + id + " 08:00:01"));
            derby.execute("INSERT INTO D_MC1 (METADATA_ID, MESSAGE_ID, CONTENT_TYPE, CONTENT, IS_ENCRYPTED, DATA_TYPE) "
                    + "VALUES (0, ?, 1, ?, false, 'HL7V2')", id, id == 1 ? odd : id == 2 ? large : null);
            derby.execute("INSERT INTO D_MCM1 (METADATA_ID, MESSAGE_ID, SOURCE, AMOUNT, FLAG, SEEN_AT) VALUES (0, ?, ?, ?, ?, ?)",
                    id, "lab-" + id, new BigDecimal("12.345678901234567").add(BigDecimal.valueOf(id)),
                    id % 2 == 0, Timestamp.valueOf("2026-03-08 04:30:00"));
        }
        derby.execute("INSERT INTO D_MA1 (ID, MESSAGE_ID, TYPE, SEGMENT_ID, ATTACHMENT_SIZE, CONTENT) "
                + "VALUES ('att-1', 2, 'application/pdf', 0, ?, ?)", attachment.length, attachment);
        derby.execute("INSERT INTO D_MS1 (METADATA_ID, SERVER_ID, RECEIVED, RECEIVED_LIFETIME, SENT) VALUES (0, 'server-1', 3, 30, 2)");
        derby.execute("INSERT INTO D_MS1 (METADATA_ID, SERVER_ID) VALUES (NULL, 'server-1')");
        derby.execute("UPDATE D_MSQ1 SET ID = 10");

        // Tables in the shape our plugins create on Derby.
        derby.execute("CREATE TABLE rbac_role (id INTEGER GENERATED ALWAYS AS IDENTITY PRIMARY KEY, "
                + "name VARCHAR(255) NOT NULL, description CLOB, CONSTRAINT rbac_role_name_uq UNIQUE (name))");
        derby.execute("CREATE TABLE rbac_role_permission (id INTEGER GENERATED ALWAYS AS IDENTITY PRIMARY KEY, "
                + "role_id INTEGER NOT NULL, permission VARCHAR(255) NOT NULL, "
                + "CONSTRAINT rbac_rp_role_fk FOREIGN KEY (role_id) REFERENCES rbac_role(id) ON DELETE CASCADE)");
        for (String role : new String[] { "admins", "auditors", "removed" }) {
            derby.execute("INSERT INTO rbac_role (name, description) VALUES (?, ?)", role, role + " role");
        }
        derby.execute("INSERT INTO rbac_role_permission (role_id, permission) VALUES (1, 'viewChannels')");
        derby.execute("INSERT INTO rbac_role_permission (role_id, permission) VALUES (2, 'viewEvents')");
        derby.execute("DELETE FROM rbac_role WHERE name = 'removed'");

        derby.execute("CREATE TABLE sentinel_monitor (id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, "
                + "enabled BOOLEAN DEFAULT true NOT NULL, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, "
                + "threshold DECIMAL(10, 3), state VARCHAR(32) DEFAULT 'INSUFFICIENT_DATA', value VARCHAR(10), "
                + "\"KEY\" VARCHAR(10), \"YEAR\" SMALLINT, ratio DOUBLE, starts_on DATE, starts_at TIME, "
                + "token VARCHAR(16) FOR BIT DATA, notes LONG VARCHAR, updated_at TIMESTAMP DEFAULT CURRENT TIMESTAMP)");
        derby.execute("CREATE INDEX sentinel_monitor_state ON sentinel_monitor (state, created_at DESC)");
        derby.execute("CREATE UNIQUE INDEX sentinel_monitor_key ON sentinel_monitor (\"KEY\")");
        derby.execute("INSERT INTO sentinel_monitor (id, enabled, created_at, threshold, state, value, \"KEY\", \"YEAR\", ratio, "
                + "starts_on, starts_at, token, notes) VALUES (10, false, ?, 99.125, 'OK', 'v', 'k', 2026, 0.25, ?, ?, ?, ?)",
                Timestamp.valueOf("2026-07-04 09:15:00"), Date.valueOf("2026-07-04"), Time.valueOf("09:15:00"),
                new byte[] { 0, 1, 2, (byte) 0xFF }, "long text ✓");
        derby.execute("INSERT INTO sentinel_monitor (threshold) VALUES (NULL)");
        // Two rows the index on (state, created_at), which isn't unique, has to take; no updated_at.
        for (String key : new String[] { "d1", "d2" }) {
            derby.execute("INSERT INTO sentinel_monitor (threshold, state, created_at, \"KEY\", updated_at) "
                    + "VALUES (7, 'DUP', ?, ?, NULL)", Timestamp.valueOf("2026-07-04 09:15:00"), key);
        }

        // An identity column that isn't the first; with the last row deleted, Derby's next id (4) is ahead.
        derby.execute("CREATE TABLE plugin_log (message VARCHAR(10), id INTEGER GENERATED ALWAYS AS IDENTITY PRIMARY KEY)");
        for (String message : new String[] { "a", "b", "c" }) {
            derby.execute("INSERT INTO plugin_log (message) VALUES (?)", message);
        }
        derby.execute("DELETE FROM plugin_log WHERE id = 3");

        // A plugin table with a key into one of the engine's tables.
        derby.execute("CREATE TABLE plugin_audit (person_id INTEGER NOT NULL, note VARCHAR(20), "
                + "CONSTRAINT plugin_audit_person_fk FOREIGN KEY (person_id) REFERENCES PERSON (ID) ON DELETE CASCADE)");
        derby.execute("INSERT INTO plugin_audit (person_id, note) VALUES (2, 'jane')");

        // A server with server.startuplocksleep set creates this table (derby-create-startup-lock-table.sql).
        derby.execute("CREATE TABLE STARTUP_LOCK (ID INTEGER NOT NULL PRIMARY KEY)");

        // In a metadata search, the _ in PL_AB matches any character, PLXAB's X included.
        derby.execute("CREATE TABLE pl_ab (x INTEGER)");
        derby.execute("CREATE TABLE plxab (y VARCHAR(10) NOT NULL PRIMARY KEY, z INTEGER, "
                + "CONSTRAINT plxab_role_fk FOREIGN KEY (z) REFERENCES rbac_role (id))");
        derby.execute("CREATE INDEX plxab_zy ON plxab (z, y)");
        derby.execute("INSERT INTO pl_ab (x) VALUES (1)");
        derby.execute("INSERT INTO plxab (y, z) VALUES ('y', 2)");
    }

    private Map<String, List<String>> derbyContents() throws Exception {
        Map<String, List<String>> contents = new LinkedHashMap<>();
        try (Connection derby = DriverManager.getConnection("jdbc:derby:" + Sql.urlPath(derbyPath))) {
            List<String> tables = new ArrayList<>();
            try (ResultSet rs = derby.getMetaData().getTables(null, "APP", null, new String[] { "TABLE" })) {
                while (rs.next()) {
                    tables.add(rs.getString("TABLE_NAME"));
                }
            }
            for (String table : tables) {
                contents.put(table, TableContents.rows(derby, "APP." + Sql.quote(table), columns(derby, "APP", table)));
            }
        }
        shutdownDerby();
        return contents;
    }

    private List<String> derbyColumns(String table) throws Exception {
        try (Connection derby = DriverManager.getConnection("jdbc:derby:" + Sql.urlPath(derbyPath))) {
            return columns(derby, "APP", table);
        } finally {
            shutdownDerby();
        }
    }

    private static List<String> columns(Connection connection, String schema, String table) throws SQLException {
        List<String> columns = new ArrayList<>();
        try (ResultSet rs = connection.getMetaData().getColumns(null, schema, table, null)) {
            while (rs.next()) {
                if (table.equals(rs.getString("TABLE_NAME"))) {
                    columns.add(rs.getString("COLUMN_NAME"));
                }
            }
        }
        return columns;
    }

    /**
     * TABLE.INDEX for each index Derby has in the APP schema: the ones that back a constraint, or
     * the others.
     */
    private Set<String> derbyIndexes(boolean backingConstraints) throws Exception {
        Set<String> indexes = new TreeSet<>();
        try (Connection derby = DriverManager.getConnection("jdbc:derby:" + Sql.urlPath(derbyPath));
                Statement statement = derby.createStatement();
                ResultSet rs = statement.executeQuery("SELECT t.TABLENAME, g.CONGLOMERATENAME FROM SYS.SYSCONGLOMERATES g "
                        + "JOIN SYS.SYSTABLES t ON g.TABLEID = t.TABLEID JOIN SYS.SYSSCHEMAS s ON t.SCHEMAID = s.SCHEMAID "
                        + "WHERE s.SCHEMANAME = 'APP' AND g.ISINDEX AND g.ISCONSTRAINT = " + backingConstraints)) {
            while (rs.next()) {
                indexes.add(rs.getString(1) + "." + rs.getString(2));
            }
        } finally {
            shutdownDerby();
        }
        return indexes;
    }

    private static Set<String> strings(Connection connection, String sql) throws SQLException {
        Set<String> values = new TreeSet<>();
        try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
            while (rs.next()) {
                values.add(rs.getString(1));
            }
        }
        return values;
    }
}
