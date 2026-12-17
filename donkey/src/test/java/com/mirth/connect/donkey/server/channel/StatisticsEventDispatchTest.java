/*
 * Copyright (c) Mirth Corporation. All rights reserved.
 *
 * http://www.mirthcorp.com
 *
 * The software in this package is published under the terms of the MPL license a copy of which has
 * been included with this distribution in the LICENSE.txt file.
 */

package com.mirth.connect.donkey.server.channel;

import static org.junit.Assert.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

import com.mirth.connect.donkey.model.event.Event;
import com.mirth.connect.donkey.model.event.MessageEventType;
import com.mirth.connect.donkey.model.message.Status;
import com.mirth.connect.donkey.server.Donkey;
import com.mirth.connect.donkey.server.event.EventDispatcher;
import com.mirth.connect.donkey.server.event.MessageEvent;
import com.mirth.connect.donkey.testing.StaticOverride;

public class StatisticsEventDispatchTest {

    private static final String CHANNEL_ID = "channel-1";

    private Donkey donkey;
    private EventDispatcher dispatcher;
    private StaticOverride donkeyOverride;

    @Before
    public void setUp() {
        donkey = mock(Donkey.class);
        dispatcher = mock(EventDispatcher.class);
        when(donkey.getEventDispatcher()).thenReturn(dispatcher);
        donkeyOverride = StaticOverride.install(Donkey.class, "instance", donkey);
    }

    @After
    public void tearDown() {
        donkeyOverride.close();
    }

    private List<Event> dispatched(int expectedCount) {
        ArgumentCaptor<Event> captor = ArgumentCaptor.forClass(Event.class);
        verify(dispatcher, times(expectedCount)).dispatchEvent(captor.capture());
        return captor.getAllValues();
    }

    private static void assertEvent(Event event, String channelId, Integer metaDataId, MessageEventType type, long count, boolean statUpdate) {
        MessageEvent messageEvent = (MessageEvent) event;
        assertEquals(channelId, messageEvent.getChannelId());
        assertEquals(metaDataId, messageEvent.getMetaDataId());
        assertEquals(type, messageEvent.getType());
        assertEquals(Long.valueOf(count), messageEvent.getCount());
        assertEquals(statUpdate, messageEvent.isStatUpdate());
    }

    private static Map<Status, Long> diff(Status status, long value) {
        Map<Status, Long> diff = new LinkedHashMap<Status, Long>();
        diff.put(status, value);
        return diff;
    }

    @Test
    public void increment_dispatchesExactlyOneEventForTheConnector() {
        Statistics statistics = new Statistics(true);

        statistics.update(CHANNEL_ID, 1, Status.ERROR, null);

        List<Event> events = dispatched(1);
        assertEvent(events.get(0), CHANNEL_ID, 1, MessageEventType.ERRORED, 1L, false);
    }

    @Test
    public void incrementOfEachTrackedStatus_dispatchesMatchingEventType() {
        Statistics statistics = new Statistics(true);

        statistics.update(CHANNEL_ID, 0, Status.RECEIVED, null);
        statistics.update(CHANNEL_ID, 0, Status.FILTERED, null);
        statistics.update(CHANNEL_ID, 1, Status.SENT, null);
        statistics.update(CHANNEL_ID, 1, Status.ERROR, null);

        List<Event> events = dispatched(4);
        assertEvent(events.get(0), CHANNEL_ID, 0, MessageEventType.RECEIVED, 1L, false);
        assertEvent(events.get(1), CHANNEL_ID, 0, MessageEventType.FILTERED, 1L, false);
        assertEvent(events.get(2), CHANNEL_ID, 1, MessageEventType.SENT, 1L, false);
        assertEvent(events.get(3), CHANNEL_ID, 1, MessageEventType.ERRORED, 1L, false);
    }

    @Test
    public void decrementAtFloor_reportsFlooredCountZeroAsDecrement() {
        Statistics statistics = new Statistics(true);

        statistics.update(CHANNEL_ID, 1, null, Status.ERROR);

        List<Event> events = dispatched(1);
        assertEvent(events.get(0), CHANNEL_ID, 1, MessageEventType.ERRORED, 0L, true);
    }

    @Test
    public void decrementAboveFloor_reportsRemainingCountAsDecrement() {
        Statistics statistics = new Statistics(true);
        statistics.update(CHANNEL_ID, 1, diff(Status.ERROR, 3L));

        statistics.update(CHANNEL_ID, 1, null, Status.ERROR);

        List<Event> events = dispatched(2);
        assertEvent(events.get(1), CHANNEL_ID, 1, MessageEventType.ERRORED, 2L, true);
    }

    @Test
    public void sendEventsFalse_neverDispatches() {
        Statistics statistics = new Statistics(false);

        statistics.update(CHANNEL_ID, 1, Status.ERROR, null);
        statistics.update(CHANNEL_ID, 1, null, Status.ERROR);
        statistics.resetStats(CHANNEL_ID, 1, EnumSet.of(Status.ERROR));

        verifyNoInteractions(donkey);
        verifyNoInteractions(dispatcher);
    }

    @Test
    public void zeroDiff_neverDispatches() {
        Statistics statistics = new Statistics(true);

        statistics.update(CHANNEL_ID, 1, diff(Status.ERROR, 0L));

        verifyNoInteractions(donkey);
        verifyNoInteractions(dispatcher);
    }

    @Test
    public void sameIncrementAndDecrementStatus_neverDispatches() {
        Statistics statistics = new Statistics(true);

        statistics.update(CHANNEL_ID, 1, Status.SENT, Status.SENT);

        verifyNoInteractions(donkey);
        verifyNoInteractions(dispatcher);
    }

    @Test
    public void untrackedStatus_neverDispatches() {
        Statistics statistics = new Statistics(true);

        statistics.update(CHANNEL_ID, 1, diff(Status.QUEUED, 1L));

        verifyNoInteractions(donkey);
        verifyNoInteractions(dispatcher);
    }

    @Test
    public void dispatcherIsLookedUpOnceAndCached() {
        Statistics statistics = new Statistics(true);

        statistics.update(CHANNEL_ID, 1, Status.ERROR, null);
        statistics.update(CHANNEL_ID, 1, Status.SENT, null);

        verify(donkey, times(1)).getEventDispatcher();
        verify(dispatcher, times(2)).dispatchEvent(any(Event.class));
    }

    @Test
    public void swapStatuses_dispatchesIncrementThenDecrementEvent() {
        Statistics statistics = new Statistics(true);
        statistics.update(CHANNEL_ID, 1, Status.ERROR, null);

        statistics.update(CHANNEL_ID, 1, Status.SENT, Status.ERROR);

        List<Event> events = dispatched(3);
        assertEvent(events.get(1), CHANNEL_ID, 1, MessageEventType.SENT, 1L, false);
        assertEvent(events.get(2), CHANNEL_ID, 1, MessageEventType.ERRORED, 0L, true);
    }

    @Test
    public void resetStats_connectorRow_dispatchesZeroCountDecrementEvent() {
        Statistics statistics = new Statistics(true);
        statistics.update(CHANNEL_ID, 1, diff(Status.ERROR, 5L));

        statistics.resetStats(CHANNEL_ID, 1, EnumSet.of(Status.ERROR));

        List<Event> events = dispatched(2);
        assertEvent(events.get(1), CHANNEL_ID, 1, MessageEventType.ERRORED, 0L, true);
    }

    @Test
    public void resetStats_aggregateRow_neverDispatches() {
        Statistics statistics = new Statistics(true);

        statistics.resetStats(CHANNEL_ID, null, EnumSet.of(Status.ERROR, Status.SENT));

        verifyNoInteractions(donkey);
        verifyNoInteractions(dispatcher);
    }

    @Test
    public void resetStats_untrackedStatus_neverDispatches() {
        Statistics statistics = new Statistics(true);

        statistics.resetStats(CHANNEL_ID, 1, EnumSet.of(Status.QUEUED));

        verifyNoInteractions(donkey);
        verifyNoInteractions(dispatcher);
    }
}
