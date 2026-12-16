// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine

package org.openintegrationengine.tools.derbytoh2;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.sql.SQLException;

import org.junit.Test;

public class RowCopierTest {

    /**
     * The message is the one H2 2.4.240 gave when a 256 MB heap could not commit a 50 MB
     * attachment. It carries the error only as text.
     */
    @Test
    public void recognisesH2RunningOutOfMemory() {
        assertTrue(RowCopier.outOfMemory(new SQLException("General error: \"org.h2.mvstore.MVStoreException: "
                + "java.lang.OutOfMemoryError: Capacity: 75000331 [2.4.240/3]\"; SQL statement:\nCOMMIT [50000-240]",
                "HY000", 50000)));
        assertTrue(RowCopier.outOfMemory(new SQLException("General error", new OutOfMemoryError("Java heap space"))));
        assertFalse(RowCopier.outOfMemory(new SQLException("NULL not allowed for column \"OUTCOME\"", "23502")));
    }
}
