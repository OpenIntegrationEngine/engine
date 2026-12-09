// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.model.message;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class StatusTest {

    // Status characters are stored in the database, so they must never change.
    @Test
    public void statusCodesAreTheCharactersPersistedInTheDatabase() {
        assertEquals('R', Status.RECEIVED.getStatusCode());
        assertEquals('F', Status.FILTERED.getStatusCode());
        assertEquals('T', Status.TRANSFORMED.getStatusCode());
        assertEquals('S', Status.SENT.getStatusCode());
        assertEquals('Q', Status.QUEUED.getStatusCode());
        assertEquals('E', Status.ERROR.getStatusCode());
        assertEquals('P', Status.PENDING.getStatusCode());
        assertEquals(7, Status.values().length);
    }

    @Test
    public void fromCharReturnsTheStatusForEveryCode() {
        for (Status status : Status.values()) {
            assertSame(status.name(), status, Status.fromChar(status.getStatusCode()));
        }
    }

    @Test
    public void fromCharReturnsNullForUnknownCode() {
        assertNull(Status.fromChar('X'));
        assertNull(Status.fromChar('r'));
    }

    @Test
    public void onlyFilteredTransformedAndSentAreCompleted() {
        for (Status status : Status.values()) {
            boolean expected = status == Status.FILTERED || status == Status.TRANSFORMED || status == Status.SENT;
            if (expected) {
                assertTrue(status.name(), status.isCompleted());
            } else {
                assertFalse(status.name(), status.isCompleted());
            }
        }
    }
}
