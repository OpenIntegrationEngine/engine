// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.model.message.attachment;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class AttachmentTest {

    @Test
    public void attachmentWithoutEncryptionHeaderIsNotEncrypted() {
        assertFalse(new Attachment("id", new byte[] { 1 }, "text/plain").isEncrypted());
        assertFalse(new Attachment("id", new byte[] { 1 }, "text/plain", null).isEncrypted());
    }

    @Test
    public void attachmentWithEncryptionHeaderIsEncrypted() {
        assertTrue(new Attachment("id", new byte[] { 1 }, "text/plain", "header").isEncrypted());
    }

    @Test
    public void attachmentIdIsWrappedAsAttachReplacementToken() {
        assertEquals("${ATTACH:abc-123}", new Attachment("abc-123", new byte[] { 1 }, "text/plain").getAttachmentId());
    }
}
