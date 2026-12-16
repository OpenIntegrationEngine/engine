// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine

package org.openintegrationengine.tools.derbytoh2;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.Test;

public class TableOrderTest {

    @Test
    public void putsEachTableAfterTheTablesItsKeysPointAt() {
        Map<String, Set<String>> parents = new LinkedHashMap<>();
        parents.put("D_MC1", Set.of("D_MM1"));
        parents.put("D_MM1", Set.of("D_M1"));
        parents.put("D_M1", Set.of());
        parents.put("PERSON_PASSWORD", Set.of("PERSON", "ELSEWHERE"));
        parents.put("PERSON", Set.of("PERSON"));

        List<String> ordered = TableOrder.parentsFirst(parents);
        assertEquals(Set.copyOf(parents.keySet()), new HashSet<>(ordered));
        assertEquals(parents.size(), ordered.size());
        for (Map.Entry<String, Set<String>> table : parents.entrySet()) {
            for (String parent : table.getValue()) {
                if (parents.containsKey(parent) && !parent.equals(table.getKey())) {
                    assertTrue(table.getKey() + " after " + parent, ordered.indexOf(table.getKey()) > ordered.indexOf(parent));
                }
            }
        }
    }

    /**
     * A key into a table that isn't copied, such as one in another schema, must not hold back the
     * table that has it, or the tables after it.
     */
    @Test
    public void ignoresAKeyIntoATableNotInTheList() {
        Map<String, Set<String>> parents = new LinkedHashMap<>();
        parents.put("CHILD", Set.of("PARENT"));
        parents.put("PARENT", Set.of("ELSEWHERE"));

        assertEquals(List.of("PARENT", "CHILD"), TableOrder.parentsFirst(parents));
    }

    @Test
    public void waitsForEveryParent() {
        Map<String, Set<String>> parents = new LinkedHashMap<>();
        parents.put("X", Set.of());
        parents.put("Z", Set.of("X", "W"));
        parents.put("W", Set.of("Y"));
        parents.put("Y", Set.of());

        assertEquals(List.of("X", "Y", "W", "Z"), TableOrder.parentsFirst(parents));
    }

    /**
     * A breaks the cycle and goes first; B then makes A ready a second time, while D is still left.
     */
    @Test
    public void stillOrdersEveryTableOnceWhenKeysFormACycle() {
        Map<String, Set<String>> parents = new LinkedHashMap<>();
        parents.put("A", Set.of("B"));
        parents.put("B", Set.of("A"));
        parents.put("C", Set.of("A"));
        parents.put("D", Set.of("C"));

        assertEquals(List.of("A", "B", "C", "D"), TableOrder.parentsFirst(parents));
    }

    /**
     * Thousands of channels mean tens of thousands of tables, listed by name, so every channel's
     * content table comes before the connector message table it points at.
     */
    @Test(timeout = 10_000)
    public void ordersTensOfThousandsOfChannelTablesQuickly() {
        Map<String, Set<String>> parents = new LinkedHashMap<>();
        int channels = 5000;
        for (int i = 1; i <= channels; i++) {
            parents.put("D_MC" + i, Set.of("D_MM" + i));
        }
        for (int i = 1; i <= channels; i++) {
            parents.put("D_MM" + i, Set.of("D_M" + i));
        }
        for (int i = 1; i <= channels; i++) {
            parents.put("D_M" + i, Set.of());
        }

        List<String> ordered = TableOrder.parentsFirst(parents);
        assertEquals(3 * channels, ordered.size());
        assertTrue(ordered.indexOf("D_MC1") > ordered.indexOf("D_MM1"));
    }
}
