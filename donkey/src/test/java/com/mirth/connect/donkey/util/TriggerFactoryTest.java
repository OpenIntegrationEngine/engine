// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.text.ParseException;
import java.util.Arrays;
import java.util.Calendar;
import java.util.GregorianCalendar;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TimeZone;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.quartz.CronTrigger;
import org.quartz.DailyTimeIntervalTrigger;
import org.quartz.DateBuilder.IntervalUnit;
import org.quartz.JobBuilder;
import org.quartz.JobDetail;
import org.quartz.SimpleTrigger;
import org.quartz.TimeOfDay;
import org.quartz.Trigger;
import org.quartz.TriggerKey;
import org.quartz.impl.calendar.BaseCalendar;

import com.mirth.connect.donkey.model.channel.CronProperty;
import com.mirth.connect.donkey.model.channel.PollConnectorProperties;
import com.mirth.connect.donkey.model.channel.PollConnectorPropertiesAdvanced;

public class TriggerFactoryTest {

    private static final String ID = "channel-id";

    private TimeZone originalTimeZone;

    private PollConnectorProperties properties;
    private PollConnectorPropertiesAdvanced advanced;
    private JobDetail job;

    @Before
    public void setUp() {
        originalTimeZone = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));

        properties = new PollConnectorProperties();
        advanced = properties.getPollConnectorPropertiesAdvanced();
        job = JobBuilder.newJob(DummyJob.class).withIdentity("job", "group").build();
    }

    @After
    public void restoreTimeZone() {
        TimeZone.setDefault(originalTimeZone);
    }

    private TriggerFactory factory() {
        return new TriggerFactory(job, properties, ID);
    }

    private static long at(int year, int month, int day, int hour, int minute) {
        return new GregorianCalendar(year, month - 1, day, hour, minute, 0).getTimeInMillis();
    }

    private static long startOfDay(Calendar calendar) {
        Calendar day = (Calendar) calendar.clone();
        day.set(Calendar.HOUR_OF_DAY, 0);
        day.set(Calendar.MINUTE, 0);
        day.set(Calendar.SECOND, 0);
        day.set(Calendar.MILLISECOND, 0);
        return day.getTimeInMillis();
    }

    private void assertStartsOnTheCurrentDayAt(int hour, int minute, Trigger trigger, Calendar before, Calendar after) {
        long expectedOffset = (hour * 60L + minute) * 60_000L;
        Set<Long> acceptable = new HashSet<Long>(Arrays.asList(startOfDay(before) + expectedOffset, startOfDay(after) + expectedOffset));
        assertTrue("start " + trigger.getStartTime() + " is not today at " + hour + ":" + minute, acceptable.contains(trigger.getStartTime().getTime()));
    }

    @Test
    public void createDailyInterval_usesPollingFrequencyAndRepeatsForever() {
        properties.setPollingFrequency(7000);

        SimpleTrigger trigger = (SimpleTrigger) factory().createDailyInterval();

        assertEquals(7000L, trigger.getRepeatInterval());
        assertEquals(SimpleTrigger.REPEAT_INDEFINITELY, trigger.getRepeatCount());
        assertEquals(SimpleTrigger.MISFIRE_INSTRUCTION_RESCHEDULE_NEXT_WITH_EXISTING_COUNT, trigger.getMisfireInstruction());
    }

    @Test
    public void createDailyInterval_isKeyedByChannelAndBoundToTheJobAndCalendar() {
        Trigger trigger = factory().createDailyInterval();

        assertEquals(new TriggerKey("PollingJobTrigger", ID), trigger.getKey());
        assertEquals(job.getKey(), trigger.getJobKey());
        assertEquals("Calendar", trigger.getCalendarName());
    }

    @Test
    public void createDailyInterval_allDay_startsAtMidnightToday() {
        Calendar before = Calendar.getInstance();
        Trigger trigger = factory().createDailyInterval();
        Calendar after = Calendar.getInstance();

        assertStartsOnTheCurrentDayAt(0, 0, trigger, before, after);
    }

    @Test
    public void createDailyInterval_allDay_calendarIncludesMidnightNoonAndEvening() {
        BaseCalendar calendar = factoryWithInterval().getCalendar();

        assertTrue(calendar.isTimeIncluded(at(2024, 1, 3, 0, 0)));
        assertTrue(calendar.isTimeIncluded(at(2024, 1, 3, 12, 0)));
        assertTrue(calendar.isTimeIncluded(at(2024, 1, 3, 23, 0)));
        assertTrue(calendar.isTimeIncluded(at(2024, 1, 3, 23, 59)));
    }

    @Test
    public void createDailyInterval_timeRange_includesOnlyTimesInsideTheRange() {
        advanced.setAllDay(false);
        advanced.setStartingHour(8);
        advanced.setStartingMinute(0);
        advanced.setEndingHour(17);
        advanced.setEndingMinute(0);

        BaseCalendar calendar = factoryWithInterval().getCalendar();

        assertTrue(calendar.isTimeIncluded(at(2024, 1, 3, 12, 0)));
        assertFalse(calendar.isTimeIncluded(at(2024, 1, 3, 7, 30)));
        assertFalse(calendar.isTimeIncluded(at(2024, 1, 3, 17, 30)));
    }

    @Test
    public void createDailyInterval_timeRangeWithinOneHour_includesOnlyTheMinutesInsideTheRange() {
        advanced.setAllDay(false);
        advanced.setStartingHour(8);
        advanced.setStartingMinute(15);
        advanced.setEndingHour(8);
        advanced.setEndingMinute(45);

        BaseCalendar calendar = factoryWithInterval().getCalendar();

        assertTrue(calendar.isTimeIncluded(at(2024, 1, 3, 8, 30)));
        assertFalse(calendar.isTimeIncluded(at(2024, 1, 3, 8, 10)));
        assertFalse(calendar.isTimeIncluded(at(2024, 1, 3, 8, 50)));
    }

    @Test
    public void createDailyInterval_timeRangeWithMinutes_honoursTheStartingAndEndingMinutes() {
        advanced.setAllDay(false);
        advanced.setStartingHour(8);
        advanced.setStartingMinute(15);
        advanced.setEndingHour(17);
        advanced.setEndingMinute(45);

        BaseCalendar calendar = factoryWithInterval().getCalendar();

        assertTrue(calendar.isTimeIncluded(at(2024, 1, 3, 8, 20)));
        assertTrue(calendar.isTimeIncluded(at(2024, 1, 3, 17, 40)));
        assertFalse(calendar.isTimeIncluded(at(2024, 1, 3, 8, 10)));
        assertFalse(calendar.isTimeIncluded(at(2024, 1, 3, 17, 50)));
    }

    @Test
    public void createDailyInterval_timeRange_startsTodayAtTheStartingTime() {
        advanced.setAllDay(false);
        advanced.setStartingHour(8);
        advanced.setStartingMinute(15);
        advanced.setEndingHour(17);
        advanced.setEndingMinute(0);

        Calendar before = Calendar.getInstance();
        Trigger trigger = factory().createDailyInterval();
        Calendar after = Calendar.getInstance();

        assertStartsOnTheCurrentDayAt(8, 15, trigger, before, after);
    }

    @Test
    public void createDailyInterval_overnightRange_includesLateEveningAndEarlyMorningOnly() {
        advanced.setAllDay(false);
        advanced.setStartingHour(22);
        advanced.setStartingMinute(0);
        advanced.setEndingHour(6);
        advanced.setEndingMinute(0);

        BaseCalendar calendar = factoryWithInterval().getCalendar();

        assertTrue(calendar.isTimeIncluded(at(2024, 1, 3, 23, 0)));
        assertTrue(calendar.isTimeIncluded(at(2024, 1, 3, 5, 0)));
        assertFalse(calendar.isTimeIncluded(at(2024, 1, 3, 12, 0)));
    }

    @Test
    public void createDailyInterval_overnightRangeWithMinutes_honoursTheStartingAndEndingMinutes() {
        advanced.setAllDay(false);
        advanced.setStartingHour(22);
        advanced.setStartingMinute(30);
        advanced.setEndingHour(6);
        advanced.setEndingMinute(15);

        BaseCalendar calendar = factoryWithInterval().getCalendar();

        assertTrue(calendar.isTimeIncluded(at(2024, 1, 3, 6, 10)));
        assertFalse(calendar.isTimeIncluded(at(2024, 1, 3, 6, 20)));
        assertFalse(calendar.isTimeIncluded(at(2024, 1, 3, 22, 20)));
        assertTrue(calendar.isTimeIncluded(at(2024, 1, 3, 22, 40)));
    }

    @Test
    public void createDailyInterval_overnightRange_startsAtMidnightToday() {
        advanced.setAllDay(false);
        advanced.setStartingHour(22);
        advanced.setStartingMinute(0);
        advanced.setEndingHour(6);
        advanced.setEndingMinute(0);

        Calendar before = Calendar.getInstance();
        Trigger trigger = factory().createDailyInterval();
        Calendar after = Calendar.getInstance();

        assertStartsOnTheCurrentDayAt(0, 0, trigger, before, after);
    }

    @Test
    public void createDailyInterval_weekly_excludesInactiveDays() {
        boolean[] inactiveDays = new boolean[8];
        inactiveDays[Calendar.SUNDAY] = true;
        advanced.setActiveDays(inactiveDays);

        BaseCalendar calendar = factoryWithInterval().getCalendar();

        assertFalse("Sunday 2024-01-07", calendar.isTimeIncluded(at(2024, 1, 7, 12, 0)));
        assertTrue("Monday 2024-01-08", calendar.isTimeIncluded(at(2024, 1, 8, 12, 0)));
        assertTrue("Saturday 2024-01-06", calendar.isTimeIncluded(at(2024, 1, 6, 12, 0)));
    }

    @Test
    public void createDailyInterval_monthly_includesOnlyTheChosenDayOfTheMonth() {
        advanced.setWeekly(false);
        advanced.setDayOfMonth(15);

        BaseCalendar calendar = factoryWithInterval().getCalendar();

        assertTrue(calendar.isTimeIncluded(at(2024, 1, 15, 12, 0)));
        assertFalse(calendar.isTimeIncluded(at(2024, 1, 14, 12, 0)));
        assertFalse(calendar.isTimeIncluded(at(2024, 1, 16, 12, 0)));
        assertTrue(calendar.isTimeIncluded(at(2024, 2, 15, 12, 0)));
    }

    @Test
    public void createTimeTrigger_firesDailyAtThePollingTime() {
        properties.setPollingHour(14);
        properties.setPollingMinute(30);

        DailyTimeIntervalTrigger trigger = (DailyTimeIntervalTrigger) factory().createTimeTrigger();

        assertEquals(new TimeOfDay(14, 30), trigger.getStartTimeOfDay());
        assertEquals(24, trigger.getRepeatInterval());
        assertEquals(IntervalUnit.HOUR, trigger.getRepeatIntervalUnit());
        assertEquals(SimpleTrigger.REPEAT_INDEFINITELY, trigger.getRepeatCount());
        assertEquals(DailyTimeIntervalTrigger.MISFIRE_INSTRUCTION_DO_NOTHING, trigger.getMisfireInstruction());
    }

    @Test
    public void createTimeTrigger_isKeyedByChannelAndBoundToTheJobAndCalendar() {
        Trigger trigger = factory().createTimeTrigger();

        assertEquals(new TriggerKey("PollingJobTrigger", ID), trigger.getKey());
        assertEquals(job.getKey(), trigger.getJobKey());
        assertEquals("Calendar", trigger.getCalendarName());
    }

    @Test
    public void createTimeTrigger_calendarOnlyFiltersDays_notTimesOfDay() {
        advanced.setAllDay(false);
        advanced.setStartingHour(8);
        advanced.setEndingHour(9);
        boolean[] inactiveDays = new boolean[8];
        inactiveDays[Calendar.SUNDAY] = true;
        advanced.setActiveDays(inactiveDays);

        TriggerFactory factory = factory();
        factory.createTimeTrigger();
        BaseCalendar calendar = factory.getCalendar();

        assertTrue(calendar.isTimeIncluded(at(2024, 1, 8, 14, 30)));
        assertFalse(calendar.isTimeIncluded(at(2024, 1, 7, 14, 30)));
    }

    @Test
    public void createCronTriggers_oneTriggerPerPropertyInOrder() {
        properties.setCronJobs(Arrays.asList(new CronProperty("every minute", "0 * * * * ?"), new CronProperty("noon", "0 0 12 * * ?")));

        List<Trigger> triggers = factory().createCronTriggers();

        assertEquals(2, triggers.size());
        assertCronTrigger(triggers.get(0), "CronTrigger#0", "every minute", "0 * * * * ?");
        assertCronTrigger(triggers.get(1), "CronTrigger#1", "noon", "0 0 12 * * ?");
    }

    private void assertCronTrigger(Trigger trigger, String name, String description, String expression) {
        CronTrigger cron = (CronTrigger) trigger;
        assertEquals(new TriggerKey(name, ID), cron.getKey());
        assertEquals(description, cron.getDescription());
        assertEquals(expression, cron.getCronExpression());
        assertEquals(job.getKey(), cron.getJobKey());
        assertEquals(CronTrigger.MISFIRE_INSTRUCTION_DO_NOTHING, cron.getMisfireInstruction());
    }

    @Test
    public void createCronTriggers_noCronJobs_returnsNoTriggers() {
        assertTrue(factory().createCronTriggers().isEmpty());
    }

    // PollingSettingsPanel shows e.getCause().getMessage() to the user, so the cause must stay a ParseException.
    @Test
    public void createCronTriggers_invalidExpression_throwsWithTheParseExceptionAsCause() {
        properties.setCronJobs(Arrays.asList(new CronProperty("bad", "not a cron")));

        try {
            factory().createCronTriggers();
            fail("expected RuntimeException");
        } catch (RuntimeException e) {
            assertEquals(ParseException.class, e.getCause().getClass());
        }
    }

    private TriggerFactory factoryWithInterval() {
        TriggerFactory factory = factory();
        factory.createDailyInterval();
        return factory;
    }
}
