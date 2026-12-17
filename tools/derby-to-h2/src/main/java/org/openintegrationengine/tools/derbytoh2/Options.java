// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine

package org.openintegrationengine.tools.derbytoh2;

import java.nio.file.Path;
import java.time.DateTimeException;
import java.time.ZoneId;

/**
 * The command line: where the Derby database is, where the H2 database goes, the time zone
 * Derby's dates were written in, the login the new H2 database gets, whether events without an
 * outcome are left out without asking, and a Derby version to convert besides the ones the tool
 * knows (null for none).
 */
record Options(Path from, Path to, ZoneId timeZone, String toUser, String toPassword, boolean discardEventsWithoutOutcome,
        String acceptVersion) {

    static final String DISCARD_EVENTS_WITHOUT_OUTCOME = "--discard-events-without-outcome";

    /**
     * The help text. The version is the release the jar was built with, which is the OIE version
     * whose H2 tables it creates; it is missing only when the classes run outside the jar.
     */
    static String usage() {
        String version = Options.class.getPackage().getImplementationVersion();
        return String.join(System.lineSeparator(),
                "derby-to-h2" + (version == null ? "" : " " + version) + ": copies the Derby database of OIE 4.5.2, 4.6.0 or "
                        + "4.7.0 into a new H2 database" + (version == null ? "." : " for OIE " + version + "."),
                "",
                "Usage: java -Xmx2g -jar derby-to-h2.jar --from <Derby database> --to <H2 database> [options]",
                "",
                "  --from <path>                     the Derby database folder, normally appdata/mirthdb",
                "  --to <path>                       the H2 database to create, normally appdata/mirthdb",
                "                                    (H2 stores it in one file, appdata/mirthdb.mv.db)",
                "  --timezone <zone>                 the time zone the old engine ran in, for example America/Chicago",
                "                                    (default: this computer's time zone)",
                "  --to-user <name>                  database.username from conf/mirth.properties (default: blank)",
                "  --to-password <password>          database.password from conf/mirth.properties (default: blank)",
                "  " + DISCARD_EVENTS_WITHOUT_OUTCOME + "  leave out events that have no outcome, which H2 refuses,",
                "                                    without asking",
                "  --accept-version <version>        also convert a database that records this version, such as a",
                "                                    maintenance release with the same tables",
                "  -h, --help                        show this text",
                "",
                "Exit codes: 0 converted, 1 conversion failed, 2 wrong arguments.",
                "Stop the engine and back up appdata/ and conf/ before converting. Section 5 of docs/README.txt",
                "has the steps.");
    }

    /**
     * Leaves the password out, so that printing the options can't show it.
     */
    @Override
    public String toString() {
        return "Options[from=" + from + ", to=" + to + ", timeZone=" + timeZone + ", toUser=" + toUser + ", toPassword="
                + (toPassword.isEmpty() ? "" : "****") + ", discardEventsWithoutOutcome=" + discardEventsWithoutOutcome
                + ", acceptVersion=" + acceptVersion + "]";
    }

    static final class UsageException extends Exception {

        private static final long serialVersionUID = 1L;

        UsageException(String message) {
            super(message);
        }
    }

    /**
     * Returns null when the user asked for help.
     */
    static Options parse(String[] args) throws UsageException {
        Path from = null;
        Path to = null;
        ZoneId timeZone = ZoneId.systemDefault();
        String toUser = "";
        String toPassword = "";
        boolean discardEventsWithoutOutcome = false;
        String acceptVersion = null;

        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (arg.equals("--help") || arg.equals("-h")) {
                return null;
            }
            if (arg.equals(DISCARD_EVENTS_WITHOUT_OUTCOME)) {
                discardEventsWithoutOutcome = true;
                continue;
            }
            if (i + 1 >= args.length) {
                throw new UsageException(arg.startsWith("--") ? arg + " needs a value." : "Unexpected argument: " + arg);
            }
            String value = args[++i];
            switch (arg) {
                case "--from" -> from = Path.of(value);
                case "--to" -> to = Path.of(stripDataFileSuffix(value));
                case "--timezone" -> timeZone = zone(value);
                case "--to-user" -> toUser = value;
                case "--to-password" -> toPassword = value;
                case "--accept-version" -> acceptVersion = value;
                default -> throw new UsageException("Unknown option: " + arg);
            }
        }

        if (from == null || to == null) {
            throw new UsageException("Both --from and --to are required.");
        }
        return new Options(from, to, timeZone, toUser, toPassword, discardEventsWithoutOutcome, acceptVersion);
    }

    // People often name the file H2 writes rather than the database; both mean the same database.
    private static String stripDataFileSuffix(String path) {
        return path.endsWith(".mv.db") ? path.substring(0, path.length() - ".mv.db".length()) : path;
    }

    private static ZoneId zone(String value) throws UsageException {
        try {
            return ZoneId.of(value);
        } catch (DateTimeException e) {
            throw new UsageException("Unknown time zone: " + value + " (use a name such as America/Chicago or UTC).");
        }
    }
}
