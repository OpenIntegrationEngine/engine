// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine

package org.openintegrationengine.tools.derbytoh2;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Map;

/**
 * Builds an embedded Derby database the way an OIE 4.7.0 server did: the server tables from
 * derby-database.sql and each channel's tables from Donkey's statements. Both files are frozen
 * copies of the 4.7.0 Derby dialect (src/test/resources/derby-4.7.0), which the engine no longer
 * carries; the Derby schema did not change from 4.5.2 to 4.7.0.
 */
final class DerbyFixture implements AutoCloseable {

    final Path folder;
    final Connection connection;
    private final ChannelTables channels;

    private DerbyFixture(Path folder, Connection connection, ChannelTables channels) {
        this.folder = folder;
        this.connection = connection;
        this.channels = channels;
    }

    static DerbyFixture create(Path folder) throws Exception {
        return create(folder, null);
    }

    /**
     * @param user the Derby user that creates the tables, which names their schema; null for APP
     */
    static DerbyFixture create(Path folder, String user) throws Exception {
        Connection connection = DriverManager.getConnection("jdbc:derby:" + Sql.urlPath(folder) + ";create=true"
                + (user == null ? "" : ";user=" + user));
        EngineScript.run("/derby-4.7.0/derby-database.sql", connection);
        connection.setAutoCommit(false);
        ChannelTables channels = new ChannelTables("derby-4.7.0/derby.xml");
        channels.createChannelsTable(connection);
        return new DerbyFixture(folder, connection, channels);
    }

    /**
     * Adds a channel the way Donkey does on first deploy, with custom metadata columns given as
     * name to type (String, Number, Boolean or Timestamp).
     */
    void addChannel(long localChannelId, String channelId, Map<String, String> customMetaData) throws SQLException {
        execute("INSERT INTO D_CHANNELS (LOCAL_CHANNEL_ID, CHANNEL_ID) VALUES (?, ?)", localChannelId, channelId);
        channels.createChannel(connection, localChannelId);
        for (Map.Entry<String, String> column : customMetaData.entrySet()) {
            channels.addCustomMetaDataColumn(connection, localChannelId, column.getKey(), column.getValue());
        }
    }

    void execute(String sql, Object... values) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) {
                if (values[i] == null) {
                    statement.setNull(i + 1, statement.getParameterMetaData().getParameterType(i + 1));
                } else {
                    statement.setObject(i + 1, values[i]);
                }
            }
            statement.execute();
        }
        connection.commit();
    }

    @Override
    public void close() throws SQLException {
        connection.close();
        try {
            DriverManager.getConnection("jdbc:derby:" + Sql.urlPath(folder) + ";shutdown=true");
        } catch (SQLException e) {
            if (!"08006".equals(e.getSQLState())) {
                throw e;
            }
        }
    }
}
