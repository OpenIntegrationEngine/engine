/*
 * Copyright (c) Mirth Corporation. All rights reserved.
 * 
 * http://www.mirthcorp.com
 * 
 * The software in this package is published under the terms of the MPL license a copy of which has
 * been included with this distribution in the LICENSE.txt file.
 */

package com.mirth.connect.server.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import java.net.Socket;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import org.junit.BeforeClass;
import org.junit.Test;

import com.mirth.connect.client.core.Version;
import com.mirth.connect.donkey.model.message.ContentType;
import com.mirth.connect.donkey.model.message.MessageContent;
import com.mirth.connect.donkey.util.DonkeyElement;
import com.mirth.connect.donkey.util.MapUtil;
import com.mirth.connect.model.converters.ObjectXMLSerializer;
import com.mirth.connect.server.userutil.DatabaseConnection;
import com.mirth.connect.server.userutil.DatabaseConnectionFactory;

public class MapUtilTest {

    @BeforeClass
    public static void setup() {
        try {
            ObjectXMLSerializer.getInstance().init(Version.getLatest().toString());
        } catch (Exception e) {
            // Ignore if it has already been initialized
        }
    }

    @Test
    public void testSerializableValue() throws Exception {
        Map<String, Object> map = new HashMap<String, Object>();

        MessageContent messageContent = new MessageContent(UUID.randomUUID().toString(), 1, 0, ContentType.RAW, "test", "RAW", false);
        map.put("test", messageContent);

        String result = MapUtil.serializeMap(ObjectXMLSerializer.getInstance(), map);

        DonkeyElement resultElement = new DonkeyElement(result);
        DonkeyElement entry = resultElement.getChildElement("entry");
        assertEquals("string", entry.getChildElements().get(0).getNodeName());
        assertEquals("test", entry.getChildElements().get(0).getTextContent());
        assertEquals(MessageContent.class.getName(), entry.getChildElements().get(1).getNodeName());
    }

    @Test
    public void testNonSerializableValue() throws Exception {
        Map<String, Object> map = new HashMap<String, Object>();

        Socket socket = new Socket();
        map.put("socket", socket);

        String result = MapUtil.serializeMap(ObjectXMLSerializer.getInstance(), map);

        DonkeyElement resultElement = new DonkeyElement(result);
        DonkeyElement entry = resultElement.getChildElement("entry");
        assertEquals("string", entry.getChildElements().get(0).getNodeName());
        assertEquals("socket", entry.getChildElements().get(0).getTextContent());
        assertEquals("string", entry.getChildElements().get(1).getNodeName());
        assertEquals(socket.toString(), entry.getChildElements().get(1).getTextContent());
    }

    @Test
    public void testNonSerializableValue2() throws Exception {
        Map<String, Object> map = new HashMap<String, Object>();

        String databaseUrl = "jdbc:derby:memory:MapUtilTestDB-" + UUID.randomUUID();
        DatabaseConnection dbConn = new DatabaseConnectionFactory(null).createDatabaseConnection("org.apache.derby.jdbc.EmbeddedDriver", databaseUrl + ";create=true");
        try {
            map.put("dbConn", dbConn);

            String result = MapUtil.serializeMap(ObjectXMLSerializer.getInstance(), map);

            DonkeyElement resultElement = new DonkeyElement(result);
            DonkeyElement entry = resultElement.getChildElement("entry");
            assertEquals("string", entry.getChildElements().get(0).getNodeName());
            assertEquals("dbConn", entry.getChildElements().get(0).getTextContent());
            assertEquals("string", entry.getChildElements().get(1).getNodeName());
            assertEquals(dbConn.toString(), entry.getChildElements().get(1).getTextContent());
        } finally {
            dbConn.close();
            try {
                DriverManager.getConnection(databaseUrl + ";drop=true").close();
                fail("Dropping the Derby database should report SQLState 08006");
            } catch (SQLException e) {
                assertEquals("08006", e.getSQLState());
            }
        }
    }
}
