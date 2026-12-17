// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.util.xstream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import org.junit.Before;
import org.junit.Test;

public class Base64StringConverterTest {

    public static class Holder {
        public String value;
    }

    private static final String TEXT = "h\u00e9llo \u2713";

    private XStreamSerializer serializer;

    @Before
    public void registerConverter() {
        serializer = new XStreamSerializer();
        serializer.getXStream().alias("holder", Holder.class);
        serializer.getXStream().registerLocalConverter(Holder.class, "value", new Base64StringConverter());
    }

    private Holder holder(String value) {
        Holder holder = new Holder();
        holder.value = value;
        return holder;
    }

    @Test
    public void marshalWritesBase64EncodedUtf8WithEncodingAttribute() {
        String xml = serializer.serialize(holder(TEXT));

        String expected = Base64.getEncoder().encodeToString(TEXT.getBytes(StandardCharsets.UTF_8));
        assertTrue(xml, xml.contains("<value encoding=\"base64\">" + expected + "</value>"));
    }

    @Test
    public void roundTripsNonAsciiText() {
        Holder result = (Holder) serializer.deserialize(serializer.serialize(holder(TEXT)), Holder.class);

        assertEquals(TEXT, result.value);
    }

    @Test
    public void unmarshalWithoutEncodingAttributeReturnsPlainText() {
        String xml = holderXml("<value>plain text</value>");

        Holder result = (Holder) serializer.deserialize(xml, Holder.class);

        assertEquals("plain text", result.value);
    }

    private String holderXml(String valueElement) {
        return "<holder>" + valueElement + "</holder>";
    }

    @Test
    public void unmarshalTreatsEncodingAttributeCaseInsensitively() {
        String encoded = Base64.getEncoder().encodeToString("decoded".getBytes(StandardCharsets.UTF_8));
        String xml = holderXml("<value encoding=\"BASE64\">" + encoded + "</value>");

        Holder result = (Holder) serializer.deserialize(xml, Holder.class);

        assertEquals("decoded", result.value);
    }

    @Test
    public void convertsOnlyString() {
        Base64StringConverter converter = new Base64StringConverter();

        assertTrue(converter.canConvert(String.class));
        assertFalse(converter.canConvert(Object.class));
    }
}
