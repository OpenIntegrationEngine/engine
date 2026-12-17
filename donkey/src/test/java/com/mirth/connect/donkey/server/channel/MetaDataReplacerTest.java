// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.server.channel;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.HashMap;

import org.junit.Before;
import org.junit.Test;

import com.mirth.connect.donkey.model.channel.MetaDataColumn;
import com.mirth.connect.donkey.model.channel.MetaDataColumnType;
import com.mirth.connect.donkey.model.message.ConnectorMessage;

public class MetaDataReplacerTest {

    private final MetaDataReplacer replacer = new MetaDataReplacer();
    private ConnectorMessage message;

    @Before
    public void setUp() {
        message = new ConnectorMessage();
        message.setConnectorMap(new HashMap<String, Object>());
        message.setChannelMap(new HashMap<String, Object>());
        message.setSourceMap(new HashMap<String, Object>());
    }

    private void replace(MetaDataColumn... columns) {
        replacer.setMetaDataMap(message, Arrays.asList(columns));
    }

    private static MetaDataColumn patient() {
        return new MetaDataColumn("patient", MetaDataColumnType.STRING, "pid");
    }

    @Test
    public void connectorMapWinsOverChannelAndSource() {
        message.getConnectorMap().put("pid", "c");
        message.getChannelMap().put("pid", "ch");
        message.getSourceMap().put("pid", "s");

        replace(patient());

        assertEquals("c", message.getMetaDataMap().get("PATIENT"));
    }

    @Test
    public void channelMapUsedWhenConnectorMapLacksKey() {
        message.getChannelMap().put("pid", "ch");
        message.getSourceMap().put("pid", "s");

        replace(patient());

        assertEquals("ch", message.getMetaDataMap().get("PATIENT"));
    }

    @Test
    public void sourceMapIsLastFallback() {
        message.getSourceMap().put("pid", "s");

        replace(patient());

        assertEquals("s", message.getMetaDataMap().get("PATIENT"));
    }

    @Test
    public void missingEverywhere_addsNoEntry() {
        replace(patient());

        assertFalse(message.getMetaDataMap().containsKey("PATIENT"));
    }

    @Test
    public void blankMappingName_isSkipped() {
        message.getConnectorMap().put("", "v");

        replace(new MetaDataColumn("blank", MetaDataColumnType.STRING, ""));

        assertFalse(message.getMetaDataMap().containsKey("BLANK"));
    }

    @Test
    public void nullMappingName_isSkippedWithoutException() {
        message.getConnectorMap().put(null, "v");

        replace(new MetaDataColumn("nomap", MetaDataColumnType.STRING, null));

        assertFalse(message.getMetaDataMap().containsKey("NOMAP"));
        assertTrue(message.getMetaDataMap().isEmpty());
    }

    @Test
    public void valueIsCastToColumnType() {
        message.getConnectorMap().put("n", "42");
        message.getConnectorMap().put("b", "true");

        replace(new MetaDataColumn("num", MetaDataColumnType.NUMBER, "n"), new MetaDataColumn("flag", MetaDataColumnType.BOOLEAN, "b"));

        Object number = message.getMetaDataMap().get("NUM");
        assertTrue(number instanceof BigDecimal);
        assertEquals(0, new BigDecimal("42").compareTo((BigDecimal) number));
        assertEquals(Boolean.TRUE, message.getMetaDataMap().get("FLAG"));
    }

    @Test
    public void castFailure_skipsColumnAndContinues() {
        message.getConnectorMap().put("n", "abc");
        message.getConnectorMap().put("s", "ok");

        replace(new MetaDataColumn("num", MetaDataColumnType.NUMBER, "n"), new MetaDataColumn("str", MetaDataColumnType.STRING, "s"));

        assertFalse(message.getMetaDataMap().containsKey("NUM"));
        assertEquals("ok", message.getMetaDataMap().get("STR"));
    }

    @Test
    public void entryKeyIsColumnNameNotMappingName() {
        message.getConnectorMap().put("pid", "c");

        replace(patient());

        assertTrue(message.getMetaDataMap().containsKey("PATIENT"));
        assertFalse(message.getMetaDataMap().containsKey("pid"));
    }
}
