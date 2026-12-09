// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.model.message;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import com.mirth.connect.donkey.model.message.attachment.Attachment;

public class RawMessageTest {

    @Test
    public void stringConstructorsAreNotBinary() {
        assertFalse(new RawMessage("data").isBinary());
        assertFalse(new RawMessage("data", Arrays.asList(1)).isBinary());
        assertFalse(new RawMessage("data", Arrays.asList(1), new HashMap<String, Object>()).isBinary());
        assertFalse(new RawMessage("data", Arrays.asList(1), new HashMap<String, Object>(), new ArrayList<Attachment>()).isBinary());
    }

    @Test
    public void byteArrayConstructorsAreBinary() {
        byte[] data = new byte[] { 1 };

        assertTrue(new RawMessage(data).isBinary());
        assertTrue(new RawMessage(data, Arrays.asList(1)).isBinary());
        assertTrue(new RawMessage(data, Arrays.asList(1), new HashMap<String, Object>()).isBinary());
        assertTrue(new RawMessage(data, Arrays.asList(1), new HashMap<String, Object>(), new ArrayList<Attachment>()).isBinary());
    }

    @Test
    public void nullRawDataAndRawBytesAreReturnedAsEmpty() {
        assertEquals("", new RawMessage((String) null).getRawData());
        assertArrayEquals(new byte[0], new RawMessage((byte[]) null).getRawBytes());
    }

    @Test
    public void nullSourceMapLeavesAnEmptySourceMap() {
        for (RawMessage message : new RawMessage[] { new RawMessage("data", null, null), new RawMessage(new byte[] { 1 }, null, null) }) {
            assertNotNull(message.getSourceMap());
            assertTrue(message.getSourceMap().isEmpty());
        }
    }

    @Test
    public void constructorsKeepTheDataDestinationsAndAttachments() {
        byte[] bytes = new byte[] { 1 };
        List<Integer> destinations = Arrays.asList(1);
        List<Attachment> attachments = new ArrayList<Attachment>();

        RawMessage text = new RawMessage("data", destinations, null, attachments);
        assertEquals("data", text.getRawData());
        assertSame(destinations, text.getDestinationMetaDataIds());
        assertSame(attachments, text.getAttachments());

        RawMessage binary = new RawMessage(bytes, destinations, null, attachments);
        assertSame(bytes, binary.getRawBytes());
        assertSame(destinations, binary.getDestinationMetaDataIds());
        assertSame(attachments, binary.getAttachments());
    }

    @Test
    public void givenSourceMapIsUsedAsIs() {
        Map<String, Object> sourceMap = new HashMap<String, Object>();

        assertSame(sourceMap, new RawMessage("data", null, sourceMap).getSourceMap());
        assertSame(sourceMap, new RawMessage(new byte[] { 1 }, null, sourceMap).getSourceMap());
    }

    @Test
    public void clearMessageDropsContentButKeepsSourceMapAndDestinations() {
        Map<String, Object> sourceMap = new HashMap<String, Object>();
        List<Integer> destinations = Arrays.asList(1, 2);
        List<Attachment> attachments = new ArrayList<Attachment>();
        attachments.add(new Attachment("id", new byte[] { 1 }, "text/plain"));
        RawMessage message = new RawMessage("data", destinations, sourceMap, attachments);

        message.clearMessage();

        assertEquals("", message.getRawData());
        assertNull(message.getAttachments());
        assertSame(sourceMap, message.getSourceMap());
        assertSame(destinations, message.getDestinationMetaDataIds());
    }

    @Test
    public void clearMessageDropsRawBytes() {
        RawMessage message = new RawMessage(new byte[] { 1 });

        message.clearMessage();

        assertArrayEquals(new byte[0], message.getRawBytes());
    }
}
