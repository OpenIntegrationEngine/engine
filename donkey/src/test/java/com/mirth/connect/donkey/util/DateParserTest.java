// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import java.util.Calendar;
import java.util.Date;
import java.util.GregorianCalendar;
import java.util.Locale;
import java.util.TimeZone;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.mirth.connect.donkey.util.DateParser.DateParserException;

public class DateParserTest {

    private static final TimeZone UTC = TimeZone.getTimeZone("UTC");

    private Locale originalLocale;
    private TimeZone originalTimeZone;

    @Before
    public void pinLocaleAndTimeZone() {
        originalLocale = Locale.getDefault();
        originalTimeZone = TimeZone.getDefault();
        Locale.setDefault(Locale.US);
        TimeZone.setDefault(UTC);
    }

    @After
    public void restoreLocaleAndTimeZone() {
        Locale.setDefault(originalLocale);
        TimeZone.setDefault(originalTimeZone);
    }

    private static long utc(int year, int month, int day, int hour, int minute, int second, int millis) {
        Calendar calendar = new GregorianCalendar(UTC);
        calendar.clear();
        calendar.set(year, month - 1, day, hour, minute, second);
        calendar.set(Calendar.MILLISECOND, millis);
        return calendar.getTimeInMillis();
    }

    private static void assertParsesTo(String text, long expectedMillis) throws Exception {
        assertEquals(text, expectedMillis, new DateParser().parse(text).getTimeInMillis());
    }

    @Test
    public void parse_dateTimeWithDotMilliseconds() throws Exception {
        assertParsesTo("2024-01-02 03:04:05.678", utc(2024, 1, 2, 3, 4, 5, 678));
    }

    @Test
    public void parse_dateTimeWithColonMilliseconds() throws Exception {
        assertParsesTo("2024-01-02 03:04:05:678", utc(2024, 1, 2, 3, 4, 5, 678));
    }

    @Test
    public void parse_dateTimeWithSeconds() throws Exception {
        assertParsesTo("2024-01-02 03:04:05", utc(2024, 1, 2, 3, 4, 5, 0));
    }

    @Test
    public void parse_dateTimeWithMinutes() throws Exception {
        assertParsesTo("2024-01-02 03:04", utc(2024, 1, 2, 3, 4, 0, 0));
    }

    @Test
    public void parse_dateOnlyForms() throws Exception {
        long expected = utc(2024, 1, 2, 0, 0, 0, 0);
        assertParsesTo("2024-01-02", expected);
        assertParsesTo("2024 01 02", expected);
        assertParsesTo("2024.01.02", expected);
    }

    @Test
    public void parse_dayMonthNameYearWithTime() throws Exception {
        assertParsesTo("02-Jan-2024 03:04:05", utc(2024, 1, 2, 3, 4, 5, 0));
        assertParsesTo("02-Jan-2024 03:04:05.678", utc(2024, 1, 2, 3, 4, 5, 678));
    }

    @Test
    public void parse_compactDigitForms() throws Exception {
        assertParsesTo("20240102030405678", utc(2024, 1, 2, 3, 4, 5, 678));
        assertParsesTo("20240102030405", utc(2024, 1, 2, 3, 4, 5, 0));
        assertParsesTo("202401020304", utc(2024, 1, 2, 3, 4, 0, 0));
    }

    @Test
    public void parse_timeOnlyForms_useTheEpochDate() throws Exception {
        assertParsesTo("03:04:05", utc(1970, 1, 1, 3, 4, 5, 0));
        assertParsesTo("03:04:05.678", utc(1970, 1, 1, 3, 4, 5, 678));
        assertParsesTo("03:04 PM", utc(1970, 1, 1, 15, 4, 0, 0));
    }

    @Test
    public void parse_javaDateToStringForms() throws Exception {
        assertParsesTo("Tue Jan 02 03:04:05 UTC 2024", utc(2024, 1, 2, 3, 4, 5, 0));
        assertParsesTo("Tue Jan 02 03:04:05.678 UTC 2024", utc(2024, 1, 2, 3, 4, 5, 678));
        assertParsesTo("Tue Jan 02 UTC 2024", utc(2024, 1, 2, 0, 0, 0, 0));
    }

    @Test
    public void parse_dateToString_roundTripsToTheSecond() throws Exception {
        Date date = new Date(utc(2024, 6, 15, 13, 14, 15, 999));

        assertEquals(utc(2024, 6, 15, 13, 14, 15, 0), new DateParser().parse(date.toString()).getTimeInMillis());
    }

    @Test
    public void parse_honoursTheZoneNameInTheText() throws Exception {
        assertParsesTo("Tue Jan 02 03:04:05 EST 2024", utc(2024, 1, 2, 8, 4, 5, 0));
    }

    @Test
    public void parse_unrecognizedText_throwsDateParserException() {
        for (String text : new String[] { "garbage", "" }) {
            try {
                new DateParser().parse(text);
                fail("expected DateParserException for '" + text + "'");
            } catch (DateParserException e) {
                assertEquals("Unrecognized date format", e.getMessage());
            }
        }
    }
}
