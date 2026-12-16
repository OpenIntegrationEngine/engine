// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine

package org.openintegrationengine.tools.derbytoh2;

import java.sql.Connection;

import com.mirth.connect.model.util.MigrationException;
import com.mirth.connect.server.migration.Migrator;

/**
 * Runs one of the engine's H2 scripts from mirth-dbconf.jar with the engine's own script runner,
 * the way a new server runs h2-database.sql, so the tables match a new installation's exactly.
 */
final class EngineScript extends Migrator {

    static final String DATABASE = "/h2/h2-database.sql";
    static final String STARTUP_LOCK_TABLE = "/h2/h2-create-startup-lock-table.sql";

    private final String script;

    private EngineScript(String script, Connection connection) {
        this.script = script;
        setConnection(connection);
        setDatabaseType("h2");
    }

    static void run(String script, Connection connection) throws MigrationException {
        new EngineScript(script, connection).migrate();
    }

    @Override
    public void migrate() throws MigrationException {
        executeScript(script);
    }

    @Override
    public void migrateSerializedData() {
        // Nothing to migrate: the script only creates tables.
    }
}
