// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine

package org.openintegrationengine.tools.derbytoh2;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.fail;

import java.nio.file.Path;
import java.time.ZoneId;

import org.junit.Test;

public class OptionsTest {

    @Test
    public void defaultsToThisComputersZoneAndABlankLogin() throws Exception {
        Options options = Options.parse(new String[] { "--from", "appdata/mirthdb", "--to", "appdata/mirthdb" });
        assertEquals(Path.of("appdata/mirthdb"), options.from());
        assertEquals(Path.of("appdata/mirthdb"), options.to());
        assertEquals(ZoneId.systemDefault(), options.timeZone());
        assertEquals("", options.toUser());
        assertEquals("", options.toPassword());
    }

    @Test
    public void takesEveryOption() throws Exception {
        Options options = Options.parse(new String[] { "--to", "h2/db", "--from", "derby/db", "--timezone", "UTC",
                "--to-user", "oie", "--to-password", "secret", "--accept-version", "4.7.1" });
        assertEquals(new Options(Path.of("derby/db"), Path.of("h2/db"), ZoneId.of("UTC"), "oie", "secret", false, "4.7.1"), options);
        assertThat("the password stays out of toString", options.toString(), not(containsString("secret")));
    }

    @Test
    public void takesTheDiscardFlagWithoutAValue() throws Exception {
        Options options = Options.parse(new String[] { "--discard-events-without-outcome", "--from", "a", "--to", "b" });
        assertEquals(new Options(Path.of("a"), Path.of("b"), ZoneId.systemDefault(), "", "", true, null), options);
    }

    @Test
    public void acceptsTheH2FileNameForTheDatabase() throws Exception {
        Options options = Options.parse(new String[] { "--from", "a", "--to", "appdata/mirthdb.mv.db" });
        assertEquals(Path.of("appdata/mirthdb"), options.to());
    }

    @Test
    public void helpReturnsNoOptions() throws Exception {
        assertNull(Options.parse(new String[] { "--help" }));
        assertNull(Options.parse(new String[] { "-h" }));
    }

    @Test
    public void refusesMissingOrWrongArguments() {
        assertUsage("required", "--from", "a");
        assertUsage("required", "--to", "b");
        assertUsage("Unexpected argument: stray", "--from", "a", "--to", "b", "stray");
        assertUsage("needs a value", "--from", "a", "--to");
        assertUsage("Unknown option: --form", "--form", "a", "--to", "b");
        assertUsage("Unknown time zone: Mars/Olympus", "--from", "a", "--to", "b", "--timezone", "Mars/Olympus");
    }

    private static void assertUsage(String expected, String... args) {
        try {
            Options.parse(args);
            fail("expected a usage error for " + String.join(" ", args));
        } catch (Options.UsageException e) {
            assertThat(e.getMessage(), containsString(expected));
        }
    }
}
