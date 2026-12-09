// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.util.purge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

public class PurgeUtilTest {

    private static Purgable purgable(final String id) {
        return new Purgable() {
            @Override
            public Map<String, Object> getPurgedProperties() {
                Map<String, Object> properties = new HashMap<String, Object>();
                properties.put("id", id);
                return properties;
            }
        };
    }

    @Test
    public void countLinesCountsCrLfCrAndLfAsOneBreakEach() {
        assertEquals(Integer.valueOf(4), PurgeUtil.countLines("a\r\nb\nc\rd"));
    }

    @Test
    public void countLinesCountsBlankInnerLines() {
        assertEquals(Integer.valueOf(3), PurgeUtil.countLines("a\n\nb"));
    }

    @Test
    public void countLinesOfSingleLineIsOne() {
        assertEquals(Integer.valueOf(1), PurgeUtil.countLines("a"));
    }

    @Test
    public void countLinesOfNullIsNull() {
        assertNull(PurgeUtil.countLines(null));
    }

    @Test
    public void countCharsReturnsLength() {
        assertEquals(Integer.valueOf(3), PurgeUtil.countChars("abc"));
    }

    @Test
    public void countCharsOfNullIsNull() {
        assertNull(PurgeUtil.countChars(null));
    }

    @Test
    public void getNumericValueKeepsNumbers() {
        assertEquals("123", PurgeUtil.getNumericValue("123"));
        assertEquals("-1.5", PurgeUtil.getNumericValue("-1.5"));
    }

    @Test
    public void getNumericValueKeepsEmptyString() {
        assertEquals("", PurgeUtil.getNumericValue(""));
    }

    @Test
    public void getNumericValueDropsVelocityReferencesAndText() {
        assertNull(PurgeUtil.getNumericValue("${port}"));
        assertNull(PurgeUtil.getNumericValue("abc"));
    }

    @Test
    public void getNumericValueOfNullIsNull() {
        assertNull(PurgeUtil.getNumericValue(null));
    }

    @Test
    public void getPurgedMapCountsStringArraysArrayListsAndMapsAndDropsOtherValues() {
        Map<String, Object> original = new HashMap<String, Object>();
        original.put("Hosts", new String[] { "a", "b" });
        original.put("Items", new ArrayList<Object>(Arrays.asList(1, 2, 3)));
        original.put("Props", Collections.singletonMap("k", "v"));
        original.put("name", "x");

        Map<String, Object> expected = new HashMap<String, Object>();
        expected.put("hostsCount", 2);
        expected.put("itemsCount", 3);
        expected.put("propsCount", 1);
        assertEquals(expected, PurgeUtil.getPurgedMap(original));
    }

    @Test
    public void purgeListKeepsOnlyPurgableItemsInOrder() {
        List<Object> original = Arrays.asList(purgable("first"), "not purgable", purgable("second"));

        List<Map<String, Object>> result = PurgeUtil.purgeList(original);

        assertEquals(2, result.size());
        assertEquals("first", result.get(0).get("id"));
        assertEquals("second", result.get(1).get("id"));
    }

    @Test
    public void purgeListOfEmptyListIsEmpty() {
        assertTrue(PurgeUtil.purgeList(new ArrayList<Object>()).isEmpty());
    }
}
