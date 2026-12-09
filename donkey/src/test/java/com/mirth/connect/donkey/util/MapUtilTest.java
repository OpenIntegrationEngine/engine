// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import com.mirth.connect.donkey.model.message.InvalidMapValue;
import com.mirth.connect.donkey.util.xstream.SerializerException;
import com.mirth.connect.donkey.util.xstream.XStreamSerializer;

public class MapUtilTest {

    private final Serializer serializer = new XStreamSerializer();

    private static Map<String, Object> mapOf(Object... keysAndValues) {
        Map<String, Object> map = new LinkedHashMap<String, Object>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            map.put((String) keysAndValues[i], keysAndValues[i + 1]);
        }
        return map;
    }

    @Test
    public void serializeMapWithoutInvalidValuesDelegatesToTheSerializer() {
        Map<String, Object> map = mapOf("a", "1", "b", "2");

        assertEquals(serializer.serialize(map), MapUtil.serializeMap(serializer, map));
    }

    @Test
    public void serializeMapReplacesOnlyTheFailingValuesWithTheirStrings() {
        final Object unserializable = new Object() {
            @Override
            public String toString() {
                return "unserializable";
            }
        };
        Serializer failingSerializer = new XStreamSerializer() {
            @Override
            public String serialize(Object object) {
                if (object == unserializable || (object instanceof Map && ((Map<?, ?>) object).containsValue(unserializable))) {
                    throw new SerializerException("cannot serialize");
                }
                return super.serialize(object);
            }
        };
        Map<String, Object> map = mapOf("good", "ok", "bad", unserializable);

        Map<String, Object> result = MapUtil.deserializeMap(serializer, MapUtil.serializeMap(failingSerializer, map));

        assertEquals(mapOf("good", "ok", "bad", "unserializable"), result);
    }

    @Test
    public void serializeMapWritesInvalidMapValuesVerbatimAndKeepsEntryOrder() throws Exception {
        Map<String, Object> map = mapOf("first", "v", "second", new InvalidMapValue("<com.example.Missing a=\"1\"><child/></com.example.Missing>"));

        DonkeyElement result = new DonkeyElement(MapUtil.serializeMap(serializer, map));

        assertEquals("map", result.getNodeName());
        List<DonkeyElement> entries = result.getChildElements();
        assertEquals(2, entries.size());
        assertEquals("first", entries.get(0).getChildElements().get(0).getTextContent());
        assertEquals("v", entries.get(0).getChildElements().get(1).getTextContent());
        assertEquals("second", entries.get(1).getChildElements().get(0).getTextContent());
        DonkeyElement preserved = entries.get(1).getChildElements().get(1);
        assertEquals("com.example.Missing", preserved.getNodeName());
        assertEquals("1", preserved.getAttribute("a"));
        assertEquals("child", preserved.getChildElements().get(0).getNodeName());
    }

    @Test
    public void deserializeMapReturnsTheSerializersMapWhenItSucceeds() {

        Map<String, Object> result = MapUtil.deserializeMap(serializer, "<map><entry><string>a</string><string>1</string></entry></map>");

        assertEquals(mapOf("a", "1"), result);
    }

    @Test
    public void deserializeMapTurnsUndeserializableEntriesIntoInvalidMapValues() {
        String xml = "<map><entry><string>a</string><string>1</string></entry>" + "<entry><string>b</string><com.example.Missing/></entry></map>";

        Map<String, Object> result = MapUtil.deserializeMap(serializer, xml);

        assertEquals(2, result.size());
        assertEquals("1", result.get("a"));
        assertTrue(result.get("b") instanceof InvalidMapValue);
        assertTrue(((InvalidMapValue) result.get("b")).getValueXML().contains("com.example.Missing"));
    }

    @Test
    public void invalidMapValuesSurviveASaveCycle() throws Exception {
        String xml = "<map><entry><string>b</string><com.example.Missing><x>1</x></com.example.Missing></entry></map>";

        Map<String, Object> loaded = MapUtil.deserializeMap(serializer, xml);
        DonkeyElement saved = new DonkeyElement(MapUtil.serializeMap(serializer, loaded));

        DonkeyElement entry = saved.getChildElements().get(0);
        assertEquals("b", entry.getChildElements().get(0).getTextContent());
        DonkeyElement value = entry.getChildElements().get(1);
        assertEquals("com.example.Missing", value.getNodeName());
        assertEquals("1", value.getChildElement("x").getTextContent());
    }

    @Test
    public void deserializeMapFlattensIntermediateWrapperElements() {
        String xml = "<map><m><entry><string>a</string><string>1</string></entry></m></map>";

        Map<String, Object> result = MapUtil.deserializeMap(serializer, xml);

        assertEquals(mapOf("a", "1"), result);
    }

    @Test
    public void deserializeMapSkipsEntriesWithoutAValue() {
        String xml = "<map><entry><string>only</string></entry><entry><string>a</string><string>1</string></entry></map>";

        Map<String, Object> result = MapUtil.deserializeMap(serializer, xml);

        assertEquals(mapOf("a", "1"), result);
    }

    @Test(expected = SerializerException.class)
    public void deserializeMapThrowsSerializerExceptionForNonXml() {
        MapUtil.deserializeMap(serializer, "not xml");
    }

    @Test
    public void hasInvalidValuesIsTrueWhenAnyValueIsInvalid() {
        assertTrue(MapUtil.hasInvalidValues(mapOf("a", "1", "b", new InvalidMapValue("<x/>"))));
    }

    @Test
    public void hasInvalidValuesIsFalseWithoutInvalidValuesAndForEmptyMaps() {
        assertFalse(MapUtil.hasInvalidValues(mapOf("a", "1", "b", null)));
        assertFalse(MapUtil.hasInvalidValues(new HashMap<String, Object>()));
    }
}
