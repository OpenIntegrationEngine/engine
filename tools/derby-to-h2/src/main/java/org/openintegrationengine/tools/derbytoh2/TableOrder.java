// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine

package org.openintegrationengine.tools.derbytoh2;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Orders tables so that each comes after the tables its foreign keys point at. An installation with
 * thousands of channels has tens of thousands of tables, so the work is linear in tables and keys.
 */
final class TableOrder {

    private TableOrder() {}

    /**
     * @param parents each table, in the order to keep where the keys allow, with the tables its
     *        foreign keys point at; references to itself or to tables not in the map are ignored
     */
    static List<String> parentsFirst(Map<String, Set<String>> parents) {
        Map<String, Integer> waitingOn = new LinkedHashMap<>();
        Map<String, List<String>> children = new HashMap<>();
        for (Map.Entry<String, Set<String>> table : parents.entrySet()) {
            int count = 0;
            for (String parent : table.getValue()) {
                if (!parent.equals(table.getKey()) && parents.containsKey(parent)) {
                    count++;
                    children.computeIfAbsent(parent, p -> new ArrayList<>()).add(table.getKey());
                }
            }
            waitingOn.put(table.getKey(), count);
        }

        Deque<String> ready = new ArrayDeque<>();
        waitingOn.forEach((table, count) -> {
            if (count == 0) {
                ready.add(table);
            }
        });
        Set<String> left = new LinkedHashSet<>(parents.keySet());
        List<String> ordered = new ArrayList<>(parents.size());
        while (!left.isEmpty()) {
            // Keys that form a cycle leave no table ready; take the first one left and go on.
            String next = ready.isEmpty() ? left.iterator().next() : ready.poll();
            // A table taken that way becomes ready again when its last parent is placed; skip it then.
            if (!left.remove(next)) {
                continue;
            }
            ordered.add(next);
            for (String child : children.getOrDefault(next, List.of())) {
                if (waitingOn.merge(child, -1, Integer::sum) == 0) {
                    ready.add(child);
                }
            }
        }
        return ordered;
    }
}
