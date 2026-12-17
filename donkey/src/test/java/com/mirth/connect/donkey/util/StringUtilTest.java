// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.util;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import java.nio.charset.Charset;
import java.util.Arrays;

import org.junit.Test;

public class StringUtilTest {

    private static String repeat(char c, int count) {
        char[] chars = new char[count];
        Arrays.fill(chars, c);
        return new String(chars);
    }

    private static void assertMatchesGetBytes(String input, String charset) {
        assertArrayEquals(charset, input.getBytes(Charset.forName(charset)), StringUtil.getBytesUncheckedChunked(input, charset));
    }

    @Test
    public void getBytesUncheckedChunkedMatchesGetBytesForEmptyString() {
        assertMatchesGetBytes("", "UTF-8");
    }

    @Test
    public void getBytesUncheckedChunkedMatchesGetBytesForAscii() {
        assertMatchesGetBytes("hello world", "UTF-8");
    }

    @Test
    public void getBytesUncheckedChunkedEncodesMultiByteCharactersInUtf8() {
        assertMatchesGetBytes("h\u00e9llo \u20ac\uD83D\uDE00", "UTF-8");
    }

    @Test
    public void getBytesUncheckedChunkedHonoursTheRequestedCharset() {
        String input = "h\u00e9llo";

        assertArrayEquals(new byte[] { 'h', (byte) 0xE9, 'l', 'l', 'o' }, StringUtil.getBytesUncheckedChunked(input, "ISO-8859-1"));
    }

    @Test
    public void getBytesUncheckedChunkedMatchesGetBytesAcrossTheChunkBoundary() {
        String input = repeat('a', 1000001);

        assertMatchesGetBytes(input, "UTF-8");
    }

    @Test
    public void getBytesUncheckedChunkedMatchesGetBytesForMultiByteTextAcrossTheChunkBoundary() {
        String input = repeat('\u00e9', 1000001);

        assertMatchesGetBytes(input, "UTF-8");
    }

    @Test(expected = IllegalStateException.class)
    public void getBytesUncheckedChunkedRejectsUnknownCharset() {
        StringUtil.getBytesUncheckedChunked("abc", "NO-SUCH-CHARSET");
    }

    @Test
    public void indexOfFindsMatchAtOrAfterStartPosition() {
        assertEquals(1, StringUtil.indexOf("abcabc", "bc", 0, 6));
        assertEquals(1, StringUtil.indexOf("abcabc", "bc", 1, 6));
        assertEquals(4, StringUtil.indexOf("abcabc", "bc", 2, 6));
    }

    @Test
    public void indexOfRequiresEveryCharacterOfTheSearchToMatch() {
        assertEquals(3, StringUtil.indexOf("abxabc", "abc", 0, 6));
    }

    @Test
    public void indexOfReturnsMinusOneWhenNotFound() {
        assertEquals(-1, StringUtil.indexOf("abcabc", "xyz", 0, 6));
    }

    @Test
    public void indexOfReturnsMinusOneWhenStartIsNotBeforeEnd() {
        assertEquals(-1, StringUtil.indexOf("abcabc", "bc", 4, 4));
        assertEquals(-1, StringUtil.indexOf("abcabc", "bc", 5, 2));
    }

    @Test
    public void indexOfIgnoresMatchesStartingAtOrAfterEndPos() {
        assertEquals(-1, StringUtil.indexOf("abcd", "cd", 0, 2));
    }

    @Test
    public void indexOfReturnsMinusOneWhenSearchIsLongerThanString() {
        assertEquals(-1, StringUtil.indexOf("ab", "abc", 0, 2));
    }
}
