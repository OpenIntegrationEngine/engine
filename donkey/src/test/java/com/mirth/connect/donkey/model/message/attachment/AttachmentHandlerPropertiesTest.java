// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.model.message.attachment;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Map;

import org.junit.Test;

import com.mirth.connect.donkey.util.DonkeyElement;

public class AttachmentHandlerPropertiesTest {

    private static AttachmentHandlerProperties propertiesOf(String className, String type, String key, String value) {
        AttachmentHandlerProperties properties = new AttachmentHandlerProperties(className, type);
        properties.getProperties().put(key, value);
        return properties;
    }

    private static String migratedClassName(String className) throws Exception {
        DonkeyElement element = new DonkeyElement("<attachmentProperties><className>" + className + "</className></attachmentProperties>");

        new AttachmentHandlerProperties(null, null).migrate3_4_0(element);

        return element.getChildElement("className").getTextContent();
    }

    @Test
    public void equalsComparesClassNameTypeAndProperties() {
        AttachmentHandlerProperties base = propertiesOf("class", "type", "key", "value");

        assertTrue(base.equals(propertiesOf("class", "type", "key", "value")));
        assertFalse(base.equals(propertiesOf("other", "type", "key", "value")));
        assertFalse(base.equals(propertiesOf("class", "other", "key", "value")));
        assertFalse(base.equals(propertiesOf("class", "type", "key", "other")));
    }

    @Test
    public void nullClassNamesAreEqual() {
        assertTrue(propertiesOf(null, "type", "key", "value").equals(propertiesOf(null, "type", "key", "value")));
    }

    @Test
    public void nullAndNonNullClassNamesAreNotEqual() {
        assertFalse(propertiesOf(null, "type", "key", "value").equals(propertiesOf("class", "type", "key", "value")));
        assertFalse(propertiesOf("class", "type", "key", "value").equals(propertiesOf(null, "type", "key", "value")));
    }

    @Test
    public void notEqualToNullOrAnotherType() {
        assertFalse(propertiesOf("class", "type", "key", "value").equals("class"));
        assertFalse(propertiesOf("class", "type", "key", "value").equals(null));
    }

    @Test
    public void purgedPropertiesContainOnlyTheType() {
        Map<String, Object> purged = propertiesOf("class", "type", "key", "value").getPurgedProperties();

        assertEquals(1, purged.size());
        assertEquals("type", purged.get("type"));
    }

    @Test
    public void migrate3_4_0RenamesEachOldHandlerToItsProvider() throws Exception {
        assertEquals("com.mirth.connect.server.attachments.dicom.DICOMAttachmentHandlerProvider", migratedClassName("com.mirth.connect.server.attachments.DICOMAttachmentHandler"));
        assertEquals("com.mirth.connect.server.attachments.javascript.JavaScriptAttachmentHandlerProvider", migratedClassName("com.mirth.connect.server.attachments.JavaScriptAttachmentHandler"));
        assertEquals("com.mirth.connect.server.attachments.passthru.PassthruAttachmentHandlerProvider", migratedClassName("com.mirth.connect.server.attachments.PassthruAttachmentHandler"));
        assertEquals("com.mirth.connect.server.attachments.regex.RegexAttachmentHandlerProvider", migratedClassName("com.mirth.connect.server.attachments.RegexAttachmentHandler"));
    }

    @Test
    public void migrate3_4_0LeavesOtherClassNamesUnchanged() throws Exception {
        assertEquals("com.example.CustomAttachmentHandler", migratedClassName("com.example.CustomAttachmentHandler"));
    }

    @Test
    public void migrate3_4_0DoesNothingWithoutAClassNameElement() throws Exception {
        DonkeyElement element = new DonkeyElement("<attachmentProperties><type>Regex</type></attachmentProperties>");

        new AttachmentHandlerProperties(null, null).migrate3_4_0(element);

        assertEquals(1, element.getChildElements().size());
        assertEquals("Regex", element.getChildElement("type").getTextContent());
    }
}
