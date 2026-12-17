// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine

package org.openintegrationengine.tools.derbytoh2;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the sequence name out of a column default such as NEXT VALUE FOR "PUBLIC"."EVENT_SEQUENCE".
 */
final class SequenceDefault {

    private static final Pattern NEXT_VALUE_FOR = Pattern.compile(
            "(?i)^\\s*NEXT\\s+VALUE\\s+FOR\\s+(?:\"[^\"]+\"\\.)?\"([^\"]+)\"\\s*$");
    private static final Pattern NEXTVAL = Pattern.compile("(?i)^\\s*NEXTVAL\\s*\\(\\s*'([^']+)'\\s*\\)\\s*$");

    private SequenceDefault() {}

    static String sequenceName(String columnDefault) {
        for (Pattern pattern : new Pattern[] { NEXT_VALUE_FOR, NEXTVAL }) {
            Matcher matcher = pattern.matcher(columnDefault);
            if (matcher.matches()) {
                return matcher.group(1);
            }
        }
        return null;
    }
}
