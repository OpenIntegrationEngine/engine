// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine

package org.openintegrationengine.tools.derbytoh2;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.ZoneId;
import java.util.List;
import java.util.TimeZone;

import org.junit.After;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;

/**
 * What the conversion tests share: an appdata folder holding the Derby database and, once
 * converted, the H2 one, both named mirthdb as in an installation, with the JVM's zone set to
 * Chicago, where the old engine is taken to have run.
 */
abstract class ConversionTestBase {

    static final ZoneId CHICAGO = ZoneId.of("America/Chicago");

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    private TimeZone originalZone;
    Path derbyPath;
    Path h2Path;
    String acceptVersion;

    @BeforeClass
    public static void quietDerby() {
        DerbyToH2.discardDerbyLog();
    }

    @Before
    public void setUp() throws Exception {
        originalZone = TimeZone.getDefault();
        // The old engine wrote Derby's dates with setTimestamp in its own zone; so does the fixture.
        TimeZone.setDefault(TimeZone.getTimeZone(CHICAGO));
        Path appdata = temp.newFolder("appdata").toPath();
        derbyPath = appdata.resolve("mirthdb");
        h2Path = appdata.resolve("mirthdb");
    }

    @After
    public void restoreZone() {
        TimeZone.setDefault(originalZone);
    }

    String convert() throws ConversionException {
        return convert(null, false);
    }

    /**
     * @param answers what the user types when asked, or null for a run with no one to ask
     */
    String convert(String answers, boolean discardEventsWithoutOutcome) throws ConversionException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        new Conversion(new Options(derbyPath, h2Path, CHICAGO, "", "", discardEventsWithoutOutcome, acceptVersion),
                new PrintStream(output, true, StandardCharsets.UTF_8),
                answers == null ? null : new BufferedReader(new StringReader(answers))).run();
        return output.toString(StandardCharsets.UTF_8);
    }

    String assertRefused(String expected) {
        return assertRefused(expected, null, false);
    }

    String assertRefused(String expected, String answers, boolean discardEventsWithoutOutcome) {
        try {
            convert(answers, discardEventsWithoutOutcome);
            fail("the conversion should have been refused");
            return null;
        } catch (ConversionException e) {
            assertThat(e.getMessage(), containsString(expected));
            return e.getMessage();
        }
    }

    void assertNoH2Files() throws Exception {
        try (var files = Files.list(h2Path.getParent())) {
            assertEquals("no H2 file was created", List.of(),
                    files.map(f -> f.getFileName().toString()).filter(n -> n.endsWith(".db")).toList());
        }
    }

    void shutdownDerby() {
        try {
            DriverManager.getConnection("jdbc:derby:" + Sql.urlPath(derbyPath) + ";shutdown=true");
        } catch (SQLException e) {
            assertEquals(e.getMessage(), "08006", e.getSQLState());
        }
    }

    Connection openH2() throws SQLException {
        return DriverManager.getConnection("jdbc:h2:file:" + Sql.urlPath(h2Path) + ";IFEXISTS=TRUE", "", "");
    }

    static long number(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    static String string(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
            rs.next();
            return rs.getString(1);
        }
    }
}
