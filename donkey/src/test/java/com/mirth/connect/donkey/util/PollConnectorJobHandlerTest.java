// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Calendar;
import java.util.GregorianCalendar;
import java.util.Locale;
import java.util.TimeZone;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.quartz.JobKey;

import com.mirth.connect.donkey.model.channel.CronProperty;
import com.mirth.connect.donkey.model.channel.PollConnectorProperties;
import com.mirth.connect.donkey.model.channel.PollConnectorPropertiesAdvanced;
import com.mirth.connect.donkey.model.channel.PollingType;

public class PollConnectorJobHandlerTest {

    private static final String ID = "channel-id";

    private Locale originalLocale;
    private TimeZone originalTimeZone;

    private PollConnectorProperties properties;
    private PollConnectorPropertiesAdvanced advanced;

    @Before
    public void setUp() {
        originalLocale = Locale.getDefault();
        originalTimeZone = TimeZone.getDefault();
        Locale.setDefault(Locale.US);
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));

        properties = new PollConnectorProperties();
        advanced = properties.getPollConnectorPropertiesAdvanced();
    }

    @After
    public void restoreLocaleAndTimeZone() {
        Locale.setDefault(originalLocale);
        TimeZone.setDefault(originalTimeZone);
    }

    private PollConnectorJobHandler configuredHandler() throws Exception {
        PollConnectorJobHandler handler = new PollConnectorJobHandler(properties, ID, true);
        handler.configureJob(null, null, "DummyJob");
        return handler;
    }

    private static CronProperty cronInYear(int year) {
        return new CronProperty("year " + year, "0 0 12 1 1 ? " + year);
    }

    private static String formatted(String pattern, Calendar calendar) {
        return new SimpleDateFormat(pattern).format(calendar.getTime());
    }

    private static boolean[] onlyActive(int dayOfWeek) {
        boolean[] inactiveDays = new boolean[8];
        Arrays.fill(inactiveDays, true);
        inactiveDays[dayOfWeek] = false;
        return inactiveDays;
    }

    @Test
    public void configureJob_withoutAJobClass_buildsADurableDummyJobAndNoScheduler() throws Exception {
        PollConnectorJobHandler handler = configuredHandler();

        assertEquals(new JobKey("DummyJob" + ID, ID), handler.getJob().getKey());
        assertEquals(DummyJob.class, handler.getJob().getJobClass());
        assertTrue(handler.getJob().isDurable());
        assertNull(handler.getScheduler());
    }

    @Test
    public void getNextFireTime_cronWithoutJobs_isEmpty() throws Exception {
        properties.setPollingType(PollingType.CRON);

        assertEquals("", configuredHandler().getNextFireTime());
    }

    @Test
    public void getNextFireTime_cron_formatsTheNextFireTime() throws Exception {
        properties.setPollingType(PollingType.CRON);
        int year = Calendar.getInstance().get(Calendar.YEAR) + 5;
        properties.setCronJobs(Arrays.asList(cronInYear(year)));

        Calendar expected = new GregorianCalendar(year, Calendar.JANUARY, 1, 12, 0, 0);

        assertEquals(formatted("EEEE", expected) + ", Jan 1, 12:00:00 PM", configuredHandler().getNextFireTime());
    }

    @Test
    public void getNextFireTime_cronWithSeveralJobs_isTheEarliestRegardlessOfOrder() throws Exception {
        int year = Calendar.getInstance().get(Calendar.YEAR);
        Calendar earlier = new GregorianCalendar(year + 5, Calendar.JANUARY, 1, 12, 0, 0);
        properties.setPollingType(PollingType.CRON);

        properties.setCronJobs(Arrays.asList(cronInYear(year + 9), cronInYear(year + 5), cronInYear(year + 7)));
        assertEquals(formatted("EEEE, MMM d, h:mm:ss a", earlier), configuredHandler().getNextFireTime());

        properties.setCronJobs(Arrays.asList(cronInYear(year + 5), cronInYear(year + 9)));
        assertEquals(formatted("EEEE, MMM d, h:mm:ss a", earlier), configuredHandler().getNextFireTime());
    }

    @Test
    public void getNextFireTime_time_isThePollingTimeOfDay() throws Exception {
        properties.setPollingType(PollingType.TIME);
        properties.setPollingHour(14);
        properties.setPollingMinute(30);

        String next = configuredHandler().getNextFireTime();

        assertTrue(next, next.matches("[A-Z][a-z]+day, [A-Z][a-z]{2} \\d{1,2}, 2:30:00 PM"));
    }

    @Test
    public void getNextFireTime_time_skipsToTheNextActiveDay() throws Exception {
        Calendar activeDay = Calendar.getInstance();
        activeDay.add(Calendar.DAY_OF_YEAR, 2);
        advanced.setActiveDays(onlyActive(activeDay.get(Calendar.DAY_OF_WEEK)));
        properties.setPollingType(PollingType.TIME);
        properties.setPollingHour(14);
        properties.setPollingMinute(30);

        assertEquals(formatted("EEEE, MMM d", activeDay) + ", 2:30:00 PM", configuredHandler().getNextFireTime());
    }

    @Test
    public void getNextFireTime_interval_skipsToTheStartOfTheNextActiveDay() throws Exception {
        Calendar activeDay = Calendar.getInstance();
        activeDay.add(Calendar.DAY_OF_YEAR, 2);
        advanced.setActiveDays(onlyActive(activeDay.get(Calendar.DAY_OF_WEEK)));
        properties.setPollingType(PollingType.INTERVAL);

        assertEquals(formatted("EEEE, MMM d", activeDay) + ", 12:00:00 AM", configuredHandler().getNextFireTime());
    }

    @Test
    public void getNextFireTime_defaultInterval_isAFormattedTime() throws Exception {
        String next = configuredHandler().getNextFireTime();

        assertTrue(next, next.matches("[A-Z][a-z]+day, [A-Z][a-z]{2} \\d{1,2}, \\d{1,2}:\\d{2}:\\d{2} (AM|PM)"));
    }

    @Test
    public void validateExpression_acceptsAValidCronExpression() {
        assertTrue(PollConnectorJobHandler.validateExpression("0 0/5 * * * ?"));
    }

    @Test
    public void validateExpression_rejectsInvalidExpressions() {
        assertFalse(PollConnectorJobHandler.validateExpression("* * * * *"));
        assertFalse(PollConnectorJobHandler.validateExpression("bogus"));
        assertFalse(PollConnectorJobHandler.validateExpression(""));
    }
}
