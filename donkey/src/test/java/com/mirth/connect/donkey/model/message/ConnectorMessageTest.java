// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.model.message;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

public class ConnectorMessageTest {

    private static MessageContent contentOf(ContentType type) {
        return new MessageContent("channel", 1L, 0, type, "content", "RAW", false);
    }

    // Same order as ContentType.getMessageTypes()
    private static MessageContent[] namedGetters(ConnectorMessage message) {
        return new MessageContent[] { message.getRaw(), message.getProcessedRaw(), message.getTransformed(), message.getEncoded(), message.getSent(), message.getResponse(), message.getResponseTransformed(), message.getProcessedResponse() };
    }

    @Test
    public void setMessageContentStoresEachTypeInItsOwnSlot() {
        ContentType[] types = ContentType.getMessageTypes();

        for (int i = 0; i < types.length; i++) {
            ConnectorMessage message = new ConnectorMessage();
            MessageContent content = contentOf(types[i]);

            message.setMessageContent(content);

            MessageContent[] slots = namedGetters(message);
            for (int j = 0; j < types.length; j++) {
                MessageContent expected = (i == j) ? content : null;
                assertSame("setting " + types[i] + ", slot " + types[j], expected, slots[j]);
            }
            assertSame(types[i].toString(), content, message.getMessageContent(types[i]));
        }
    }

    @Test
    public void getMessageContentReturnsNullForMapAndErrorTypes() {
        ConnectorMessage message = new ConnectorMessage();
        for (ContentType type : ContentType.getMessageTypes()) {
            message.setMessageContent(contentOf(type));
        }

        for (ContentType type : ContentType.getMapTypes()) {
            assertNull(type.toString(), message.getMessageContent(type));
        }
        for (ContentType type : ContentType.getErrorTypes()) {
            assertNull(type.toString(), message.getMessageContent(type));
        }
    }

    @Test
    public void setMessageContentRejectsNonMessageTypeAndNamesItsCode() {
        ConnectorMessage message = new ConnectorMessage();

        try {
            message.setMessageContent(contentOf(ContentType.CHANNEL_MAP));
            fail("expected RuntimeException");
        } catch (RuntimeException e) {
            assertTrue(e.getMessage(), e.getMessage().contains(String.valueOf(ContentType.CHANNEL_MAP.getContentTypeCode())));
        }
    }

    @Test
    public void settingEachErrorSetsItsOwnErrorCodeBit() {
        ConnectorMessage processing = new ConnectorMessage();
        processing.setProcessingError("e");
        assertEquals(1, processing.getErrorCode());

        ConnectorMessage postProcessor = new ConnectorMessage();
        postProcessor.setPostProcessorError("e");
        assertEquals(2, postProcessor.getErrorCode());

        ConnectorMessage response = new ConnectorMessage();
        response.setResponseError("e");
        assertEquals(4, response.getErrorCode());
    }

    @Test
    public void clearingAnErrorClearsOnlyItsBit() {
        ConnectorMessage message = new ConnectorMessage();
        message.setProcessingError("e");
        message.setPostProcessorError("e");
        message.setResponseError("e");
        assertEquals(7, message.getErrorCode());

        message.setPostProcessorError(null);

        assertEquals(5, message.getErrorCode());
        assertTrue(message.containsError(ContentType.PROCESSING_ERROR));
        assertFalse(message.containsError(ContentType.POSTPROCESSOR_ERROR));
        assertTrue(message.containsError(ContentType.RESPONSE_ERROR));
    }

    @Test
    public void containsErrorIsFalseForNonErrorTypesEvenWhenAllErrorsAreSet() {
        ConnectorMessage message = new ConnectorMessage();
        message.setProcessingError("e");
        message.setPostProcessorError("e");
        message.setResponseError("e");

        for (ContentType type : ContentType.getMessageTypes()) {
            assertFalse(type.toString(), message.containsError(type));
        }
        for (ContentType type : ContentType.getMapTypes()) {
            assertFalse(type.toString(), message.containsError(type));
        }
    }

    @Test
    public void containsErrorHonoursAnErrorCodeLoadedFromTheDatabase() {
        ConnectorMessage message = new ConnectorMessage();

        message.setErrorCode(6);

        assertFalse(message.containsError(ContentType.PROCESSING_ERROR));
        assertTrue(message.containsError(ContentType.POSTPROCESSOR_ERROR));
        assertTrue(message.containsError(ContentType.RESPONSE_ERROR));
    }

    @Test
    public void eachMapIsStoredInItsOwnMapContent() {
        ConnectorMessage message = new ConnectorMessage();
        Map<String, Object> source = new HashMap<String, Object>();
        Map<String, Object> channel = new HashMap<String, Object>();
        Map<String, Object> connector = new HashMap<String, Object>();
        Map<String, Object> response = new HashMap<String, Object>();

        message.setSourceMap(source);
        message.setChannelMap(channel);
        message.setConnectorMap(connector);
        message.setResponseMap(response);

        assertSame(source, message.getSourceMapContent().getMap());
        assertSame(channel, message.getChannelMapContent().getMap());
        assertSame(connector, message.getConnectorMapContent().getMap());
        assertSame(response, message.getResponseMapContent().getMap());
        assertSame(source, message.getSourceMap());
        assertSame(channel, message.getChannelMap());
        assertSame(connector, message.getConnectorMap());
        assertSame(response, message.getResponseMap());
    }
}
