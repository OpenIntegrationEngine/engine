// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.util.xstream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.awt.Color;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.junit.Test;

import com.mirth.connect.donkey.model.channel.CronProperty;
import com.thoughtworks.xstream.XStream;
import com.thoughtworks.xstream.converters.ConversionException;
import com.thoughtworks.xstream.mapper.MapperWrapper;
import com.thoughtworks.xstream.security.ForbiddenClassException;

public class XStreamSerializerTest {

    public static class Pojo {
        public String name;
        public int count;
        public Pojo child;
    }

    private final XStreamSerializer serializer = new XStreamSerializer();

    @SuppressWarnings("unchecked")
    private <T> T roundTrip(T value) {
        return (T) serializer.deserialize(serializer.serialize(value), Object.class);
    }

    @Test
    public void roundTripsMapWithStringIntegerAndNullValues() {
        Map<String, Object> map = new HashMap<String, Object>();
        map.put("s", "text");
        map.put("i", 42);
        map.put("n", null);

        Map<String, Object> result = roundTrip(map);

        assertEquals(map, result);
    }

    @Test
    public void roundTripsAllowedAwtColor() {
        assertEquals(new Color(10, 20, 30), roundTrip(new Color(10, 20, 30)));
    }

    @Test
    public void roundTripsPojoInAllowedPackage() {
        Pojo pojo = new Pojo();
        pojo.name = "parent";
        pojo.count = 3;
        pojo.child = new Pojo();
        pojo.child.name = "kid";

        Pojo result = roundTrip(pojo);

        assertEquals("parent", result.name);
        assertEquals(3, result.count);
        assertEquals("kid", result.child.name);
        assertNull(result.child.child);
    }

    @Test
    public void serializesAnnotatedClassUnderItsAlias() {
        assertTrue(serializer.serialize(new CronProperty("d", "0 * * * * ?")).startsWith("<cronProperty>"));
    }

    @Test
    public void getClassResolvesRootElementType() {
        assertEquals(String.class, serializer.getClass("<string>x</string>"));
    }

    @Test(expected = SerializerException.class)
    public void getClassThrowsForUnknownElement() {
        serializer.getClass("<com.example.Missing/>");
    }

    @Test(expected = SerializerException.class)
    public void deserializeThrowsForMalformedXml() {
        serializer.deserialize("<a", Object.class);
    }

    @Test
    public void deserializeRejectsTypesOutsideTheAllowList() {
        try {
            serializer.deserialize("<com.mirth.connect.donkey.server.channel.Statistics/>", Object.class);
            fail("expected SerializerException");
        } catch (SerializerException e) {
            Throwable cause = e;
            while (cause != null && !(cause instanceof ForbiddenClassException)) {
                cause = cause.getCause();
            }
            assertTrue("ForbiddenClassException in cause chain", cause != null);
        }
    }

    @Test
    public void noReferencesModeSerializesSharedObjectAsTwoCopies() {
        Pojo shared = new Pojo();
        shared.name = "shared";
        List<Pojo> list = new ArrayList<Pojo>();
        list.add(shared);
        list.add(shared);

        List<Pojo> result = roundTrip(list);

        assertEquals(2, result.size());
        assertNotSame(result.get(0), result.get(1));
        assertEquals("shared", result.get(0).name);
        assertEquals("shared", result.get(1).name);
    }

    @Test
    public void noReferencesModeRejectsSelfContainingList() {
        List<Object> list = new ArrayList<Object>();
        list.add(list);

        try {
            serializer.serialize(list);
            fail("expected SerializerException");
        } catch (SerializerException e) {
            assertTrue(e.getCause() instanceof ConversionException);
        }
    }

    @Test
    public void roundTripsConcurrentHashMap() {
        ConcurrentHashMap<String, String> map = new ConcurrentHashMap<String, String>();
        map.put("k1", "v1");
        map.put("k2", "v2");

        String xml = serializer.serialize(map);
        Object result = serializer.deserialize(xml, ConcurrentHashMap.class);

        assertEquals(ConcurrentHashMap.class, result.getClass());
        assertEquals(map, result);
    }

    @Test
    public void concurrentHashMapConverterConvertsOnlyConcurrentHashMap() {
        ConcurrentHashMapConverter converter = new ConcurrentHashMapConverter(serializer.getXStream().getMapper());

        assertTrue(converter.canConvert(ConcurrentHashMap.class));
        assertFalse(converter.canConvert(HashMap.class));
    }

    @Test
    public void mapperWrapperIsAppliedToSerializationAndDeserialization() {
        DonkeyMapperWrapper wrapper = new DonkeyMapperWrapper() {
            @Override
            public MapperWrapper wrapMapper(MapperWrapper next) {
                return new MapperWrapper(next) {
                    @Override
                    public String serializedClass(Class type) {
                        return type == Pojo.class ? "renamed" : super.serializedClass(type);
                    }

                    @Override
                    public Class realClass(String elementName) {
                        return "renamed".equals(elementName) ? Pojo.class : super.realClass(elementName);
                    }
                };
            }
        };
        XStreamSerializer wrapped = new XStreamSerializer(XStream.NO_REFERENCES, wrapper, null);
        Pojo pojo = new Pojo();
        pojo.name = "n";

        String xml = wrapped.serialize(pojo);
        Pojo result = (Pojo) wrapped.deserialize(xml, Pojo.class);

        assertTrue(xml, xml.startsWith("<renamed"));
        assertEquals("n", result.name);
    }

    @Test
    public void classLoaderIsUsedToResolveClassNames() {
        final List<String> requested = new ArrayList<String>();
        ClassLoader recording = new ClassLoader(getClass().getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                requested.add(name);
                return super.loadClass(name, resolve);
            }
        };
        XStreamSerializer custom = new XStreamSerializer(XStream.NO_REFERENCES, null, recording);
        String xml = serializer.serialize(new Pojo());

        Object result = custom.deserialize(xml, Pojo.class);

        assertEquals(Pojo.class, result.getClass());
        assertSame(recording, custom.getClassLoader());
        assertTrue(requested.toString(), requested.contains(Pojo.class.getName()));
    }
}
