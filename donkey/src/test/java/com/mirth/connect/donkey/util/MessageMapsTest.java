// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

import com.mirth.connect.donkey.model.message.ConnectorMessage;

public class MessageMapsTest {

    private final MessageMaps messageMaps = new MessageMaps();

    private static Map<String, Object> map(String key, Object value) {
        Map<String, Object> map = new HashMap<String, Object>();
        map.put(key, value);
        return map;
    }

    private static ConnectorMessage messageWithKeyInAllMaps() {
        ConnectorMessage message = new ConnectorMessage();
        message.setResponseMap(map("k", "response"));
        message.setConnectorMap(map("k", "connector"));
        message.setChannelMap(map("k", "channel"));
        message.setSourceMap(map("k", "source"));
        return message;
    }

    @Test
    public void getSearchesResponseThenConnectorThenChannelThenSourceMap() {
        ConnectorMessage message = messageWithKeyInAllMaps();

        assertEquals("response", messageMaps.get("k", message));
        message.getResponseMap().remove("k");
        assertEquals("connector", messageMaps.get("k", message));
        message.getConnectorMap().remove("k");
        assertEquals("channel", messageMaps.get("k", message));
        message.getChannelMap().remove("k");
        assertEquals("source", messageMaps.get("k", message));
        message.getSourceMap().remove("k");
        assertNull(messageMaps.get("k", message));
    }

    @Test
    public void getWithoutResponseMapSkipsIt() {
        ConnectorMessage message = messageWithKeyInAllMaps();

        assertEquals("connector", messageMaps.get("k", message, false));
        assertEquals("response", messageMaps.get("k", message, true));
    }

    @Test
    public void getWithoutResponseMapReturnsNullWhenOnlyResponseMapHasKey() {
        ConnectorMessage message = new ConnectorMessage();
        message.setResponseMap(map("k", "response"));

        assertNull(messageMaps.get("k", message, false));
    }

    @Test
    public void getSkipsNullMaps() {
        ConnectorMessage message = new ConnectorMessage();
        message.setResponseMap(null);
        message.setConnectorMap(null);
        message.setChannelMap(null);
        message.setSourceMap(map("k", "source"));

        assertEquals("source", messageMaps.get("k", message));
        assertNull(messageMaps.get("missing", message));
    }

    @Test
    public void getReturnsNullForNullConnectorMessage() {
        assertNull(messageMaps.get("k", null));
    }

    @Test
    public void getReturnsNullForMissingKey() {
        assertNull(messageMaps.get("missing", messageWithKeyInAllMaps()));
    }

    @Test
    public void getReturnsNullValueWhenNearestMapHoldsKeyWithNullValue() {
        ConnectorMessage message = messageWithKeyInAllMaps();
        message.setResponseMap(map("k", null));

        assertNull(messageMaps.get("k", message));
    }
}
