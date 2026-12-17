// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine

package org.openintegrationengine.tools.derbytoh2;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Moves every id counter in the new database past the copied rows. H2 does not advance a sequence
 * or an identity column when rows are inserted with explicit ids, so without this the first new
 * event, user or message would reuse an id.
 *
 * Each counter restarts at whichever is larger: the value Derby would have handed out next, or one
 * more than the largest copied id. Derby's value can be ahead after deletes or a crash, and taking
 * it keeps ids from ever being reused, as on Derby.
 */
final class IdCounters {

    /**
     * A counter and the value it was set to, so the verification after reopening can check it.
     */
    record Counter(String table, String column, String sequence, long next) {}

    private IdCounters() {}

    /**
     * @param derbyTables the Derby catalog, for the next identity values
     * @param messageSequences each channel's Derby sequence table name and its H2 sequence name
     *        (both D_MSQ&lt;n&gt;), keyed by the channel's message table (D_M&lt;n&gt;)
     */
    static List<Counter> restart(H2Target h2, DerbySource derby, Map<String, DerbyTable> derbyTables,
            Map<String, String> messageSequences) throws SQLException {
        List<Counter> counters = new ArrayList<>();

        // The engine's own tables draw ids from named sequences (EVENT.ID from EVENT_SEQUENCE, ...).
        for (Map.Entry<String, Map<String, String>> table : h2.sequenceDefaults().entrySet()) {
            for (Map.Entry<String, String> column : table.getValue().entrySet()) {
                long next = Math.max(derbyNext(derbyTables, table.getKey(), column.getKey()),
                        h2.max(table.getKey(), column.getKey()) + 1);
                h2.execute("ALTER SEQUENCE " + Sql.quote(column.getValue()) + " RESTART WITH " + next);
                counters.add(new Counter(table.getKey(), column.getKey(), column.getValue(), next));
            }
        }

        // Tables created from Derby's catalog keep identity columns.
        for (Map.Entry<String, List<String>> table : h2.identityColumns().entrySet()) {
            for (String column : table.getValue()) {
                long next = Math.max(derbyNext(derbyTables, table.getKey(), column), h2.max(table.getKey(), column) + 1);
                h2.execute("ALTER TABLE " + Sql.quote(table.getKey()) + " ALTER COLUMN " + Sql.quote(column)
                        + " RESTART WITH " + next);
                counters.add(new Counter(table.getKey(), column, null, next));
            }
        }

        // Derby keeps each channel's next message id in a one-row table; H2 has a sequence.
        for (Map.Entry<String, String> channel : messageSequences.entrySet()) {
            String sequence = channel.getValue();
            long next = Math.max(derbyTables.containsKey(sequence) ? derby.nextMessageId(sequence) : 1,
                    h2.max(channel.getKey(), "ID") + 1);
            h2.execute("ALTER SEQUENCE " + Sql.quote(sequence) + " RESTART WITH " + next);
            counters.add(new Counter(channel.getKey(), "ID", sequence, next));
        }
        return counters;
    }

    private static long derbyNext(Map<String, DerbyTable> derbyTables, String table, String column) {
        DerbyTable derbyTable = derbyTables.get(table);
        DerbyTable.Column derbyColumn = derbyTable == null ? null : derbyTable.column(column);
        return derbyColumn != null && derbyColumn.isIdentity() ? derbyColumn.nextIdentityValue() : 1;
    }

    /**
     * Reads each counter back from a reopened database and returns the ones that don't hand out
     * the value they were set to.
     */
    static List<String> mismatches(H2Target h2, List<Counter> counters) throws SQLException {
        List<String> mismatches = new ArrayList<>();
        for (Counter counter : counters) {
            long actual = counter.sequence() != null ? h2.sequenceNextValue(counter.sequence())
                    : h2.identityNextValue(counter.table(), counter.column());
            if (actual != counter.next()) {
                mismatches.add((counter.sequence() != null ? "sequence " + counter.sequence()
                        : counter.table() + "." + counter.column()) + " starts at " + actual + ", expected " + counter.next());
            }
        }
        return mismatches;
    }
}
