// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.util.xstream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.HashMap;
import java.util.Properties;

import org.junit.Test;

public class PropertiesConverterTest {

    private final XStreamSerializer serializer = new XStreamSerializer();

    @Test
    public void serializesPropertiesSortedByKey() {
        Properties properties = new Properties();
        properties.setProperty("9", "y");
        properties.setProperty("10", "x");

        String xml = serializer.serialize(properties);

        int ten = xml.indexOf("<property name=\"10\">x</property>");
        int nine = xml.indexOf("<property name=\"9\">y</property>");
        assertTrue(ten >= 0);
        assertTrue(nine > ten);
    }

    @Test
    public void roundTripsProperties() {
        Properties properties = new Properties();
        properties.setProperty("host", "localhost");
        properties.setProperty("port", "6661");

        Object result = serializer.deserialize(serializer.serialize(properties), Properties.class);

        assertEquals(Properties.class, result.getClass());
        assertEquals(properties, result);
    }

    @Test
    public void roundTripsEmptyProperties() {
        Object result = serializer.deserialize(serializer.serialize(new Properties()), Properties.class);

        assertEquals(Properties.class, result.getClass());
        assertTrue(((Properties) result).isEmpty());
    }

    @Test
    public void convertsOnlyProperties() {
        PropertiesConverter converter = new PropertiesConverter();

        assertTrue(converter.canConvert(Properties.class));
        assertFalse(converter.canConvert(HashMap.class));
    }
}
