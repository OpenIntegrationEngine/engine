// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine

package org.openintegrationengine.tools.derbytoh2;

import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Small helpers for the SQL the tool writes itself.
 */
final class Sql {

    private Sql() {}

    /**
     * Quotes an identifier. Every name the tool writes is quoted: H2 reserves words Derby doesn't,
     * such as VALUE, KEY and YEAR, and a quoted upper-case name is the same name as an unquoted one.
     */
    static String quote(String identifier) {
        return '"' + identifier.replace("\"", "\"\"") + '"';
    }

    static String quoteAll(List<String> identifiers) {
        return identifiers.stream().map(Sql::quote).collect(Collectors.joining(", "));
    }

    /**
     * A database path as both drivers accept it in a URL: absolute, with forward slashes.
     */
    static String urlPath(Path path) {
        return path.toAbsolutePath().normalize().toString().replace('\\', '/');
    }
}
