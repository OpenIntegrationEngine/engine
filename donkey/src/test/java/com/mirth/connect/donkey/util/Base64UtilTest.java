// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.util;

import static org.junit.Assert.assertArrayEquals;

import java.io.IOException;
import java.util.Random;

import org.apache.commons.codec.binary.Base64;
import org.junit.Test;

public class Base64UtilTest {

    private static final int[] SIZES = { 0, 1, 56, 57, 58, 1000 };

    private static byte[] bytes(int size) {
        byte[] data = new byte[size];
        new Random(size).nextBytes(data);
        return data;
    }

    @Test
    public void decodeBase64AcceptsLineBrokenInput() throws IOException {
        for (int size : SIZES) {
            byte[] data = bytes(size);
            assertArrayEquals("size " + size, data, Base64Util.decodeBase64(Base64.encodeBase64Chunked(data)));
        }
    }

    @Test
    public void encodeBase64UnchunkedMatchesCommons() throws IOException {
        for (int size : SIZES) {
            byte[] data = bytes(size);
            assertArrayEquals("size " + size, Base64.encodeBase64(data), Base64Util.encodeBase64(data, false));
        }
    }

    @Test
    public void decodeBase64RoundTripsUnchunkedEncoding() throws IOException {
        for (int size : SIZES) {
            byte[] data = bytes(size);
            assertArrayEquals("size " + size, data, Base64Util.decodeBase64(Base64Util.encodeBase64(data, false)));
        }
    }

    @Test
    public void decodeBase64DecodesKnownValue() throws IOException {
        assertArrayEquals("hello".getBytes("US-ASCII"), Base64Util.decodeBase64("aGVsbG8=".getBytes("US-ASCII")));
    }
}
