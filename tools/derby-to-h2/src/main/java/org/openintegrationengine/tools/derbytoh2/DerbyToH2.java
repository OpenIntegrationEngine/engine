// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine

package org.openintegrationengine.tools.derbytoh2;

import java.io.BufferedReader;
import java.io.Console;
import java.io.OutputStream;

/**
 * Copies the embedded Derby database of an OIE 4.5.2, 4.6.0 or 4.7.0 installation into a new
 * embedded H2 database. See server/docs/README.txt, section 5, for the steps around it.
 */
public final class DerbyToH2 {

    /**
     * Where Derby's own log goes: nowhere. Derby reads the field named by derby.stream.error.field
     * once, when it boots; errors still reach the user as exceptions.
     */
    public static final OutputStream DERBY_LOG = OutputStream.nullOutputStream();

    /**
     * Added to a failure caused by running out of memory. The tool holds one large value at a time,
     * and H2 needs a few times that value's size to store it.
     */
    static final String MORE_MEMORY = System.lineSeparator() + "The tool ran out of memory. Run it again with more, "
            + "for example: java -Xmx4g -jar derby-to-h2.jar ...";

    private DerbyToH2() {}

    public static void main(String[] args) {
        // Before anything touches DriverManager: loading the drivers boots Derby, which would
        // otherwise write derby.log into the current folder.
        discardDerbyLog();

        Options options;
        try {
            options = Options.parse(args);
        } catch (Options.UsageException e) {
            System.err.println(e.getMessage());
            System.err.println();
            System.err.println(Options.usage());
            System.exit(2);
            return;
        }
        if (options == null) {
            System.out.println(Options.usage());
            return;
        }

        // Asks on the console when there is a terminal behind it; null when the tool runs without one,
        // such as from a script or in a container started without a terminal.
        Console console = System.console();
        BufferedReader answers = console == null || !isTerminal(console) ? null : new BufferedReader(console.reader());
        try {
            new Conversion(options, System.out, answers).run();
        } catch (ConversionException e) {
            System.err.println();
            System.err.println("Conversion failed: " + e.getMessage());
            // An unexpected failure: the stack trace is what a bug report needs. Running out of memory
            // has its own advice in the message instead.
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException || (cause instanceof Error && !(cause instanceof OutOfMemoryError))) {
                cause.printStackTrace();
            }
            System.exit(1);
        } catch (OutOfMemoryError e) {
            System.err.println();
            System.err.println("Conversion failed: " + e + MORE_MEMORY);
            System.exit(1);
        } catch (RuntimeException e) {
            System.err.println();
            System.err.println("Conversion failed with an unexpected error:");
            e.printStackTrace();
            System.exit(1);
        }
    }

    /**
     * Java 22 to 24 return a console from System.console() even when the output goes to a file, and
     * the question would then go into the file while the tool waits for an answer. Those versions
     * have Console.isTerminal(), which says whether there is a terminal; on 17 to 21 a console
     * always is one.
     */
    static boolean isTerminal(Console console) {
        try {
            return (Boolean) Console.class.getMethod("isTerminal").invoke(console);
        } catch (NoSuchMethodException e) {
            return true;
        } catch (ReflectiveOperationException e) {
            return false;
        }
    }

    static void discardDerbyLog() {
        System.setProperty("derby.stream.error.field", DerbyToH2.class.getName() + ".DERBY_LOG");
    }
}
