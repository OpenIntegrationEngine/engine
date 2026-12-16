// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.model.message;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ResponseTest {

    @Test
    public void fixStatusKeepsSentAndErrorWhetherOrNotQueueingIsEnabled() {
        for (Status status : new Status[] { Status.SENT, Status.ERROR }) {
            for (boolean queueEnabled : new boolean[] { true, false }) {
                Response response = new Response(status, "message");

                assertNull(status + " queueEnabled=" + queueEnabled, response.fixStatus(queueEnabled));
                assertEquals(status + " queueEnabled=" + queueEnabled, status, response.getStatus());
            }
        }
    }

    @Test
    public void fixStatusKeepsQueuedOnlyWhenQueueingIsEnabled() {
        Response enabled = new Response(Status.QUEUED, "message");
        assertNull(enabled.fixStatus(true));
        assertEquals(Status.QUEUED, enabled.getStatus());

        Response disabled = new Response(Status.QUEUED, "message");
        assertTrue(disabled.fixStatus(false).contains("QUEUED"));
        assertEquals(Status.ERROR, disabled.getStatus());
    }

    @Test
    public void fixStatusChangesOtherStatusesToErrorAndReturnsAReason() {
        for (Status status : new Status[] { Status.RECEIVED, Status.FILTERED, Status.TRANSFORMED, Status.PENDING }) {
            for (boolean queueEnabled : new boolean[] { true, false }) {
                Response response = new Response(status, "message");

                String reason = response.fixStatus(queueEnabled);

                assertNotNull(status + " queueEnabled=" + queueEnabled, reason);
                assertTrue(reason, reason.contains(status.toString()));
                assertEquals(status + " queueEnabled=" + queueEnabled, Status.ERROR, response.getStatus());
            }
        }
    }

    @Test
    public void fixStatusChangesMissingStatusToError() {
        Response response = new Response("message");

        assertNotNull(response.fixStatus(true));
        assertEquals(Status.ERROR, response.getStatus());
    }

    @Test
    public void nullMessageBecomesEmptyString() {
        assertEquals("", new Response(Status.SENT, null).getMessage());

        Response response = new Response(Status.SENT, "message");
        response.setMessage(null);
        assertEquals("", response.getMessage());
    }

    @Test
    public void copyConstructorCopiesEveryField() {
        Response original = new Response(Status.ERROR, "message", "statusMessage", "error", true);

        Response copy = new Response(original);

        assertEquals(Status.ERROR, copy.getStatus());
        assertEquals("message", copy.getMessage());
        assertEquals("statusMessage", copy.getStatusMessage());
        assertEquals("error", copy.getError());
        assertTrue(copy.isValidate());
        assertFalse(new Response(new Response(Status.SENT, "message", "statusMessage", "error", false)).isValidate());
    }

    @Test
    public void equalsComparesStatusMessageStatusMessageAndError() {
        Response base = new Response(Status.SENT, "message", "statusMessage", "error");

        assertTrue(base.equals(new Response(Status.SENT, "message", "statusMessage", "error")));
        assertFalse(base.equals(new Response(Status.ERROR, "message", "statusMessage", "error")));
        assertFalse(base.equals(new Response(Status.SENT, "other", "statusMessage", "error")));
        assertFalse(base.equals(new Response(Status.SENT, "message", "other", "error")));
        assertFalse(base.equals(new Response(Status.SENT, "message", "statusMessage", "other")));
    }

    @Test
    public void equalsIgnoresValidate() {
        Response validated = new Response(Status.SENT, "message", "statusMessage", "error", true);
        Response notValidated = new Response(Status.SENT, "message", "statusMessage", "error", false);

        assertTrue(validated.equals(notValidated));
    }

    @Test
    public void equalsIsFalseForAnObjectThatIsNotAResponse() {
        assertFalse(new Response(Status.SENT, "message").equals("message"));
        assertFalse(new Response(Status.SENT, "message").equals(null));
    }

    @Test
    public void toStringIsTheStatusAloneWhenThereIsNoStatusMessage() {
        assertEquals("SENT", new Response(Status.SENT, "message").toString());
    }

    @Test
    public void toStringAppendsTheStatusMessage() {
        assertEquals("ERROR: connection refused", new Response(Status.ERROR, "message", "connection refused").toString());
    }
}
