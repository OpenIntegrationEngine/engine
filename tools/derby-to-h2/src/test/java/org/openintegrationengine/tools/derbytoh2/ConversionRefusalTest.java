// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine

package org.openintegrationengine.tools.derbytoh2;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.junit.Test;

/**
 * The databases the tool refuses, and what it leaves behind when it does: nothing at all when it
 * refuses before creating anything, and never a database under the real name.
 */
public class ConversionRefusalTest extends ConversionTestBase {

    @Test
    public void refusesAnOlderDatabaseBeforeCreatingAnything() throws Exception {
        try (DerbyFixture derby = DerbyFixture.create(derbyPath)) {
            derby.execute("UPDATE SCHEMA_INFO SET VERSION = '4.4.0'");
        }
        String message = assertRefused("OIE 4.4.0");
        assertThat(message, containsString("--accept-version 4.4.0"));
        assertThat(message, not(containsString("unfinished")));
        assertNoH2Files();
    }

    /**
     * A version the tool doesn't list, such as a 4.7 maintenance release, converts only when the
     * user names it.
     */
    @Test
    public void convertsAnUnlistedVersionOnlyWhenTold() throws Exception {
        try (DerbyFixture derby = DerbyFixture.create(derbyPath)) {
            derby.execute("UPDATE SCHEMA_INFO SET VERSION = '4.7.1'");
        }
        acceptVersion = "4.7.2";
        assertRefused("run the tool with --accept-version 4.7.1");
        assertNoH2Files();

        acceptVersion = "4.7.1";
        assertThat(convert(), containsString("Derby database: OIE 4.7.1"));
        assertTrue(Files.exists(H2Target.dataFile(h2Path)));
    }

    @Test
    public void refusesAnExistingTarget() throws Exception {
        try (DerbyFixture derby = DerbyFixture.create(derbyPath)) {
            derby.execute("UPDATE CONFIGURATION SET VALUE = 'x' WHERE NAME = 'smtp.auth'");
        }
        Files.write(H2Target.dataFile(h2Path), new byte[0]);

        assertRefused("already exists");
        assertEquals(0, Files.size(H2Target.dataFile(h2Path)));
    }

    @Test
    public void refusesToConvertOverADatabaseItAlreadyMade() throws Exception {
        try (DerbyFixture derby = DerbyFixture.create(derbyPath)) {
            derby.execute("UPDATE CONFIGURATION SET VALUE = 'x' WHERE NAME = 'smtp.auth'");
        }
        convert();
        byte[] converted = Files.readAllBytes(H2Target.dataFile(h2Path));

        String message = assertRefused("already exists");
        assertThat(message, not(containsString("holds no data")));
        assertArrayEquals(converted, Files.readAllBytes(H2Target.dataFile(h2Path)));
    }

    /**
     * A container started with the new image before the conversion connects to H2, which creates
     * the database file, then refuses to set up a schema beside the Derby folder.
     */
    @Test
    public void explainsTheEmptyDatabaseARefusedStartLeaves() throws Exception {
        try (DerbyFixture derby = DerbyFixture.create(derbyPath)) {
            derby.execute("UPDATE CONFIGURATION SET VALUE = 'x' WHERE NAME = 'smtp.auth'");
        }
        try (Connection h2 = DriverManager.getConnection("jdbc:h2:file:" + Sql.urlPath(h2Path), "", "")) {
            EngineScript.run(EngineScript.STARTUP_LOCK_TABLE, h2);
        }

        assertRefused("holds no data");
        assertTrue(Files.exists(H2Target.dataFile(h2Path)));
    }

    @Test
    public void refusesALeftoverUnfinishedDatabase() throws Exception {
        try (DerbyFixture derby = DerbyFixture.create(derbyPath)) {
            derby.execute("UPDATE CONFIGURATION SET VALUE = 'x' WHERE NAME = 'smtp.auth'");
        }
        Files.write(h2Path.resolveSibling("mirthdb.converting.mv.db"), new byte[0]);
        Files.write(h2Path.resolveSibling("mirthdb.converting.trace.db"), new byte[0]);

        String message = assertRefused("did not finish");
        assertThat(message, containsString("mirthdb.converting.trace.db"));
    }

    @Test
    public void refusesAColumnTypeH2CantStoreBeforeCreatingAnything() throws Exception {
        try (DerbyFixture derby = DerbyFixture.create(derbyPath)) {
            derby.execute("CREATE TYPE PLUGIN_THING EXTERNAL NAME 'java.util.ArrayList' LANGUAGE JAVA");
            derby.execute("CREATE TABLE PLUGIN_DATA (ID INTEGER, THING PLUGIN_THING)");
        }
        assertRefused("THING of table PLUGIN_DATA");
        assertNoH2Files();
    }

    @Test
    public void refusesAColumnDerbyComputesBeforeCreatingAnything() throws Exception {
        try (DerbyFixture derby = DerbyFixture.create(derbyPath)) {
            derby.execute("CREATE TABLE PLUGIN_CALC (A INTEGER, B INTEGER GENERATED ALWAYS AS (A * 2))");
        }
        assertRefused("Column B of table PLUGIN_CALC is computed by Derby");
        assertNoH2Files();
    }

    @Test
    public void refusesAForeignKeyIntoAnotherSchemaBeforeCreatingAnything() throws Exception {
        try (DerbyFixture derby = DerbyFixture.create(derbyPath)) {
            derby.execute("CREATE SCHEMA OTHER");
            derby.execute("CREATE TABLE OTHER.PARENT (ID INTEGER NOT NULL PRIMARY KEY)");
            derby.execute("CREATE TABLE PLUGIN_CHILD (PARENT_ID INTEGER REFERENCES OTHER.PARENT (ID))");
        }
        assertRefused("Table PLUGIN_CHILD has a foreign key to OTHER.PARENT");
        assertNoH2Files();
    }

    @Test
    public void refusesSchemaInfoInTwoSchemasBeforeCreatingAnything() throws Exception {
        try (DerbyFixture derby = DerbyFixture.create(derbyPath)) {
            derby.execute("CREATE SCHEMA OTHER");
            derby.execute("CREATE TABLE OTHER.SCHEMA_INFO (VERSION VARCHAR(40))");
        }
        assertRefused("more than one schema");
        assertNoH2Files();
    }

    /**
     * A database that went through other upgrades than OIE's, such as one Mirth Connect created,
     * can have columns the engine's H2 tables lack, or lack some they have. The tool stops before
     * copying any rows.
     */
    @Test
    public void refusesAnEngineTableWithAColumnH2DoesNotHave() throws Exception {
        try (DerbyFixture derby = DerbyFixture.create(derbyPath)) {
            derby.execute("ALTER TABLE CONFIGURATION ADD COLUMN NOTE VARCHAR(40)");
        }
        String message = assertRefused("Table CONFIGURATION differs");
        assertThat(message, containsString("only in Derby [NOTE]"));
        assertThat(message, containsString("mirthdb.converting.mv.db"));
        assertThat("no trace file to delete", message, not(containsString("trace.db")));
        assertFalse(Files.exists(H2Target.dataFile(h2Path)));
    }

    @Test
    public void refusesAnEngineTableMissingAColumnH2Has() throws Exception {
        try (DerbyFixture derby = DerbyFixture.create(derbyPath)) {
            derby.execute("ALTER TABLE PERSON DROP COLUMN INDUSTRY");
        }
        String message = assertRefused("Table PERSON differs");
        assertThat(message, containsString("only in H2 [INDUSTRY]"));
        assertFalse(Files.exists(H2Target.dataFile(h2Path)));
    }

    @Test
    public void refusesADatabaseMissingAnEngineTable() throws Exception {
        try (DerbyFixture derby = DerbyFixture.create(derbyPath)) {
            derby.execute("DROP TABLE DEBUGGER_USAGE");
        }
        assertRefused("The Derby database has no DEBUGGER_USAGE table");
        assertFalse(Files.exists(H2Target.dataFile(h2Path)));
    }

    @Test
    public void refusesSomethingThatIsNotAnOieDatabase() throws Exception {
        try (Connection derby = DriverManager.getConnection("jdbc:derby:" + Sql.urlPath(derbyPath) + ";create=true");
                Statement statement = derby.createStatement()) {
            statement.execute("CREATE TABLE SOMETHING (ID INTEGER)");
        }
        shutdownDerby();
        assertRefused("not an OIE database");
    }

    @Test
    public void refusesAFolderThatIsNotADerbyDatabase() throws Exception {
        Files.createDirectories(derbyPath);
        assertRefused("not a Derby database");
    }

    @Test
    public void reportsADerbyDatabaseDerbyCannotOpen() throws Exception {
        Files.createDirectories(derbyPath);
        Files.writeString(derbyPath.resolve("service.properties"), "damaged\n");

        String message = assertRefused("Could not open the Derby database");
        assertThat(message, not(containsString("in use")));
        assertNoH2Files();
    }

    /**
     * The engine still running is the likeliest mistake. Derby refuses a database another JVM has
     * booted, and the tool says what to do about it.
     */
    @Test
    public void refusesADerbyDatabaseAnotherProgramHasOpen() throws Exception {
        try (DerbyFixture derby = DerbyFixture.create(derbyPath)) {
            derby.addChannel(1, "6f1f3c1e-6a43-4c4e-9c35-3f5b5b8f0a01", Map.of());
        }
        Path errors = temp.getRoot().toPath().resolve("holder-errors.txt");
        String classPath = String.join(File.pathSeparator, codeLocation(Class.forName("org.apache.derby.jdbc.EmbeddedDriver")),
                codeLocation(HoldDerbyOpen.class));
        Process holder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djava.io.tmpdir=" + System.getProperty("java.io.tmpdir"), "-cp", classPath, HoldDerbyOpen.class.getName(),
                "jdbc:derby:" + Sql.urlPath(derbyPath))
                .directory(temp.getRoot()).redirectError(errors.toFile()).start();
        try {
            BufferedReader output = new BufferedReader(new InputStreamReader(holder.getInputStream(), StandardCharsets.UTF_8));
            assertEquals("the other JVM opened the database; its errors: " + Files.readString(errors), "open", output.readLine());

            String message = assertRefused("is in use by another program");
            assertThat(message, containsString("Stop the engine"));
            assertNoH2Files();
        } finally {
            holder.getOutputStream().close();
            assertTrue("the other JVM closed the database", holder.waitFor(1, TimeUnit.MINUTES));
        }
    }

    /**
     * A row H2 won't take stops the conversion and leaves no database under the real name. Derby
     * keeps a channel's keys even through Remove All Messages, so a content row without its
     * connector message needs a key someone dropped by hand.
     */
    @Test
    public void aFailedCopyLeavesNoFinishedDatabase() throws Exception {
        try (DerbyFixture derby = DerbyFixture.create(derbyPath)) {
            derby.addChannel(1, "6f1f3c1e-6a43-4c4e-9c35-3f5b5b8f0a01", Map.of());
            derby.execute("ALTER TABLE D_MC1 DROP CONSTRAINT D_MC1_FKEY");
            derby.execute("INSERT INTO D_MC1 (METADATA_ID, MESSAGE_ID, CONTENT_TYPE, CONTENT, IS_ENCRYPTED, DATA_TYPE) "
                    + "VALUES (0, 99, 1, 'orphan', false, 'HL7V2')");
        }
        String message = assertRefused("Copying table D_MC1 failed after writing 0 of its rows");
        assertThat(message, containsString("Referential integrity"));
        assertThat(message, containsString("mirthdb.converting.mv.db"));
        assertThat(message, not(containsString(DerbyToH2.MORE_MEMORY.trim())));
        assertFalse(Files.exists(H2Target.dataFile(h2Path)));
    }

    @Test
    public void stopsForEventsWithoutAnOutcomeWhenNoOneCanBeAsked() throws Exception {
        eventsWithoutOutcome(1);
        String message = assertRefused("Stopped before writing anything, because of 1 event without an outcome.");
        assertThat(message, containsString("--discard-events-without-outcome"));
        assertNoH2Files();
    }

    @Test
    public void stopsForEventsWithoutAnOutcomeWhenTheAnswerIsNo() throws Exception {
        eventsWithoutOutcome(2);
        assertRefused("Stopped before writing anything", "n\n", false);
        assertNoH2Files();
    }

    @Test
    public void stopsForEventsWithoutAnOutcomeWhenTheInputEnds() throws Exception {
        eventsWithoutOutcome(2);
        assertRefused("Stopped before writing anything", "", false);
        assertNoH2Files();
    }

    @Test
    public void leavesOutEventsWithoutAnOutcomeWhenTheAnswerIsYes() throws Exception {
        eventsWithoutOutcome(2);
        String output = convert("y\n", false);
        assertThat(output, containsString("Found 2 events without an outcome, which the engine's H2 table refuses:"));
        assertThat(output, containsString("event 2, 2026-01-02 00:00:00.0, no outcome"));
        assertThat(output, containsString("event 3, 2026-01-03 00:00:00.0, " + LONG_NAME.substring(0, 80) + "..."));
        assertThat(output, not(containsString(LONG_NAME)));
        assertThat(output, containsString("Leaving out 2 events without an outcome."));
        assertOnlyTheEventWithAnOutcomeWasCopied();
    }

    @Test
    public void leavesOutEventsWithoutAnOutcomeWhenTheOptionSaysSo() throws Exception {
        eventsWithoutOutcome(2);
        String output = convert(null, true);
        assertThat(output, containsString("Leaving out 2 events without an outcome."));
        assertOnlyTheEventWithAnOutcomeWasCopied();
    }

    private static final String LONG_NAME = "long " + "n".repeat(95);

    /**
     * One event with an outcome, then events without one (ids 2 and on). Derby's EVENT.OUTCOME
     * allows NULL; the engine's H2 table, like its table on every other database it supports, does not.
     */
    private void eventsWithoutOutcome(int count) throws Exception {
        try (DerbyFixture derby = DerbyFixture.create(derbyPath)) {
            derby.execute("INSERT INTO EVENT (DATE_CREATED, NAME, EVENT_LEVEL, OUTCOME, USER_ID) "
                    + "VALUES (?, 'kept', 'INFORMATION', 'SUCCESS', 1)", Timestamp.valueOf("2026-01-01 00:00:00"));
            for (int i = 0; i < count; i++) {
                derby.execute("INSERT INTO EVENT (DATE_CREATED, NAME, EVENT_LEVEL, OUTCOME, USER_ID) VALUES (?, ?, 'INFORMATION', "
                        + "NULL, 1)", Timestamp.valueOf("2026-01-0" + (i + 2) + " 00:00:00"), i == 0 ? "no outcome" : LONG_NAME);
            }
        }
    }

    private void assertOnlyTheEventWithAnOutcomeWasCopied() throws Exception {
        try (Connection h2 = openH2()) {
            assertEquals(1, number(h2, "SELECT COUNT(*) FROM EVENT"));
            assertEquals("kept", string(h2, "SELECT NAME FROM EVENT"));
        }
    }

    @Test
    public void refusesADerbyFolderThatDoesNotExist() throws Exception {
        assertRefused("The Derby database folder " + derbyPath + " does not exist.");
        assertNoH2Files();
    }

    @Test
    public void refusesAFileAsTheDerbyFolder() throws Exception {
        Files.write(derbyPath, new byte[0]);
        assertRefused(derbyPath + " is a file.");
        assertNoH2Files();
    }

    /**
     * H2 would create the missing folders and put the database where the engine won't look.
     */
    @Test
    public void refusesAnH2DatabaseInAFolderThatDoesNotExist() throws Exception {
        try (DerbyFixture derby = DerbyFixture.create(derbyPath)) {
            derby.execute("UPDATE CONFIGURATION SET VALUE = 'x' WHERE NAME = 'smtp.auth'");
        }
        Path missing = derbyPath.resolveSibling("missing");
        h2Path = missing.resolve("mirthdb");
        assertRefused("does not exist.");
        assertFalse(Files.exists(missing));
    }

    /**
     * H2 would write somedir.mv.db beside the folder somedir.
     */
    @Test
    public void refusesAFolderOtherThanTheDerbyFolderAsTheH2Database() throws Exception {
        try (DerbyFixture derby = DerbyFixture.create(derbyPath)) {
            derby.execute("UPDATE CONFIGURATION SET VALUE = 'x' WHERE NAME = 'smtp.auth'");
        }
        h2Path = Files.createDirectory(derbyPath.resolveSibling("somedir"));
        assertRefused("is a folder. --to names the H2 database");
        assertNoH2Files();
    }

    /**
     * Both drivers read a semicolon in a URL as the start of a setting.
     */
    @Test
    public void refusesASemicolonInAPath() throws Exception {
        derbyPath = Files.createDirectory(derbyPath.resolveSibling("a;b")).resolve("mirthdb");
        assertRefused("contains a semicolon");
    }

    private static String codeLocation(Class<?> type) throws Exception {
        return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
    }
}
