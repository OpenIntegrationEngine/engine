// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine

package org.openintegrationengine.tools.derbytoh2;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;

/**
 * Every row of a table, each value turned into text that means the same in Derby and H2, sorted.
 * Two tables with equal contents give equal lists whatever order the rows come back in.
 *
 * Dates become instants (a Derby TIMESTAMP read in the JVM's zone, an H2 TIMESTAMP WITH TIME ZONE
 * by its offset), booleans and small integers become numbers (Derby kept PERSON.LOGGED_IN as
 * SMALLINT), large values become their length and a hash.
 */
final class TableContents {

    private TableContents() {}

    static List<String> rows(Connection connection, String qualifiedTable, List<String> columns) throws SQLException {
        List<String> rows = new ArrayList<>();
        try (Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery("SELECT " + Sql.quoteAll(columns) + " FROM " + qualifiedTable)) {
            while (rs.next()) {
                List<String> values = new ArrayList<>();
                for (int i = 1; i <= columns.size(); i++) {
                    values.add(normalize(rs.getObject(i)));
                }
                rows.add(String.join(" | ", values));
            }
        }
        Collections.sort(rows);
        return rows;
    }

    static String normalize(Object value) throws SQLException {
        if (value == null) {
            return "null";
        }
        if (value instanceof Clob clob) {
            return text(clob.getSubString(1, (int) clob.length()));
        }
        if (value instanceof Blob blob) {
            return bytes(blob.getBytes(1, (int) blob.length()));
        }
        if (value instanceof byte[] array) {
            return bytes(array);
        }
        if (value instanceof Timestamp timestamp) {
            return timestamp.toInstant().toString();
        }
        if (value instanceof OffsetDateTime dateTime) {
            return dateTime.toInstant().toString();
        }
        if (value instanceof LocalDateTime dateTime) {
            return dateTime.atZone(ZoneId.systemDefault()).toInstant().toString();
        }
        if (value instanceof Boolean bool) {
            return bool ? "1" : "0";
        }
        if (value instanceof BigDecimal decimal) {
            return decimal.toPlainString();
        }
        if (value instanceof Double || value instanceof Float) {
            return Double.toString(((Number) value).doubleValue());
        }
        if (value instanceof Number number) {
            return Long.toString(number.longValue());
        }
        if (value instanceof java.sql.Date date) {
            return date.toLocalDate().toString();
        }
        if (value instanceof java.sql.Time time) {
            return time.toLocalTime().toString();
        }
        if (value instanceof String string) {
            return text(string);
        }
        return value.getClass().getSimpleName() + ":" + value;
    }

    private static String text(String value) {
        if (value.length() <= 200) {
            // Escapes keep control characters and lone surrogates visible in a failure message.
            StringBuilder escaped = new StringBuilder("'");
            value.chars().forEach(c -> escaped.append(c < 0x20 || Character.isSurrogate((char) c)
                    ? String.format("\\u%04X", c) : String.valueOf((char) c)));
            return escaped.append('\'').toString();
        }
        // The raw UTF-16 code units: an encoder would replace a lone surrogate before hashing.
        ByteBuffer units = ByteBuffer.allocate(value.length() * 2);
        value.chars().forEach(c -> units.putChar((char) c));
        return "text of " + value.length() + " chars, sha256 " + sha256(units.array());
    }

    private static String bytes(byte[] value) {
        return value.length <= 64 ? "0x" + HexFormat.of().formatHex(value)
                : "binary of " + value.length + " bytes, sha256 " + sha256(value);
    }

    private static String sha256(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
