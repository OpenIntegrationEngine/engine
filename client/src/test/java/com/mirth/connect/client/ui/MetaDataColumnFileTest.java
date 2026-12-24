// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine

package com.mirth.connect.client.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.apache.commons.lang3.StringUtils;
import org.junit.Test;

import com.mirth.connect.donkey.model.channel.MetaDataColumn;
import com.mirth.connect.donkey.model.channel.MetaDataColumnType;

public class MetaDataColumnFileTest {

    private static final String NOT_VALID_FILE = "The file is not a valid custom metadata file.";

    @Test
    public void readsColumnsFromXml() {
        List<MetaDataColumn> columns = MetaDataColumnFile.fromXml(file(column("ORDER_ID", "NUMBER", "orderId"), column("SOURCE", "STRING", "mirth_source")));

        assertEquals(Arrays.asList(new MetaDataColumn("ORDER_ID", MetaDataColumnType.NUMBER, "orderId"), new MetaDataColumn("SOURCE", MetaDataColumnType.STRING, "mirth_source")), columns);
    }

    @Test
    public void exportedColumnsImportUnchanged() {
        List<MetaDataColumn> columns = Arrays.asList(new MetaDataColumn("A", MetaDataColumnType.STRING, "a"), new MetaDataColumn("B", MetaDataColumnType.NUMBER, "b"), new MetaDataColumn("C", MetaDataColumnType.BOOLEAN, ""), new MetaDataColumn("D", MetaDataColumnType.TIMESTAMP, "d"));

        String xml = MetaDataColumnFile.toXml(columns);

        assertTrue(xml, xml.startsWith("<list>"));
        assertEquals(xml, 4, StringUtils.countMatches(xml, "<metaDataColumn>"));
        assertEquals(columns, MetaDataColumnFile.fromXml(xml));
    }

    @Test
    public void columnNameIsUpperCasedAndMappingKeepsItsCase() {
        MetaDataColumn column = MetaDataColumnFile.fromXml(file(column("patient_id", "STRING", "patientId"))).get(0);

        assertEquals("PATIENT_ID", column.getName());
        assertEquals("patientId", column.getMappingName());
        assertTrue(MetaDataColumnFile.toXml(Collections.singletonList(column)).contains("<mappingName>patientId</mappingName>"));
    }

    @Test
    public void missingMappingBecomesEmpty() {
        assertEquals("", MetaDataColumnFile.fromXml(file("<metaDataColumn><name>A</name><type>STRING</type></metaDataColumn>")).get(0).getMappingName());
    }

    @Test
    public void acceptsThirtyCharacters() {
        String value = StringUtils.repeat('A', 30);
        assertEquals(value, MetaDataColumnFile.fromXml(file(column(value, "STRING", value))).get(0).getName());
    }

    @Test
    public void rejectsFilesOfAnotherKind() {
        assertRejected(NOT_VALID_FILE, "not xml");
        assertRejected(NOT_VALID_FILE, "");
        assertRejected(NOT_VALID_FILE, "<list><string>A</string></list>");
        assertRejected(NOT_VALID_FILE, "<string>A</string>");
        assertRejected(NOT_VALID_FILE, "<list><null/></list>");
        assertRejected(NOT_VALID_FILE, "<filter version=\"4.6.0\"><elements/></filter>");
    }

    @Test
    public void rejectsEmptyList() {
        assertRejected("There are no custom metadata columns.", "<list/>");
        assertThrows(IllegalArgumentException.class, () -> MetaDataColumnFile.toXml(Collections.emptyList()));
    }

    @Test
    public void rejectsInvalidNames() {
        assertRejected("A custom metadata column has no name.", file(column("", "STRING", "a")));
        assertRejected("A custom metadata column has no name.", file("<metaDataColumn><type>STRING</type></metaDataColumn>"));
        assertRejected("The column name \"A B\" is not valid.", file(column("A B", "STRING", "a")));
        assertRejected("The column name \"A\"\" is not valid.", file(column("A&quot;", "STRING", "a")));
        assertRejected("is not valid.", file(column(StringUtils.repeat('A', 31), "STRING", "a")));
        assertRejected("message_id is a reserved keyword", file(column("message_id", "STRING", "a")));
        assertRejected("METADATA_ID is a reserved keyword", file(column("METADATA_ID", "STRING", "a")));
    }

    @Test
    public void rejectsInvalidTypes() {
        assertRejected(NOT_VALID_FILE + " If it is a custom metadata export, check that each column type is one of: STRING, NUMBER, BOOLEAN, TIMESTAMP.", file(column("A", "DATE", "a")));
        assertRejected("The column A has no type.", file("<metaDataColumn><name>A</name></metaDataColumn>"));
    }

    @Test
    public void mappingCanBeAnyText() {
        List<MetaDataColumn> columns = Arrays.asList(new MetaDataColumn("A", MetaDataColumnType.STRING, "patient.id"), new MetaDataColumn("B", MetaDataColumnType.STRING, StringUtils.repeat('b', 100)), new MetaDataColumn("C", MetaDataColumnType.STRING, "a <b> & \"c\""));

        assertEquals(columns, MetaDataColumnFile.fromXml(MetaDataColumnFile.toXml(columns)));
    }

    @Test
    public void exportRejectsInvalidNames() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> MetaDataColumnFile.toXml(Collections.singletonList(new MetaDataColumn("A B", MetaDataColumnType.STRING, "a"))));
        assertTrue(e.getMessage(), e.getMessage().contains("The column name \"A B\" is not valid."));
    }

    @Test
    public void rejectsDuplicateNamesIgnoringCase() {
        assertRejected("The column name ORDER_ID is used more than once.", file(column("ORDER_ID", "STRING", "a"), column("order_id", "STRING", "b")));
    }

    @Test
    public void appendFindsNewColumnsAndConflicts() {
        List<MetaDataColumn> existing = Arrays.asList(new MetaDataColumn("SAME", MetaDataColumnType.STRING, "same"), new MetaDataColumn("NO_MAPPING", MetaDataColumnType.STRING, null), new MetaDataColumn("TYPE_DIFFERS", MetaDataColumnType.STRING, "a"), new MetaDataColumn("MAPPING_DIFFERS", MetaDataColumnType.STRING, "a"), new MetaDataColumn("CASE_DIFFERS", MetaDataColumnType.STRING, "patientId"));
        MetaDataColumn newColumn = new MetaDataColumn("NEW", MetaDataColumnType.NUMBER, "new");
        List<MetaDataColumn> imported = Arrays.asList(new MetaDataColumn("SAME", MetaDataColumnType.STRING, "same"), new MetaDataColumn("NO_MAPPING", MetaDataColumnType.STRING, ""), new MetaDataColumn("TYPE_DIFFERS", MetaDataColumnType.NUMBER, "a"), new MetaDataColumn("MAPPING_DIFFERS", MetaDataColumnType.STRING, "b"), new MetaDataColumn("CASE_DIFFERS", MetaDataColumnType.STRING, "PatientID"), newColumn);

        assertEquals(Collections.singletonList(newColumn), MetaDataColumnFile.findNewColumns(existing, imported));
        assertEquals(Arrays.asList("TYPE_DIFFERS", "MAPPING_DIFFERS", "CASE_DIFFERS"), MetaDataColumnFile.findConflicts(existing, imported));
    }

    private static void assertRejected(String expectedMessage, String xml) {
        IllegalArgumentException e = assertThrows(xml, IllegalArgumentException.class, () -> MetaDataColumnFile.fromXml(xml));
        assertTrue(e.getMessage(), e.getMessage().contains(expectedMessage));
    }

    private static String file(String... columns) {
        return "<list>" + String.join("", columns) + "</list>";
    }

    private static String column(String name, String type, String mappingName) {
        return "<metaDataColumn><name>" + name + "</name><type>" + type + "</type><mappingName>" + mappingName + "</mappingName></metaDataColumn>";
    }
}
