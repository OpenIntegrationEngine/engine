// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine

package org.openintegrationengine.tools.derbytoh2;

import java.sql.Connection;
import java.sql.DriverManager;

/**
 * Stands in for a running engine: opens the Derby database at the URL it is given, prints "open",
 * and keeps it open until its standard input closes. Run in its own JVM, because Derby only
 * refuses a database that another JVM has booted.
 */
public final class HoldDerbyOpen {

    private HoldDerbyOpen() {}

    public static void main(String[] args) throws Exception {
        try (Connection connection = DriverManager.getConnection(args[0])) {
            connection.getMetaData();
            System.out.println("open");
            System.out.flush();
            while (System.in.read() != -1) {
                // Wait for the test to close our input.
            }
        }
    }
}
