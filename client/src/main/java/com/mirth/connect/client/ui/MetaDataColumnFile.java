// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine

package com.mirth.connect.client.ui;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.apache.commons.lang3.StringUtils;

import com.mirth.connect.donkey.model.channel.MetaDataColumn;
import com.mirth.connect.donkey.model.channel.MetaDataColumnType;
import com.mirth.connect.model.converters.ObjectXMLSerializer;

/**
 * Reads and writes the custom metadata columns of a channel as an XML file. A column name becomes a
 * database column name, so it is checked here: a file bypasses the table's cell editors. A variable
 * mapping is only a map key, so it is not checked.
 */
final class MetaDataColumnFile {

    static final String NAME_REGEX = "^[a-zA-Z_0-9]*$";
    static final int MAX_NAME_LENGTH = 30;

    private static final Pattern NAME_PATTERN = Pattern.compile(NAME_REGEX);

    private MetaDataColumnFile() {}

    /**
     * These columns are already in every custom metadata table.
     */
    static boolean isReservedName(String name) {
        return name.equalsIgnoreCase("MESSAGE_ID") || name.equalsIgnoreCase("METADATA_ID");
    }

    /**
     * @throws IllegalArgumentException
     *             If a column is invalid. The message can be shown to the user.
     */
    static String toXml(List<MetaDataColumn> columns) {
        return ObjectXMLSerializer.getInstance().serialize(checkColumns(columns));
    }

    /**
     * @throws IllegalArgumentException
     *             If the file or any column in it is invalid. The message can be shown to the user.
     */
    static List<MetaDataColumn> fromXml(String xml) {
        List<?> items;
        try {
            items = ObjectXMLSerializer.getInstance().deserializeList(xml, MetaDataColumn.class);
        } catch (Exception e) {
            throw new IllegalArgumentException("The file is not a valid custom metadata file. If it is a custom metadata export, check that each column type is one of: " + StringUtils.join(MetaDataColumnType.values(), ", ") + ".", e);
        }
        return checkColumns(items);
    }

    /**
     * Returns the imported columns whose names are not in the existing list.
     */
    static List<MetaDataColumn> findNewColumns(List<MetaDataColumn> existing, List<MetaDataColumn> imported) {
        Map<String, MetaDataColumn> existingByName = mapByName(existing);
        List<MetaDataColumn> newColumns = new ArrayList<MetaDataColumn>();

        for (MetaDataColumn column : imported) {
            if (!existingByName.containsKey(column.getName())) {
                newColumns.add(column);
            }
        }

        return newColumns;
    }

    /**
     * Returns the names of the imported columns that are in the existing list with a different type
     * or variable mapping. Variable mappings are case-sensitive.
     */
    static List<String> findConflicts(List<MetaDataColumn> existing, List<MetaDataColumn> imported) {
        Map<String, MetaDataColumn> existingByName = mapByName(existing);
        List<String> conflicts = new ArrayList<String>();

        for (MetaDataColumn column : imported) {
            MetaDataColumn current = existingByName.get(column.getName());

            if (current != null && (current.getType() != column.getType() || !StringUtils.defaultString(current.getMappingName()).equals(StringUtils.defaultString(column.getMappingName())))) {
                conflicts.add(column.getName());
            }
        }

        return conflicts;
    }

    private static Map<String, MetaDataColumn> mapByName(List<MetaDataColumn> columns) {
        Map<String, MetaDataColumn> columnsByName = new HashMap<String, MetaDataColumn>();
        for (MetaDataColumn column : columns) {
            columnsByName.put(column.getName(), column);
        }
        return columnsByName;
    }

    /**
     * Returns checked copies of the columns. Takes a list of any type because deserializeList does
     * not check what the list contains.
     */
    private static List<MetaDataColumn> checkColumns(List<?> items) {
        if (items == null || items.isEmpty()) {
            throw new IllegalArgumentException("There are no custom metadata columns.");
        }

        List<MetaDataColumn> columns = new ArrayList<MetaDataColumn>();
        Set<String> names = new HashSet<String>();

        for (Object item : items) {
            if (!(item instanceof MetaDataColumn)) {
                throw new IllegalArgumentException("The file is not a valid custom metadata file.");
            }

            MetaDataColumn column = (MetaDataColumn) item;
            String name = column.getName();

            if (StringUtils.isEmpty(name)) {
                throw new IllegalArgumentException("A custom metadata column has no name.");
            }
            if (name.length() > MAX_NAME_LENGTH || !NAME_PATTERN.matcher(name).matches()) {
                throw new IllegalArgumentException("The column name \"" + name + "\" is not valid. Use only letters, numbers and underscores, up to " + MAX_NAME_LENGTH + " characters.");
            }
            if (isReservedName(name)) {
                throw new IllegalArgumentException(name + " is a reserved keyword and cannot be used as a column name.");
            }
            if (column.getType() == null) {
                throw new IllegalArgumentException("The column " + name + " has no type.");
            }

            // The constructor converts the name to upper case, which deserialization does not
            MetaDataColumn checkedColumn = new MetaDataColumn(name, column.getType(), StringUtils.defaultString(column.getMappingName()));
            if (!names.add(checkedColumn.getName())) {
                throw new IllegalArgumentException("The column name " + checkedColumn.getName() + " is used more than once.");
            }
            columns.add(checkedColumn);
        }

        return columns;
    }
}
