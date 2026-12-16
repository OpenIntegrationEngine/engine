// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine

package org.openintegrationengine.tools.derbytoh2;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Time;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Copies one table's rows from Derby to H2, a row at a time from a forward-only cursor, with a
 * conversion chosen per column from the Derby type and the H2 type.
 */
final class RowCopier {

    /** Rows per commit for a table without large values, sent to H2 in batches of this size. */
    static final int BATCH_ROWS = 1000;
    /** Rows per commit, at most, for a table with CLOB or BLOB columns, whose rows are sent one at a time. */
    static final int LOB_COMMIT_ROWS = 100;
    /**
     * Bytes of CLOB and BLOB values per commit, at most. H2 keeps a transaction's values in memory until
     * it commits, so a table of large attachments commits after each one.
     */
    static final long LOB_COMMIT_BYTES = 32L * 1024 * 1024;

    /**
     * Copies one column of the current row and returns the size of the value in bytes if it is a
     * CLOB or BLOB, otherwise 0.
     */
    @FunctionalInterface
    private interface ValueCopier {
        long copy(ResultSet from, int fromIndex, PreparedStatement to, int toIndex) throws SQLException;
    }

    private final DerbySource derby;
    private final Connection h2;
    private final ZoneId zone;

    RowCopier(DerbySource derby, Connection h2, ZoneId zone) {
        this.derby = derby;
        this.h2 = h2;
        this.zone = zone;
    }

    /**
     * @param h2Types the H2 table's columns with their java.sql.Types codes; the names match the
     *        Derby table's
     * @param condition which rows to copy, or null for all of them
     * @return the number of rows copied
     */
    long copy(DerbyTable table, Map<String, Integer> h2Types, String condition) throws SQLException, ConversionException {
        List<String> columns = table.columnNames();
        List<ValueCopier> copiers = new ArrayList<>();
        boolean hasLobs = false;
        for (DerbyTable.Column column : table.columns()) {
            copiers.add(copier(table, column, h2Types.get(column.name())));
            hasLobs |= column.jdbcType() == Types.CLOB || column.jdbcType() == Types.BLOB;
        }

        String select = "SELECT " + Sql.quoteAll(columns) + " FROM " + derby.qualified(table.name())
                + (condition == null ? "" : " WHERE " + condition);
        String insert = "INSERT INTO " + Sql.quote(table.name()) + " (" + Sql.quoteAll(columns) + ") VALUES ("
                + String.join(", ", Collections.nCopies(columns.size(), "?")) + ")";
        long written = 0;
        try (Statement query = derby.connection().createStatement(ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY);
                ResultSet rs = query.executeQuery(select);
                PreparedStatement statement = h2.prepareStatement(insert)) {
            int pendingRows = 0;
            long pendingBytes = 0;
            while (rs.next()) {
                for (int i = 0; i < copiers.size(); i++) {
                    pendingBytes += copiers.get(i).copy(rs, i + 1, statement, i + 1);
                }
                pendingRows++;
                if (hasLobs) {
                    // A Derby CLOB or BLOB can be read only until the cursor moves, so the row goes to
                    // H2 before the next one is read, which also keeps one large value in memory at a time.
                    statement.executeUpdate();
                    written++;
                    if (pendingRows == LOB_COMMIT_ROWS || pendingBytes >= LOB_COMMIT_BYTES) {
                        h2.commit();
                        pendingRows = 0;
                        pendingBytes = 0;
                    }
                } else {
                    statement.addBatch();
                    if (pendingRows == BATCH_ROWS) {
                        statement.executeBatch();
                        written += pendingRows;
                        h2.commit();
                        pendingRows = 0;
                    }
                }
            }
            if (!hasLobs && pendingRows > 0) {
                statement.executeBatch();
                written += pendingRows;
            }
            h2.commit();
        } catch (SQLException e) {
            try {
                h2.rollback();
            } catch (SQLException rollbackFailure) {
                // H2 closes the database after some failures, running out of memory among them; the
                // original failure is the one to report.
            }
            throw new ConversionException("Copying table " + table.name() + " failed after writing " + written + " of its rows: "
                    + e.getMessage() + (outOfMemory(e) ? DerbyToH2.MORE_MEMORY : ""), e);
        }
        return written;
    }

    /**
     * H2 reports running out of memory as an SQLException whose cause, or message, is the error.
     */
    static boolean outOfMemory(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause()) {
            if (t instanceof OutOfMemoryError || String.valueOf(t.getMessage()).contains("OutOfMemoryError")) {
                return true;
            }
        }
        return false;
    }

    private ValueCopier copier(DerbyTable table, DerbyTable.Column column, int h2Type) throws ConversionException {
        int derbyType = column.jdbcType();

        // Derby stored PERSON.LOGGED_IN as SMALLINT; the H2 schema has BOOLEAN.
        if (h2Type == Types.BOOLEAN && derbyType != Types.BOOLEAN) {
            return (from, i, to, j) -> {
                long value = from.getLong(i);
                if (from.wasNull()) {
                    to.setNull(j, Types.BOOLEAN);
                } else {
                    to.setBoolean(j, value != 0);
                }
                return 0;
            };
        }

        return switch (derbyType) {
            // Derby keeps the wall-clock time the old engine wrote in its Java time zone; reading it
            // in that zone gives the instant the engine meant, which H2 stores with its offset.
            case Types.TIMESTAMP -> h2Type == Types.TIMESTAMP_WITH_TIMEZONE ? (from, i, to, j) -> {
                Timestamp value = from.getTimestamp(i);
                to.setObject(j, value == null ? null : OffsetDateTime.ofInstant(value.toInstant(), zone),
                        Types.TIMESTAMP_WITH_TIMEZONE);
                return 0;
            } : (from, i, to, j) -> {
                Timestamp value = from.getTimestamp(i);
                to.setObject(j, value == null ? null : value.toLocalDateTime(), Types.TIMESTAMP);
                return 0;
            };
            case Types.DATE -> (from, i, to, j) -> {
                Date value = from.getDate(i);
                to.setObject(j, value == null ? null : value.toLocalDate(), Types.DATE);
                return 0;
            };
            case Types.TIME -> (from, i, to, j) -> {
                Time value = from.getTime(i);
                to.setObject(j, value == null ? null : value.toLocalTime(), Types.TIME);
                return 0;
            };
            // CLOB text goes across as a String, as the engine writes it: H2 turns a lone surrogate
            // into '?' when text arrives through setCharacterStream or lands in a CLOB column, and
            // keeps it through setString into TEXT, the type every engine and copied table uses here.
            case Types.CLOB -> (from, i, to, j) -> {
                String value = from.getString(i);
                to.setString(j, value);
                return value == null ? 0 : 2L * value.length();
            };
            // BLOB bytes go across whole, as the engine writes attachments; H2 holds a BYTEA value in
            // memory either way.
            case Types.BLOB -> (from, i, to, j) -> {
                byte[] value = from.getBytes(i);
                to.setBytes(j, value);
                return value == null ? 0 : value.length;
            };
            case Types.CHAR, Types.VARCHAR, Types.LONGVARCHAR -> (from, i, to, j) -> {
                to.setString(j, from.getString(i));
                return 0;
            };
            case Types.BINARY, Types.VARBINARY, Types.LONGVARBINARY -> (from, i, to, j) -> {
                to.setBytes(j, from.getBytes(i));
                return 0;
            };
            case Types.DECIMAL, Types.NUMERIC -> (from, i, to, j) -> {
                BigDecimal value = from.getBigDecimal(i);
                to.setBigDecimal(j, value);
                return 0;
            };
            case Types.SMALLINT, Types.INTEGER, Types.BIGINT, Types.REAL, Types.DOUBLE, Types.FLOAT, Types.BOOLEAN ->
                (from, i, to, j) -> {
                    Object value = from.getObject(i);
                    if (value == null) {
                        to.setNull(j, h2Type);
                    } else {
                        to.setObject(j, value);
                    }
                    return 0;
                };
            default -> throw GenericTables.unsupported(table, column);
        };
    }
}
