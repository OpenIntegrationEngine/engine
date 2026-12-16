// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine

package org.openintegrationengine.tools.derbytoh2;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.Map;

import com.mirth.connect.donkey.server.data.jdbc.XmlQuerySource;

/**
 * Creates a channel's message tables with the statements in donkey-server.jar, loaded the way
 * Donkey loads them (default.xml, then the database's own file), in the order
 * JdbcDao.createChannel uses.
 */
final class ChannelTables {

    static final String CHANNELS_TABLE = "D_CHANNELS";

    private static final String[] CREATE_QUERIES = { "createMessageTable", "createConnectorMessageTable",
            "createMessageContentTable", "createMessageCustomMetaDataTable", "createMessageAttachmentTable",
            "createMessageStatisticsTable", "createMessageSequence" };

    private final XmlQuerySource queries = new XmlQuerySource();

    /**
     * @param databaseFile the database's statement file, h2.xml for the engine's H2 tables
     */
    ChannelTables(String databaseFile) throws ConversionException {
        try {
            queries.load("default.xml");
            queries.load(databaseFile);
        } catch (XmlQuerySource.XmlQuerySourceException e) {
            throw new ConversionException("Could not read the engine's channel table definitions: " + e.getMessage(), e);
        }
    }

    void createChannelsTable(Connection connection) throws SQLException {
        createTable(connection, "createChannelsTable", Map.of());
    }

    void createChannel(Connection connection, long localChannelId) throws SQLException {
        Map<String, Object> values = Map.of("localChannelId", localChannelId);
        for (String query : CREATE_QUERIES) {
            createTable(connection, query, values);
        }
        // Only a database that keeps message ids in a table (Derby) has this; H2 uses a sequence.
        if (queries.queryExists("initMessageSequence")) {
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate(queries.getQuery("initMessageSequence", values));
            }
            connection.commit();
        }
    }

    /**
     * Adds a custom metadata column the way the engine does when a channel deploys. The table is
     * still empty here, so the ALTER TABLE has no rows to lose if it is interrupted
     * (h2database/h2database#4477).
     */
    void addCustomMetaDataColumn(Connection connection, long localChannelId, String columnName, String type)
            throws SQLException {
        String query = "addMetaDataColumn" + type;
        Map<String, Object> values = Map.of("localChannelId", localChannelId, "columnName", columnName);
        try (Statement statement = connection.createStatement()) {
            statement.executeUpdate(queries.getQuery(query, values));
            if (queries.queryExists(query + "Index")) {
                statement.executeUpdate(queries.getQuery(query + "Index", values));
            }
        }
        connection.commit();
    }

    /**
     * The custom metadata type (String, Number, Boolean or Timestamp) behind a Derby column, from
     * the SQL type Derby's addMetaDataColumn statement gave it.
     */
    static String customMetaDataType(long localChannelId, DerbyTable.Column column) throws ConversionException {
        return switch (column.jdbcType()) {
            case Types.VARCHAR -> "String";
            case Types.DECIMAL, Types.NUMERIC -> "Number";
            case Types.BOOLEAN -> "Boolean";
            case Types.TIMESTAMP -> "Timestamp";
            default -> throw new ConversionException("Custom metadata column " + column.name() + " of channel table D_MCM"
                    + localChannelId + " has type " + column.typeName() + ", which the engine never creates.");
        };
    }

    /**
     * Mirrors JdbcDao.createTable: the statement, then an optional "Sequence" statement, then
     * "Index1", "Index2" and so on while they exist.
     */
    private void createTable(Connection connection, String query, Map<String, Object> values) throws SQLException {
        if (!queries.queryExists(query)) {
            return;
        }
        try (Statement statement = connection.createStatement()) {
            statement.executeUpdate(queries.getQuery(query, values));
            String sequenceQuery = queries.getQuery(query + "Sequence", values);
            if (sequenceQuery != null) {
                statement.executeUpdate(sequenceQuery);
            }
            int n = 1;
            for (String index = queries.getQuery(query + "Index" + n, values); index != null;
                    index = queries.getQuery(query + "Index" + (++n), values)) {
                statement.executeUpdate(index);
            }
        }
        connection.commit();
    }
}
