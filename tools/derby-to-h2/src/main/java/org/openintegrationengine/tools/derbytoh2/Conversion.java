// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine

package org.openintegrationengine.tools.derbytoh2;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.TreeSet;

import com.mirth.connect.client.core.Version;
import com.mirth.connect.model.util.MigrationException;

/**
 * One conversion, start to finish. The H2 database is built under a temporary name and gets its
 * real name only after it has been closed, reopened and checked, so an interrupted conversion can't
 * leave a file the engine would start on.
 */
final class Conversion {

    /**
     * Derby schema versions the tool accepts. Their tables are identical, and no migration step
     * runs between them (ServerMigrator has none for 4.6.0 or 4.7.0).
     */
    static final List<String> SUPPORTED_VERSIONS = List.of("4.5.2", "4.6.0", "4.7.0");

    private static final String SCHEMA_INFO = "SCHEMA_INFO";
    private static final String STARTUP_LOCK = "STARTUP_LOCK";
    private static final Set<String> BASE_METADATA_COLUMNS = Set.of("METADATA_ID", "MESSAGE_ID");
    private static final String EVENT = "EVENT";

    private final Options options;
    private final PrintStream out;
    private final BufferedReader answers;

    /**
     * What createTables built: the tables to copy, parents first; the ones made from Derby's
     * catalog; and each channel's message table with its message id sequence.
     */
    private record Layout(List<String> copyOrder, List<String> genericTables, Map<String, String> messageSequences) {}

    /**
     * @param answers where the user's answers come from, or null when no one can be asked, as when
     *        the tool runs from a script
     */
    Conversion(Options options, PrintStream out, BufferedReader answers) {
        this.options = options;
        this.out = out;
        this.answers = answers;
    }

    void run() throws ConversionException {
        refuseBadPaths(options.from(), options.to());
        Path target = H2Target.dataFile(options.to());
        Path work = options.to().resolveSibling(options.to().getFileName() + ".converting");
        Path workFile = H2Target.dataFile(work);
        if (Files.exists(target)) {
            if (H2Target.holdsNoData(options.to(), options.toUser(), options.toPassword())) {
                throw new ConversionException(target + " holds no data. A server started with an H2 configuration "
                        + "before the conversion leaves it behind when it refuses the Derby database. Delete it, and "
                        + H2Target.traceFile(options.to()).getFileName() + " if it is there, then run the tool again.");
            }
            throw new ConversionException("The H2 database " + target + " already exists. The tool only creates a new "
                    + "database; move the existing one aside first.");
        }
        if (Files.exists(workFile)) {
            throw new ConversionException(workFile + " is left from a conversion that did not finish. "
                    + leftoverAdvice(work));
        }

        // Derby's getTimestamp reads the JVM's default time zone. (The H2 side is told the offset or
        // the wall-clock time explicitly, so H2's own session zone doesn't matter.)
        TimeZone.setDefault(TimeZone.getTimeZone(options.timeZone()));
        out.println("Dates in the Derby database are read as " + options.timeZone() + " time.");
        out.println("Opening the Derby database at " + options.from() + ". If the engine was not stopped cleanly, "
                + "Derby recovers the database first, which can take a while.");

        try {
            convert(work);
        } catch (ConversionException e) {
            throw withLeftover(e.getMessage(), e.getCause(), work);
        } catch (OutOfMemoryError e) {
            throw withLeftover(e + DerbyToH2.MORE_MEMORY, e, work);
        } catch (RuntimeException | Error e) {
            throw withLeftover("Unexpected error: " + e, e, work);
        }

        move(workFile, target);
        out.println();
        out.println("The H2 database is ready: " + target);
        if (Files.exists(H2Target.traceFile(work))) {
            out.println("H2 also wrote " + H2Target.traceFile(work) + ", its log of errors and warnings. The database "
                    + "passed its checks; the file can be deleted.");
        }
        out.println("Next, as section 5 of docs/README.txt says: move the H2 database into dir.appdata if it isn't there "
                + "and make the server's account its owner, set database and database.url in conf/mirth.properties, and "
                + "start the engine. The Derby database is left where it was.");
    }

    /**
     * Mistakes in --from and --to that the drivers would otherwise report in their own terms, or
     * not at all: H2 creates missing folders, and writes NAME.mv.db beside a folder named NAME.
     */
    private static void refuseBadPaths(Path from, Path to) throws ConversionException {
        for (Path path : List.of(from, to)) {
            if (path.toAbsolutePath().toString().contains(";")) {
                throw new ConversionException(path.toAbsolutePath() + " contains a semicolon, which Derby and H2 read as "
                        + "the start of a setting. Move or rename the folder.");
            }
        }
        if (!Files.exists(from)) {
            throw new ConversionException("The Derby database folder " + from + " does not exist.");
        }
        if (!Files.isDirectory(from)) {
            throw new ConversionException(from + " is a file. --from names the Derby database folder, normally appdata/mirthdb.");
        }
        try {
            if (Files.isDirectory(to) && !Files.isSameFile(to, from)) {
                throw new ConversionException(to + " is a folder. --to names the H2 database without its .mv.db ending, "
                        + "normally appdata/mirthdb, which H2 stores as appdata/mirthdb.mv.db.");
            }
        } catch (IOException e) {
            throw new ConversionException("Could not read " + to + ": " + e.getMessage(), e);
        }
        Path folder = to.toAbsolutePath().getParent();
        if (folder == null || !Files.isDirectory(folder)) {
            throw new ConversionException("The folder for the H2 database, " + folder + ", does not exist.");
        }
    }

    private static ConversionException withLeftover(String message, Throwable cause, Path work) {
        if (Files.exists(H2Target.dataFile(work))) {
            message += System.lineSeparator() + "The unfinished H2 database is " + H2Target.dataFile(work) + ". "
                    + leftoverAdvice(work);
        }
        return new ConversionException(message, cause);
    }

    private static String leftoverAdvice(Path work) {
        return "Delete it" + (Files.exists(H2Target.traceFile(work)) ? ", and " + H2Target.traceFile(work) + "," : "")
                + " before running the tool again.";
    }

    private void convert(Path work) throws ConversionException {
        try (DerbySource derby = DerbySource.open(options.from())) {
            String version = derby.schemaVersion();
            boolean accepted = version != null && version.equals(options.acceptVersion());
            if (!SUPPORTED_VERSIONS.contains(version) && !accepted) {
                throw new ConversionException("The Derby database is from OIE " + version + ". The tool converts databases from "
                        + String.join(", ", SUPPORTED_VERSIONS) + ". Upgrade to 4.7.0 on Derby, start and stop the engine "
                        + "once, then convert." + (version == null ? "" : " For another release with the same tables, run "
                        + "the tool with --accept-version " + version + "; it still stops if a table differs."));
            }
            Map<String, DerbyTable> derbyTables = derby.tables();
            out.println("Derby database: OIE " + version + ", schema " + derby.schema() + ", " + derbyTables.size() + " tables.");
            refuseWhatCantBeCopied(derbyTables);
            Map<String, String> rowsToCopy = derbyTables.containsKey(EVENT) ? eventsWithoutOutcome(derby) : Map.of();

            Layout layout;
            List<IdCounters.Counter> counters;
            try (H2Target h2 = H2Target.create(work, options.toUser(), options.toPassword())) {
                layout = createTables(derby, derbyTables, h2);
                copyRows(derby, derbyTables, h2, layout, rowsToCopy);
                finishGenericTables(h2, derbyTables, layout);
                counters = IdCounters.restart(h2, derby, derbyTables, layout.messageSequences());
                h2.shutdown();
            }
            verify(derby, work, layout.copyOrder(), counters, rowsToCopy);
        } catch (SQLException e) {
            throw new ConversionException(e.getMessage(), e);
        } catch (MigrationException e) {
            throw new ConversionException("Creating the engine's tables failed: " + e.getMessage(), e);
        }
    }

    /**
     * Events with no outcome. Derby's EVENT table allows them; the engine's H2 table, like its table
     * on every other database it supports, does not, and the engine never writes one. They are left
     * out only if the user says so, before anything is written.
     *
     * @return the rows of each table to copy, as a condition, for the tables not copied whole
     */
    private Map<String, String> eventsWithoutOutcome(DerbySource derby) throws SQLException, ConversionException {
        long count = derby.count(EVENT, "OUTCOME IS NULL");
        if (count == 0) {
            return Map.of();
        }
        out.println("Found " + events(count) + " without an outcome, which the engine's H2 table refuses:");
        try (Statement statement = derby.connection().createStatement();
                ResultSet rs = statement.executeQuery("SELECT ID, DATE_CREATED, NAME FROM " + derby.qualified(EVENT)
                        + " WHERE OUTCOME IS NULL ORDER BY ID FETCH FIRST 5 ROWS ONLY")) {
            while (rs.next()) {
                String name = rs.getString(3);
                out.println("  event " + rs.getLong(1) + ", " + rs.getTimestamp(2) + ", "
                        + (name.length() > 80 ? name.substring(0, 80) + "..." : name));
            }
        }
        if (!options.discardEventsWithoutOutcome() && !confirmed("Leave out the events without an outcome? [y/N] ")) {
            throw new ConversionException("Stopped before writing anything, because of " + events(count) + " without an outcome. "
                    + "To convert without them, answer y when the tool asks, or add " + Options.DISCARD_EVENTS_WITHOUT_OUTCOME + ".");
        }
        out.println("Leaving out " + events(count) + " without an outcome.");
        return Map.of(EVENT, "OUTCOME IS NOT NULL");
    }

    private static String events(long count) {
        return String.format("%,d event%s", count, count == 1 ? "" : "s");
    }

    /**
     * Asks a yes or no question; no answer, or no one to ask, is a no.
     */
    private boolean confirmed(String question) {
        if (answers == null) {
            return false;
        }
        out.print(question);
        out.flush();
        try {
            String answer = answers.readLine();
            return answer != null && (answer.trim().equalsIgnoreCase("y") || answer.trim().equalsIgnoreCase("yes"));
        } catch (IOException e) {
            return false;
        }
    }

    private Layout createTables(DerbySource derby, Map<String, DerbyTable> derbyTables, H2Target h2)
            throws SQLException, MigrationException, ConversionException {
        Connection connection = h2.connection();

        // The engine's tables, from its own script, minus the rows a new server starts with
        // (the admin user, default settings). SCHEMA_INFO keeps its row; the version is set below.
        EngineScript.run(EngineScript.DATABASE, connection);
        if (derbyTables.containsKey(STARTUP_LOCK)) {
            EngineScript.run(EngineScript.STARTUP_LOCK_TABLE, connection);
        }
        connection.setAutoCommit(false);
        List<String> serverTables = h2.tableNames();
        List<String> deleteOrder = new ArrayList<>(parentsFirst(serverTables, h2));
        Collections.reverse(deleteOrder);
        for (String table : deleteOrder) {
            if (!table.equals(SCHEMA_INFO)) {
                h2.execute("DELETE FROM " + Sql.quote(table));
            }
        }
        // The engine writes its own version over the script's when it creates a database
        // (ServerMigrator.updateVersion), so the two can't drift apart; neither can the tool's.
        try (PreparedStatement statement = connection.prepareStatement("UPDATE SCHEMA_INFO SET VERSION = ?")) {
            statement.setString(1, Version.getLatest().getSchemaVersion());
            if (statement.executeUpdate() != 1) {
                throw new ConversionException("The engine's H2 script left no single SCHEMA_INFO row to set the version in.");
            }
        }
        connection.commit();
        for (String table : serverTables) {
            if (!derbyTables.containsKey(table)) {
                throw new ConversionException("The Derby database has no " + table + " table, which every OIE "
                        + String.join(", ", SUPPORTED_VERSIONS) + " database has.");
            }
        }

        // Each channel's message tables, from Donkey's statements, with its custom metadata columns.
        ChannelTables channels = new ChannelTables("h2.xml");
        channels.createChannelsTable(connection);
        Map<String, String> messageSequences = new LinkedHashMap<>();
        if (derbyTables.containsKey(ChannelTables.CHANNELS_TABLE)) {
            for (long id : derby.longs("SELECT LOCAL_CHANNEL_ID FROM " + derby.qualified(ChannelTables.CHANNELS_TABLE)
                    + " ORDER BY LOCAL_CHANNEL_ID")) {
                channels.createChannel(connection, id);
                DerbyTable customMetaData = derbyTables.get("D_MCM" + id);
                if (customMetaData != null) {
                    for (DerbyTable.Column column : customMetaData.columns()) {
                        if (!BASE_METADATA_COLUMNS.contains(column.name())) {
                            channels.addCustomMetaDataColumn(connection, id, column.name(),
                                    ChannelTables.customMetaDataType(id, column));
                        }
                    }
                }
                messageSequences.put("D_M" + id, "D_MSQ" + id);
            }
        }
        Set<String> engineTables = new HashSet<>(h2.tableNames());

        // Everything else in the schema: plugin tables, and any table a user made.
        Set<String> sequenceTables = new HashSet<>(messageSequences.values());
        List<String> genericTables = new ArrayList<>();
        for (DerbyTable table : derbyTables.values()) {
            if (!engineTables.contains(table.name()) && !sequenceTables.contains(table.name())) {
                genericTables.add(table.name());
            }
        }
        for (String name : genericTables) {
            executeForTable(h2, name, GenericTables.createTable(derbyTables.get(name)));
        }

        // Copy every table Derby has, except SCHEMA_INFO, and only if both sides have the same columns.
        List<String> toCopy = new ArrayList<>();
        for (String table : h2.tableNames()) {
            if (!table.equals(SCHEMA_INFO) && derbyTables.containsKey(table)) {
                refuseColumnDifferences(derbyTables.get(table), h2.columnTypes(table).keySet());
                toCopy.add(table);
            }
        }
        return new Layout(parentsFirst(toCopy, h2), genericTables, messageSequences);
    }

    /**
     * Runs a statement built from Derby's catalog, naming the table if H2 refuses it.
     */
    private static void executeForTable(H2Target h2, String table, String sql) throws ConversionException {
        try {
            h2.execute(sql);
        } catch (SQLException e) {
            throw new ConversionException("H2 refused a statement for table " + table + ", built from Derby's definition: "
                    + e.getMessage(), e);
        }
    }

    /**
     * Stops before anything is created if a table has something the tool can't carry over: a column
     * type H2 can't store from JDBC (Derby's XML, user-defined types), a column Derby computes, or a
     * foreign key into another schema.
     */
    private static void refuseWhatCantBeCopied(Map<String, DerbyTable> derbyTables) throws ConversionException {
        for (DerbyTable table : derbyTables.values()) {
            for (DerbyTable.Column column : table.columns()) {
                GenericTables.type(table, column);
                if (column.defaultValue() != null && column.defaultValue().trim().toUpperCase(Locale.ROOT).startsWith("GENERATED")) {
                    throw new ConversionException("Column " + column.name() + " of table " + table.name()
                            + " is computed by Derby (" + column.defaultValue() + "), which the tool can't copy to H2.");
                }
            }
            for (DerbyTable.ForeignKey key : table.foreignKeys()) {
                if (!derbyTables.containsKey(key.referencedTable())) {
                    throw new ConversionException("Table " + table.name() + " has a foreign key to " + key.referencedTable()
                            + ", which is outside the engine's schema. The tool copies only that schema.");
                }
            }
        }
    }

    private static void refuseColumnDifferences(DerbyTable table, Set<String> h2Columns) throws ConversionException {
        Set<String> derbyOnly = new TreeSet<>(table.columnNames());
        derbyOnly.removeAll(h2Columns);
        Set<String> h2Only = new TreeSet<>(h2Columns);
        h2Only.removeAll(table.columnNames());
        if (!derbyOnly.isEmpty() || !h2Only.isEmpty()) {
            throw new ConversionException("Table " + table.name() + " differs between the Derby database and the engine's "
                    + "H2 definition: only in Derby " + derbyOnly + ", only in H2 " + h2Only + ".");
        }
    }

    /**
     * Orders tables so that each comes after the tables its foreign keys point at, which lets H2
     * check the keys as the rows go in.
     */
    private static List<String> parentsFirst(List<String> tables, H2Target h2) throws SQLException {
        Map<String, Set<String>> parents = new LinkedHashMap<>();
        for (String table : tables) {
            parents.put(table, new LinkedHashSet<>(h2.referencedTables(table)));
        }
        return TableOrder.parentsFirst(parents);
    }

    private void copyRows(DerbySource derby, Map<String, DerbyTable> derbyTables, H2Target h2, Layout layout,
            Map<String, String> rowsToCopy) throws SQLException, ConversionException {
        RowCopier copier = new RowCopier(derby, h2.connection(), options.timeZone());
        long total = 0;
        for (String table : layout.copyOrder()) {
            long rows = copier.copy(derbyTables.get(table), h2.columnTypes(table), rowsToCopy.get(table));
            total += rows;
            out.println(String.format("  %-40s %,15d rows", table, rows));
        }
        out.println(String.format("Copied %,d rows from %d tables.", total, layout.copyOrder().size()));
    }

    /**
     * Indexes and foreign keys for the tables made from Derby's catalog, now that the rows are in.
     */
    private static void finishGenericTables(H2Target h2, Map<String, DerbyTable> derbyTables, Layout layout)
            throws ConversionException {
        for (String name : layout.genericTables()) {
            for (String statement : GenericTables.createIndexes(derbyTables.get(name))) {
                executeForTable(h2, name, statement);
            }
        }
        for (String name : layout.genericTables()) {
            for (String statement : GenericTables.addForeignKeys(derbyTables.get(name))) {
                executeForTable(h2, name, statement);
            }
        }
    }

    /**
     * Reopens the closed H2 database and checks every copied table's row count against Derby, and
     * every id counter against the value it was set to.
     */
    private void verify(DerbySource derby, Path work, List<String> tables, List<IdCounters.Counter> counters,
            Map<String, String> rowsToCopy) throws SQLException, ConversionException {
        List<String> problems;
        try (H2Target h2 = H2Target.open(work, options.toUser(), options.toPassword())) {
            problems = differences(derby, h2, tables, counters, rowsToCopy);
            h2.shutdown();
        }
        if (!problems.isEmpty()) {
            throw new ConversionException("After reopening, the H2 database does not match the Derby database: "
                    + String.join("; ", problems) + ".");
        }
        out.println("Checked after reopening: every table has the same number of rows as in Derby"
                + (rowsToCopy.isEmpty() ? "." : ", apart from the rows left out."));
    }

    /**
     * Each table whose row count in H2 differs from the number of Derby rows it was to get, and each
     * id counter that doesn't hand out the value it was set to.
     *
     * @param rowsToCopy the rows each table was to get, as a condition, for the tables not copied whole
     */
    static List<String> differences(DerbySource derby, H2Target h2, List<String> tables, List<IdCounters.Counter> counters,
            Map<String, String> rowsToCopy) throws SQLException {
        List<String> problems = new ArrayList<>();
        for (String table : tables) {
            long derbyRows = derby.count(table, rowsToCopy.get(table));
            long h2Rows = h2.count(table);
            if (derbyRows != h2Rows) {
                problems.add(table + " has " + derbyRows + " rows in Derby and " + h2Rows + " in H2");
            }
        }
        problems.addAll(IdCounters.mismatches(h2, counters));
        return problems;
    }

    /**
     * A plain move, which refuses an existing target: a move that replaces would overwrite a database
     * created while the tool ran.
     */
    private static void move(Path from, Path to) throws ConversionException {
        try {
            Files.move(from, to);
        } catch (FileAlreadyExistsException e) {
            throw new ConversionException(to + " appeared while the tool ran, so the converted database was left at "
                    + from + ". Move " + to + " aside, then rename " + from.getFileName() + " to " + to.getFileName() + ".", e);
        } catch (IOException e) {
            throw new ConversionException("The H2 database was built at " + from + " but could not be renamed to " + to
                    + ": " + e.getMessage(), e);
        }
    }
}
