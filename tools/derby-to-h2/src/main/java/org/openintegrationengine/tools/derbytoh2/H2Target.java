// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine

package org.openintegrationengine.tools.derbytoh2;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The new H2 database. It is opened with the settings the shipped database.url stores in the
 * database file, so the file holds what an engine-created one would.
 */
final class H2Target implements AutoCloseable {

    /**
     * Settings in the shipped database.url that H2 keeps in the database file. The test
     * ShippedSettingsTest fails if conf/mirth.properties and this list disagree.
     */
    static final Map<String, String> STORED_SETTINGS = Map.of("WRITE_DELAY", "0");

    private final Connection connection;

    private H2Target(Connection connection) {
        this.connection = connection;
    }

    /**
     * The file H2 keeps a database in.
     */
    static Path dataFile(Path database) {
        return database.resolveSibling(database.getFileName() + ".mv.db");
    }

    /**
     * The file H2 writes errors to, beside the database file, when it has any.
     */
    static Path traceFile(Path database) {
        return database.resolveSibling(database.getFileName() + ".trace.db");
    }

    static H2Target create(Path database, String user, String password) throws SQLException {
        return connect(database, user, password, "");
    }

    static H2Target open(Path database, String user, String password) throws SQLException {
        return connect(database, user, password, ";IFEXISTS=TRUE");
    }

    /**
     * Whether an existing database has no tables but the startup lock table, which is all a server
     * leaves when it connects and then refuses to set up a schema beside a Derby database. Opened
     * read-only; anything that can't be opened that way counts as holding data.
     */
    static boolean holdsNoData(Path database, String user, String password) {
        try (Connection connection = DriverManager.getConnection("jdbc:h2:file:" + Sql.urlPath(database)
                + ";IFEXISTS=TRUE;ACCESS_MODE_DATA=r", user, password);
                Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES "
                        + "WHERE TABLE_SCHEMA = 'PUBLIC' AND TABLE_NAME <> 'STARTUP_LOCK'")) {
            rs.next();
            return rs.getLong(1) == 0;
        } catch (SQLException e) {
            return false;
        }
    }

    private static H2Target connect(Path database, String user, String password, String extra) throws SQLException {
        String settings = STORED_SETTINGS.entrySet().stream().map(e -> ";" + e.getKey() + "=" + e.getValue())
                .collect(Collectors.joining());
        Connection connection = DriverManager.getConnection("jdbc:h2:file:" + Sql.urlPath(database) + settings + extra,
                user, password);
        connection.setAutoCommit(false);
        return new H2Target(connection);
    }

    Connection connection() {
        return connection;
    }

    void execute(String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
        connection.commit();
    }

    List<String> tableNames() throws SQLException {
        List<String> names = new ArrayList<>();
        try (Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery("SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES "
                        + "WHERE TABLE_SCHEMA = 'PUBLIC' AND TABLE_TYPE = 'BASE TABLE' ORDER BY TABLE_NAME")) {
            while (rs.next()) {
                names.add(rs.getString(1));
            }
        }
        return names;
    }

    /**
     * A table's columns in order, with their java.sql.Types codes.
     */
    Map<String, Integer> columnTypes(String table) throws SQLException {
        Map<String, Integer> columns = new LinkedHashMap<>();
        try (ResultSet rs = connection.getMetaData().getColumns(null, "PUBLIC", table, null)) {
            while (rs.next()) {
                // The table name is a search pattern whose _ matches any character: keep only the exact table.
                if (!table.equals(rs.getString("TABLE_NAME"))) {
                    continue;
                }
                columns.put(rs.getString("COLUMN_NAME"), rs.getInt("DATA_TYPE"));
            }
        }
        return columns;
    }

    /**
     * The tables a table's foreign keys point at.
     */
    Set<String> referencedTables(String table) throws SQLException {
        DatabaseMetaData metaData = connection.getMetaData();
        try (ResultSet rs = metaData.getImportedKeys(null, "PUBLIC", table)) {
            Set<String> referenced = new HashSet<>();
            while (rs.next()) {
                referenced.add(rs.getString("PKTABLE_NAME"));
            }
            return referenced;
        }
    }

    long count(String table) throws SQLException {
        return singleLong("SELECT COUNT(*) FROM " + Sql.quote(table));
    }

    /**
     * The largest value in a column, or 0 when the table is empty.
     */
    long max(String table, String column) throws SQLException {
        return singleLong("SELECT COALESCE(MAX(" + Sql.quote(column) + "), 0) FROM " + Sql.quote(table));
    }

    private long singleLong(String sql) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    /**
     * Each column whose default draws from a named sequence, as {table: {column: sequence}}. The
     * engine's own tables take their ids this way (EVENT.ID from EVENT_SEQUENCE, for example).
     */
    Map<String, Map<String, String>> sequenceDefaults() throws SQLException {
        Map<String, Map<String, String>> defaults = new LinkedHashMap<>();
        try (Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery("SELECT TABLE_NAME, COLUMN_NAME, COLUMN_DEFAULT "
                        + "FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = 'PUBLIC' AND COLUMN_DEFAULT IS NOT NULL")) {
            while (rs.next()) {
                String sequence = SequenceDefault.sequenceName(rs.getString(3));
                if (sequence != null) {
                    defaults.computeIfAbsent(rs.getString(1), t -> new LinkedHashMap<>()).put(rs.getString(2), sequence);
                }
            }
        }
        return defaults;
    }

    /**
     * Identity columns, as {table: [column]}.
     */
    Map<String, List<String>> identityColumns() throws SQLException {
        Map<String, List<String>> identities = new LinkedHashMap<>();
        try (Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery("SELECT TABLE_NAME, COLUMN_NAME FROM INFORMATION_SCHEMA.COLUMNS "
                        + "WHERE TABLE_SCHEMA = 'PUBLIC' AND IS_IDENTITY = 'YES'")) {
            while (rs.next()) {
                identities.computeIfAbsent(rs.getString(1), t -> new ArrayList<>()).add(rs.getString(2));
            }
        }
        return identities;
    }

    /**
     * The value a sequence hands out next.
     */
    long sequenceNextValue(String sequence) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT BASE_VALUE FROM INFORMATION_SCHEMA.SEQUENCES WHERE SEQUENCE_SCHEMA = 'PUBLIC' AND SEQUENCE_NAME = ?")) {
            statement.setString(1, sequence);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? rs.getLong(1) : -1;
            }
        }
    }

    /**
     * The value an identity column hands out next.
     */
    long identityNextValue(String table, String column) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT IDENTITY_BASE FROM INFORMATION_SCHEMA.COLUMNS "
                + "WHERE TABLE_SCHEMA = 'PUBLIC' AND TABLE_NAME = ? AND COLUMN_NAME = ?")) {
            statement.setString(1, table);
            statement.setString(2, column);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? rs.getLong(1) : -1;
            }
        }
    }

    /**
     * Closes the database. SHUTDOWN, rather than closing the last connection, makes the database
     * close now, whatever DB_CLOSE_DELAY says.
     */
    void shutdown() throws SQLException {
        connection.commit();
        try (Statement statement = connection.createStatement()) {
            statement.execute("SHUTDOWN");
        }
    }

    @Override
    public void close() {
        try {
            if (!connection.isClosed()) {
                connection.close();
            }
        } catch (SQLException e) {
            // The connection is unusable either way; any real failure was reported before this.
        }
    }
}
