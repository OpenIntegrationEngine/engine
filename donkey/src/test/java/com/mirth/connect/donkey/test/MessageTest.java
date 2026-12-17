// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: 2026 Giovanni Giannola <giogiannola@globalesm.com>

package com.mirth.connect.donkey.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import java.util.Calendar;
import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

import com.mirth.connect.donkey.model.message.ConnectorMessage;
import com.mirth.connect.donkey.model.message.ContentType;
import com.mirth.connect.donkey.model.message.Message;
import com.mirth.connect.donkey.model.message.MessageContent;
import com.mirth.connect.donkey.model.message.Status;

public class MessageTest {

    private static final String CHANNEL_ID = "test-channel-id";
    private static final String CHANNEL_NAME = "Test Channel";
    private static final String SERVER_ID = "test-server-id";
    private static final long MESSAGE_ID = 1L;

    /**
     * Regression test for issue #309: the channelName variable was not available in the
     * Postprocessor script because the merged connector message (used to build the postprocessor
     * scope) never had its channelName populated.
     */
    @Test
    public void mergedConnectorMessageInheritsChannelNameFromSourceConnectorMessage() {
        Calendar receivedDate = Calendar.getInstance();

        Message message = new Message();
        message.setMessageId(MESSAGE_ID);
        message.setChannelId(CHANNEL_ID);
        message.setServerId(SERVER_ID);
        message.setReceivedDate(receivedDate);

        ConnectorMessage sourceConnectorMessage = new ConnectorMessage(CHANNEL_ID, CHANNEL_NAME, MESSAGE_ID, 0, SERVER_ID, receivedDate, Status.RECEIVED);
        message.getConnectorMessages().put(0, sourceConnectorMessage);

        assertEquals(CHANNEL_NAME, message.getMergedConnectorMessage().getChannelName());
    }

    /**
     * When the Message itself carries a channelName, it should be propagated to the merged
     * connector message even if (theoretically) the source connector message did not have one.
     */
    @Test
    public void mergedConnectorMessageUsesMessageChannelNameWhenSet() {
        Calendar receivedDate = Calendar.getInstance();

        Message message = new Message();
        message.setMessageId(MESSAGE_ID);
        message.setChannelId(CHANNEL_ID);
        message.setChannelName(CHANNEL_NAME);
        message.setServerId(SERVER_ID);
        message.setReceivedDate(receivedDate);

        ConnectorMessage sourceConnectorMessage = new ConnectorMessage(CHANNEL_ID, null, MESSAGE_ID, 0, SERVER_ID, receivedDate, Status.RECEIVED);
        message.getConnectorMessages().put(0, sourceConnectorMessage);

        assertEquals(CHANNEL_NAME, message.getMergedConnectorMessage().getChannelName());
    }

    /**
     * With no channel name available anywhere, the merged connector message channelName stays null
     * (i.e. the fix does not fabricate a value).
     */
    @Test
    public void mergedConnectorMessageChannelNameNullWhenUnavailable() {
        Calendar receivedDate = Calendar.getInstance();

        Message message = new Message();
        message.setMessageId(MESSAGE_ID);
        message.setChannelId(CHANNEL_ID);
        message.setServerId(SERVER_ID);
        message.setReceivedDate(receivedDate);

        ConnectorMessage sourceConnectorMessage = new ConnectorMessage(CHANNEL_ID, null, MESSAGE_ID, 0, SERVER_ID, receivedDate, Status.RECEIVED);
        message.getConnectorMessages().put(0, sourceConnectorMessage);

        assertNull(message.getMergedConnectorMessage().getChannelName());
    }

    private Message newMessage(Calendar receivedDate) {
        Message message = new Message();
        message.setMessageId(MESSAGE_ID);
        message.setChannelId(CHANNEL_ID);
        message.setServerId(SERVER_ID);
        message.setReceivedDate(receivedDate);
        return message;
    }

    private ConnectorMessage newConnectorMessage(int metaDataId, int chainId, int orderId, Calendar receivedDate) {
        ConnectorMessage connectorMessage = new ConnectorMessage(CHANNEL_ID, CHANNEL_NAME, MESSAGE_ID, metaDataId, SERVER_ID, receivedDate, Status.RECEIVED);
        connectorMessage.setChainId(chainId);
        connectorMessage.setOrderId(orderId);
        return connectorMessage;
    }

    private Map<String, Object> mapOf(String... keysAndValues) {
        Map<String, Object> map = new HashMap<String, Object>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            map.put(keysAndValues[i], keysAndValues[i + 1]);
        }
        return map;
    }

    @Test
    public void mergedConnectorMessageTakesIdentityFromMessageAndRawContentFromSource() {
        Calendar receivedDate = Calendar.getInstance();
        Message message = newMessage(receivedDate);
        ConnectorMessage source = new ConnectorMessage("other-channel-id", CHANNEL_NAME, 2L, 0, "other-server-id", Calendar.getInstance(), Status.RECEIVED);
        MessageContent raw = new MessageContent(CHANNEL_ID, MESSAGE_ID, 0, ContentType.RAW, "raw", "HL7V2", false);
        MessageContent processedRaw = new MessageContent(CHANNEL_ID, MESSAGE_ID, 0, ContentType.PROCESSED_RAW, "processed", "HL7V2", false);
        source.setRaw(raw);
        source.setProcessedRaw(processedRaw);
        message.getConnectorMessages().put(0, source);

        ConnectorMessage merged = message.getMergedConnectorMessage();

        assertEquals(CHANNEL_ID, merged.getChannelId());
        assertEquals(MESSAGE_ID, merged.getMessageId());
        assertEquals(SERVER_ID, merged.getServerId());
        assertSame(receivedDate, merged.getReceivedDate());
        assertSame(raw, merged.getRaw());
        assertSame(processedRaw, merged.getProcessedRaw());
    }

    @Test
    public void mergedConnectorMessageTakesSourceMapFromSourceConnector() {
        Calendar receivedDate = Calendar.getInstance();
        Message message = newMessage(receivedDate);
        ConnectorMessage source = newConnectorMessage(0, 0, 0, receivedDate);
        ConnectorMessage destination = newConnectorMessage(1, 1, 0, receivedDate);
        Map<String, Object> sourceMap = mapOf("from", "source");
        source.setSourceMap(sourceMap);
        destination.setSourceMap(mapOf("from", "destination"));
        message.getConnectorMessages().put(0, source);
        message.getConnectorMessages().put(1, destination);

        assertSame(sourceMap, message.getMergedConnectorMessage().getSourceMap());
    }

    @Test
    public void mergedConnectorMessageTakesSourceMapFromFirstDestinationWhenThereIsNoSourceConnector() {
        Calendar receivedDate = Calendar.getInstance();
        Message message = newMessage(receivedDate);
        ConnectorMessage first = newConnectorMessage(3, 1, 0, receivedDate);
        ConnectorMessage second = newConnectorMessage(1, 1, 1, receivedDate);
        ConnectorMessage third = newConnectorMessage(2, 2, 0, receivedDate);
        Map<String, Object> firstSourceMap = mapOf("from", "first");
        first.setSourceMap(firstSourceMap);
        second.setSourceMap(mapOf("from", "second"));
        third.setSourceMap(mapOf("from", "third"));
        message.getConnectorMessages().put(2, third);
        message.getConnectorMessages().put(1, second);
        message.getConnectorMessages().put(3, first);

        assertSame(firstSourceMap, message.getMergedConnectorMessage().getSourceMap());
    }

    @Test
    public void mergedConnectorMessageMergesMapsInChainThenOrderRegardlessOfInsertionOrder() {
        Calendar receivedDate = Calendar.getInstance();
        Message message = newMessage(receivedDate);
        ConnectorMessage source = newConnectorMessage(0, 0, 0, receivedDate);
        ConnectorMessage first = newConnectorMessage(3, 1, 0, receivedDate);
        ConnectorMessage second = newConnectorMessage(1, 1, 1, receivedDate);
        ConnectorMessage third = newConnectorMessage(2, 2, 0, receivedDate);

        source.setChannelMap(mapOf("key", "source", "sourceOnly", "source"));
        first.setChannelMap(mapOf("key", "first", "chainKey", "first"));
        second.setChannelMap(mapOf("key", "second", "chainKey", "second"));
        third.setChannelMap(mapOf("key", "third"));

        source.setResponseMap(mapOf("key", "source", "sourceOnly", "source"));
        first.setResponseMap(mapOf("key", "first", "chainKey", "first"));
        second.setResponseMap(mapOf("key", "second", "chainKey", "second"));
        third.setResponseMap(mapOf("key", "third"));

        message.getConnectorMessages().put(2, third);
        message.getConnectorMessages().put(1, second);
        message.getConnectorMessages().put(0, source);
        message.getConnectorMessages().put(3, first);

        ConnectorMessage merged = message.getMergedConnectorMessage();

        assertEquals("third", merged.getChannelMap().get("key"));
        assertEquals("second", merged.getChannelMap().get("chainKey"));
        assertEquals("source", merged.getChannelMap().get("sourceOnly"));
        assertEquals("third", merged.getResponseMap().get("key"));
        assertEquals("second", merged.getResponseMap().get("chainKey"));
        assertEquals("source", merged.getResponseMap().get("sourceOnly"));
    }

    @Test
    public void mergedConnectorMessageIsTheSameInstanceOnEachCall() {
        Calendar receivedDate = Calendar.getInstance();
        Message message = newMessage(receivedDate);
        message.getConnectorMessages().put(0, newConnectorMessage(0, 0, 0, receivedDate));

        // The postprocessor writes to this instance's maps, and receivers read them afterwards.
        assertSame(message.getMergedConnectorMessage(), message.getMergedConnectorMessage());
    }
}
