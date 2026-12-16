// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine

package org.openintegrationengine.tools.derbytoh2;

import java.util.List;

/**
 * A Derby table as its catalog describes it: what the tool needs to copy its rows and, for a table
 * that isn't the engine's own, to create it in H2.
 */
record DerbyTable(String name, List<Column> columns, Key primaryKey, List<Key> uniqueConstraints,
        List<Index> indexes, List<ForeignKey> foreignKeys) {

    /**
     * @param jdbcType a java.sql.Types code
     * @param defaultValue Derby's default expression, or null
     * @param nextIdentityValue for an identity column, the next value Derby would have generated
     *        (SYSCOLUMNS.AUTOINCREMENTVALUE), otherwise null
     */
    record Column(String name, int jdbcType, String typeName, int size, int scale, boolean nullable,
            String defaultValue, Long nextIdentityValue) {

        boolean isIdentity() {
            return nextIdentityValue != null;
        }
    }

    record Key(String name, List<String> columns) {}

    /**
     * @param descending for each column, whether Derby sorts it descending
     */
    record Index(String name, boolean unique, List<String> columns, List<Boolean> descending) {}

    /**
     * @param deleteRule a java.sql.DatabaseMetaData importedKey* code
     * @param updateRule a java.sql.DatabaseMetaData importedKey* code
     */
    record ForeignKey(String name, List<String> columns, String referencedTable, List<String> referencedColumns,
            int deleteRule, int updateRule) {}

    Column column(String columnName) {
        return columns.stream().filter(c -> c.name().equals(columnName)).findFirst().orElse(null);
    }

    List<String> columnNames() {
        return columns.stream().map(Column::name).toList();
    }
}
