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
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.Before;
import org.junit.Test;

import com.mirth.connect.donkey.model.message.Status;

public class StatisticsTest {

    Statistics statisticNoNegativeValues;
    Statistics statisticAllowNegatives;
    final String CHANNEL_ID = "StatisticsTest";
    final int CONNECTOR1_ID = 1;
    final int CONNECTOR2_ID = 2;
    final Status KEY = Status.ERROR;

    @Before
    public void setup() {
        statisticNoNegativeValues = new Statistics(false); // default statistics object does not allow negative values
        statisticAllowNegatives = new Statistics(false, true);
    }

    @Test
    public void decrement_IfAtZero_ShouldStayAtZero() {
        statisticNoNegativeValues.update(CHANNEL_ID, CONNECTOR1_ID, null, KEY);

        // confirm that neither the connector stats nor aggregate stat are negative
        assertExistsAndEq(statisticNoNegativeValues.getConnectorStats(CHANNEL_ID, CONNECTOR1_ID), KEY, 0L);
        assertExistsAndEq(statisticNoNegativeValues.getConnectorStats(CHANNEL_ID, null), KEY, 0L);
    }

    @Test
    public void decrement_IfAtZero_ShouldBeMinusOne() {
        statisticAllowNegatives.update(CHANNEL_ID, CONNECTOR1_ID, null, KEY);

        // confirm that neither the connector stats nor aggregate stat are negative
        assertExistsAndEq(statisticAllowNegatives.getConnectorStats(CHANNEL_ID, CONNECTOR1_ID), KEY, -1L);
        assertExistsAndEq(statisticAllowNegatives.getConnectorStats(CHANNEL_ID, null), KEY, -1L);
    }

    @Test
    public void incrementTwice_IfAtZero_ShouldBeTwo() {
        statisticNoNegativeValues.update(CHANNEL_ID, CONNECTOR1_ID, KEY, null);
        statisticNoNegativeValues.update(CHANNEL_ID, CONNECTOR1_ID, KEY, null);
        statisticAllowNegatives.update(CHANNEL_ID, CONNECTOR1_ID, KEY, null);
        statisticAllowNegatives.update(CHANNEL_ID, CONNECTOR1_ID, KEY, null);

        // confirm that both the connector stats and aggregate stat are at 2
        assertExistsAndEq(statisticNoNegativeValues.getConnectorStats(CHANNEL_ID, CONNECTOR1_ID), KEY, 2L);
        assertExistsAndEq(statisticNoNegativeValues.getConnectorStats(CHANNEL_ID, null), KEY, 2L);
        assertExistsAndEq(statisticAllowNegatives.getConnectorStats(CHANNEL_ID, CONNECTOR1_ID), KEY, 2L);
        assertExistsAndEq(statisticAllowNegatives.getConnectorStats(CHANNEL_ID, null), KEY, 2L);
    }

    @Test
    public void incrementTwiceDecrementOnce_IfStartAtZero_ShouldBeOne() {
        statisticNoNegativeValues.update(CHANNEL_ID, CONNECTOR1_ID, KEY, null);
        statisticNoNegativeValues.update(CHANNEL_ID, CONNECTOR1_ID, KEY, null);
        statisticNoNegativeValues.update(CHANNEL_ID, CONNECTOR1_ID, null, KEY);
        statisticAllowNegatives.update(CHANNEL_ID, CONNECTOR1_ID, KEY, null);
        statisticAllowNegatives.update(CHANNEL_ID, CONNECTOR1_ID, KEY, null);
        statisticAllowNegatives.update(CHANNEL_ID, CONNECTOR1_ID, null, KEY);

        // confirm that both the connector stats and aggregate stat are at 1
        assertExistsAndEq(statisticNoNegativeValues.getConnectorStats(CHANNEL_ID, CONNECTOR1_ID), KEY, 1L);
        assertExistsAndEq(statisticNoNegativeValues.getConnectorStats(CHANNEL_ID, null), KEY, 1L);
        assertExistsAndEq(statisticAllowNegatives.getConnectorStats(CHANNEL_ID, CONNECTOR1_ID), KEY, 1L);
        assertExistsAndEq(statisticAllowNegatives.getConnectorStats(CHANNEL_ID, null), KEY, 1L);
    }

    @Test
    public void decrementThenIncrement_IfStartAtZero_ShouldBeOne() {
        statisticNoNegativeValues.update(CHANNEL_ID, CONNECTOR1_ID, null, KEY);
        statisticNoNegativeValues.update(CHANNEL_ID, CONNECTOR1_ID, KEY, null);

        // confirm that both the connector stats and aggregate stat are at 1
        assertExistsAndEq(statisticNoNegativeValues.getConnectorStats(CHANNEL_ID, CONNECTOR1_ID), KEY, 1L);
        assertExistsAndEq(statisticNoNegativeValues.getConnectorStats(CHANNEL_ID, null), KEY, 1L);
    }

    @Test
    public void decrementThenIncrement_IfStartAtZero_ShouldBeZero() {
        statisticAllowNegatives.update(CHANNEL_ID, CONNECTOR1_ID, null, KEY);
        statisticAllowNegatives.update(CHANNEL_ID, CONNECTOR1_ID, KEY, null);

        // confirm that both the connector stats and aggregate stat are at 1
        assertExistsAndEq(statisticAllowNegatives.getConnectorStats(CHANNEL_ID, CONNECTOR1_ID), KEY, 0L);
        assertExistsAndEq(statisticAllowNegatives.getConnectorStats(CHANNEL_ID, null), KEY, 0L);
    }

    @Test
    public void incrementSeparateConnectors_AggregateShouldBeSum() {
        statisticNoNegativeValues.update(CHANNEL_ID, CONNECTOR1_ID, KEY, null);
        statisticNoNegativeValues.update(CHANNEL_ID, CONNECTOR2_ID, KEY, null);
        statisticAllowNegatives.update(CHANNEL_ID, CONNECTOR1_ID, KEY, null);
        statisticAllowNegatives.update(CHANNEL_ID, CONNECTOR2_ID, KEY, null);

        // confirm that the two connector stats are at 1 and aggregate is at 2
        assertExistsAndEq(statisticNoNegativeValues.getConnectorStats(CHANNEL_ID, CONNECTOR1_ID), KEY, 1L);
        assertExistsAndEq(statisticNoNegativeValues.getConnectorStats(CHANNEL_ID, CONNECTOR2_ID), KEY, 1L);
        assertExistsAndEq(statisticNoNegativeValues.getConnectorStats(CHANNEL_ID, null), KEY, 2L);
        assertExistsAndEq(statisticAllowNegatives.getConnectorStats(CHANNEL_ID, CONNECTOR1_ID), KEY, 1L);
        assertExistsAndEq(statisticAllowNegatives.getConnectorStats(CHANNEL_ID, CONNECTOR2_ID), KEY, 1L);
        assertExistsAndEq(statisticAllowNegatives.getConnectorStats(CHANNEL_ID, null), KEY, 2L);
    }

    @Test
    public void decrementFive_IfStartAt4_ShouldBeZero() {
        Map<Status, Long> diffPlus4 = new HashMap<>();
        diffPlus4.put(KEY, 4L);
        statisticNoNegativeValues.update(CHANNEL_ID, CONNECTOR1_ID, diffPlus4);
        // confirm that both the connector stats and aggregate stat are at 4
        assertExistsAndEq(statisticNoNegativeValues.getConnectorStats(CHANNEL_ID, CONNECTOR1_ID), KEY, 4L);
        assertExistsAndEq(statisticNoNegativeValues.getConnectorStats(CHANNEL_ID, null), KEY, 4L);

        Map<Status, Long> diffMinus5 = new HashMap<>();
        diffMinus5.put(KEY, -5L);
        statisticNoNegativeValues.update(CHANNEL_ID, CONNECTOR1_ID, diffMinus5);

        // confirm that both the connector stats and aggregate stat are at 0
        assertExistsAndEq(statisticNoNegativeValues.getConnectorStats(CHANNEL_ID, CONNECTOR1_ID), KEY, 0L);
        assertExistsAndEq(statisticNoNegativeValues.getConnectorStats(CHANNEL_ID, null), KEY, 0L);
    }

    @Test
    public void decrementFive_IfStartAt4_ShouldBeMinusOne() {
        Map<Status, Long> diffPlus4 = new HashMap<>();
        diffPlus4.put(KEY, 4L);
        statisticAllowNegatives.update(CHANNEL_ID, CONNECTOR1_ID, diffPlus4);
        // confirm that both the connector stats and aggregate stat are at 4
        assertExistsAndEq(statisticAllowNegatives.getConnectorStats(CHANNEL_ID, CONNECTOR1_ID), KEY, 4L);
        assertExistsAndEq(statisticAllowNegatives.getConnectorStats(CHANNEL_ID, null), KEY, 4L);

        Map<Status, Long> diffMinus5 = new HashMap<>();
        diffMinus5.put(KEY, -5L);
        statisticAllowNegatives.update(CHANNEL_ID, CONNECTOR1_ID, diffMinus5);

        // confirm that both the connector stats and aggregate stat are at 0
        assertExistsAndEq(statisticAllowNegatives.getConnectorStats(CHANNEL_ID, CONNECTOR1_ID), KEY, -1L);
        assertExistsAndEq(statisticAllowNegatives.getConnectorStats(CHANNEL_ID, null), KEY, -1L);
    }

    private void assertExistsAndEq(final Map<Status, Long> STATS, final Status KEY, final long EXPECTED) {
        assertNotNull(STATS.get(KEY));
        assertEquals(EXPECTED, STATS.get(KEY).longValue());
    }

    private static final String OTHER_CHANNEL_ID = "StatisticsTest-other";

    private static Map<Status, Long> diff(Status status, long value) {
        Map<Status, Long> diff = new HashMap<>();
        diff.put(status, value);
        return diff;
    }

    private long aggregate(Status status) {
        return statisticNoNegativeValues.getConnectorStats(CHANNEL_ID, null).get(status);
    }

    private long connector(int metaDataId, Status status) {
        return statisticNoNegativeValues.getConnectorStats(CHANNEL_ID, metaDataId).get(status);
    }

    @Test
    public void received_fromSource_countsTowardAggregate() {
        statisticNoNegativeValues.update(CHANNEL_ID, 0, Status.RECEIVED, null);

        assertEquals(1L, connector(0, Status.RECEIVED));
        assertEquals(1L, aggregate(Status.RECEIVED));
    }

    @Test
    public void received_fromDestination_doesNotCountTowardAggregate() {
        statisticNoNegativeValues.update(CHANNEL_ID, CONNECTOR1_ID, Status.RECEIVED, null);

        assertEquals(1L, connector(CONNECTOR1_ID, Status.RECEIVED));
        assertEquals(0L, aggregate(Status.RECEIVED));
    }

    @Test
    public void sent_fromDestination_countsTowardAggregate() {
        statisticNoNegativeValues.update(CHANNEL_ID, CONNECTOR1_ID, Status.SENT, null);
        statisticNoNegativeValues.update(CHANNEL_ID, CONNECTOR2_ID, Status.SENT, null);

        assertEquals(1L, connector(CONNECTOR1_ID, Status.SENT));
        assertEquals(1L, connector(CONNECTOR2_ID, Status.SENT));
        assertEquals(2L, aggregate(Status.SENT));
    }

    @Test
    public void sent_fromSource_doesNotCountTowardAggregate() {
        statisticNoNegativeValues.update(CHANNEL_ID, 0, Status.SENT, null);

        assertEquals(1L, connector(0, Status.SENT));
        assertEquals(0L, aggregate(Status.SENT));
    }

    @Test
    public void filtered_fromSourceAndDestination_countsTowardAggregateFromBoth() {
        statisticNoNegativeValues.update(CHANNEL_ID, 0, Status.FILTERED, null);
        statisticNoNegativeValues.update(CHANNEL_ID, CONNECTOR1_ID, Status.FILTERED, null);

        assertEquals(1L, connector(0, Status.FILTERED));
        assertEquals(1L, connector(CONNECTOR1_ID, Status.FILTERED));
        assertEquals(2L, aggregate(Status.FILTERED));
    }

    @Test
    public void untrackedStatusesInDiff_areIgnored() {
        statisticNoNegativeValues.update(CHANNEL_ID, CONNECTOR1_ID, Status.SENT, null);

        Map<Status, Long> untracked = new LinkedHashMap<>();
        untracked.put(Status.QUEUED, 3L);
        untracked.put(Status.PENDING, 2L);
        untracked.put(Status.TRANSFORMED, -1L);
        statisticNoNegativeValues.update(CHANNEL_ID, CONNECTOR1_ID, untracked);

        Map<Status, Long> connectorRow = new HashMap<>();
        connectorRow.put(Status.RECEIVED, 0L);
        connectorRow.put(Status.FILTERED, 0L);
        connectorRow.put(Status.SENT, 1L);
        connectorRow.put(Status.ERROR, 0L);
        Map<Integer, Map<Status, Long>> expected = new HashMap<>();
        expected.put(null, new HashMap<>(connectorRow));
        expected.put(CONNECTOR1_ID, connectorRow);

        assertEquals(expected, statisticNoNegativeValues.getChannelStats(CHANNEL_ID));
    }

    @Test
    public void update_sameIncrementAndDecrementStatus_isNoOp() {
        statisticNoNegativeValues.update(CHANNEL_ID, CONNECTOR1_ID, Status.SENT, Status.SENT);

        assertTrue(statisticNoNegativeValues.getStats().isEmpty());
        assertTrue(statisticNoNegativeValues.isEmpty());
    }

    @Test
    public void updateFromMap_skipsAggregateRow() {
        Map<Status, Long> aggregateRow = new HashMap<>();
        aggregateRow.put(Status.ERROR, 5L);
        Map<Status, Long> connectorRow = new HashMap<>();
        connectorRow.put(Status.ERROR, 2L);

        Map<Integer, Map<Status, Long>> channelMap = new LinkedHashMap<>();
        channelMap.put(null, aggregateRow);
        channelMap.put(CONNECTOR1_ID, connectorRow);
        Map<String, Map<Integer, Map<Status, Long>>> source = new HashMap<>();
        source.put(CHANNEL_ID, channelMap);

        statisticNoNegativeValues.update(source);

        assertEquals(2L, connector(CONNECTOR1_ID, Status.ERROR));
        assertEquals(2L, aggregate(Status.ERROR));
    }

    @Test
    public void updateFromStatistics_skipsAggregateRow() {
        Statistics source = new Statistics(false);
        source.update(CHANNEL_ID, 0, Status.RECEIVED, null);
        source.update(CHANNEL_ID, CONNECTOR1_ID, Status.SENT, null);
        source.update(CHANNEL_ID, CONNECTOR2_ID, Status.SENT, null);
        source.update(CHANNEL_ID, CONNECTOR2_ID, Status.ERROR, null);

        statisticNoNegativeValues.update(source);

        assertEquals(source.getStats(), statisticNoNegativeValues.getStats());
    }

    @Test
    public void updateFromStatistics_negativeDiffFromAllowNegativesSourceIsFlooredInTarget() {
        statisticAllowNegatives.update(CHANNEL_ID, CONNECTOR1_ID, null, KEY);
        statisticAllowNegatives.update(CHANNEL_ID, CONNECTOR1_ID, null, KEY);

        statisticNoNegativeValues.update(statisticAllowNegatives);

        assertEquals(0L, connector(CONNECTOR1_ID, KEY));
        assertEquals(0L, aggregate(KEY));
    }

    @Test
    public void overwrite_setsOnlyThatRow() {
        statisticNoNegativeValues.update(CHANNEL_ID, CONNECTOR1_ID, Status.SENT, null);
        statisticNoNegativeValues.update(CHANNEL_ID, CONNECTOR1_ID, Status.ERROR, null);

        statisticNoNegativeValues.overwrite(CHANNEL_ID, CONNECTOR1_ID, diff(Status.SENT, 7L));

        assertEquals(7L, connector(CONNECTOR1_ID, Status.SENT));
        assertEquals(1L, connector(CONNECTOR1_ID, Status.ERROR));
        assertEquals(1L, aggregate(Status.SENT));
        assertEquals(1L, aggregate(Status.ERROR));
    }

    @Test
    public void overwrite_aggregateRow_leavesConnectorRowsUntouched() {
        statisticNoNegativeValues.update(CHANNEL_ID, CONNECTOR1_ID, Status.SENT, null);

        statisticNoNegativeValues.overwrite(CHANNEL_ID, null, diff(Status.SENT, 9L));

        assertEquals(9L, aggregate(Status.SENT));
        assertEquals(1L, connector(CONNECTOR1_ID, Status.SENT));
    }

    @Test
    public void resetStats_zeroesOnlyRequestedTrackedStatusesOfThatRow() {
        statisticNoNegativeValues.update(CHANNEL_ID, CONNECTOR1_ID, diff(Status.RECEIVED, 2L));
        statisticNoNegativeValues.update(CHANNEL_ID, CONNECTOR1_ID, diff(Status.SENT, 3L));
        statisticNoNegativeValues.update(CHANNEL_ID, CONNECTOR1_ID, diff(Status.ERROR, 4L));

        statisticNoNegativeValues.resetStats(CHANNEL_ID, CONNECTOR1_ID, EnumSet.of(Status.SENT, Status.QUEUED));

        assertEquals(0L, connector(CONNECTOR1_ID, Status.SENT));
        assertEquals(2L, connector(CONNECTOR1_ID, Status.RECEIVED));
        assertEquals(4L, connector(CONNECTOR1_ID, Status.ERROR));
        assertEquals(3L, aggregate(Status.SENT));
        assertEquals(4L, aggregate(Status.ERROR));
    }

    @Test
    public void resetStats_aggregateRow_zeroesOnlyAggregate() {
        statisticNoNegativeValues.update(CHANNEL_ID, CONNECTOR1_ID, Status.ERROR, null);

        statisticNoNegativeValues.resetStats(CHANNEL_ID, null, EnumSet.of(Status.ERROR));

        assertEquals(0L, aggregate(Status.ERROR));
        assertEquals(1L, connector(CONNECTOR1_ID, Status.ERROR));
    }

    @Test
    public void resetStats_onlyUntrackedStatuses_changesNothing() {
        statisticNoNegativeValues.update(CHANNEL_ID, CONNECTOR1_ID, Status.ERROR, null);
        Map<String, Map<Integer, Map<Status, Long>>> before = statisticNoNegativeValues.getStats();

        statisticNoNegativeValues.resetStats(CHANNEL_ID, CONNECTOR1_ID, EnumSet.of(Status.QUEUED, Status.PENDING));

        assertEquals(before, statisticNoNegativeValues.getStats());
    }

    @Test
    public void getStats_returnsSnapshotUnaffectedByCallerOrLaterUpdates() {
        statisticNoNegativeValues.update(CHANNEL_ID, CONNECTOR1_ID, Status.SENT, null);

        Map<String, Map<Integer, Map<Status, Long>>> snapshot = statisticNoNegativeValues.getStats();
        snapshot.get(CHANNEL_ID).get(CONNECTOR1_ID).put(Status.SENT, 99L);
        snapshot.get(CHANNEL_ID).remove(null);
        snapshot.clear();

        assertEquals(1L, connector(CONNECTOR1_ID, Status.SENT));
        assertEquals(1L, aggregate(Status.SENT));

        Map<String, Map<Integer, Map<Status, Long>>> second = statisticNoNegativeValues.getStats();
        statisticNoNegativeValues.update(CHANNEL_ID, CONNECTOR1_ID, Status.SENT, null);

        assertEquals(1L, second.get(CHANNEL_ID).get(CONNECTOR1_ID).get(Status.SENT).longValue());
        assertEquals(2L, connector(CONNECTOR1_ID, Status.SENT));
    }

    @Test
    public void getChannelStats_returnsSnapshotUnaffectedByCallerOrLaterUpdates() {
        statisticNoNegativeValues.update(CHANNEL_ID, CONNECTOR1_ID, Status.SENT, null);

        Map<Integer, Map<Status, Long>> snapshot = statisticNoNegativeValues.getChannelStats(CHANNEL_ID);
        snapshot.get(CONNECTOR1_ID).put(Status.SENT, 99L);
        statisticNoNegativeValues.update(CHANNEL_ID, CONNECTOR1_ID, Status.SENT, null);

        assertEquals(99L, snapshot.get(CONNECTOR1_ID).get(Status.SENT).longValue());
        assertEquals(2L, connector(CONNECTOR1_ID, Status.SENT));
        assertEquals(2L, statisticNoNegativeValues.getChannelStats(CHANNEL_ID).get(CONNECTOR1_ID).get(Status.SENT).longValue());
    }

    @Test
    public void getConnectorStats_returnsSnapshotUnaffectedByCallerOrLaterUpdates() {
        statisticNoNegativeValues.update(CHANNEL_ID, CONNECTOR1_ID, Status.SENT, null);

        Map<Status, Long> snapshot = statisticNoNegativeValues.getConnectorStats(CHANNEL_ID, CONNECTOR1_ID);
        statisticNoNegativeValues.update(CHANNEL_ID, CONNECTOR1_ID, Status.SENT, null);
        assertEquals(1L, snapshot.get(Status.SENT).longValue());

        snapshot.put(Status.SENT, 50L);
        assertEquals(2L, connector(CONNECTOR1_ID, Status.SENT));
    }

    @Test
    public void newConnectorRow_hasExactlyTheTrackedStatusesAllZero() {
        Map<Status, Long> row = statisticNoNegativeValues.getConnectorStats(CHANNEL_ID, 3);

        assertEquals(EnumSet.of(Status.RECEIVED, Status.FILTERED, Status.SENT, Status.ERROR), row.keySet());
        for (Long value : row.values()) {
            assertEquals(0L, value.longValue());
        }
    }

    @Test
    public void isEmpty_rowsWithOnlyZeros_isEmpty() {
        statisticNoNegativeValues.update(CHANNEL_ID, CONNECTOR1_ID, Status.ERROR, null);
        statisticNoNegativeValues.update(CHANNEL_ID, CONNECTOR1_ID, null, Status.ERROR);

        assertFalse(statisticNoNegativeValues.getStats().isEmpty());
        assertTrue(statisticNoNegativeValues.isEmpty());
    }

    @Test
    public void isEmpty_nonZeroValue_isNotEmpty() {
        statisticNoNegativeValues.update(CHANNEL_ID, CONNECTOR1_ID, Status.ERROR, null);

        assertFalse(statisticNoNegativeValues.isEmpty());
    }

    @Test
    public void isEmpty_singleNegativeValue_isNotEmpty() {
        statisticAllowNegatives.update(CHANNEL_ID, CONNECTOR1_ID, null, Status.ERROR);

        assertFalse(statisticAllowNegatives.isEmpty());
    }

    @Test
    public void remove_removesOnlyThatChannel() {
        statisticNoNegativeValues.update(CHANNEL_ID, CONNECTOR1_ID, Status.SENT, null);
        statisticNoNegativeValues.update(OTHER_CHANNEL_ID, CONNECTOR1_ID, Status.SENT, null);

        statisticNoNegativeValues.remove(CHANNEL_ID);

        assertEquals(Collections.singleton(OTHER_CHANNEL_ID), statisticNoNegativeValues.getStats().keySet());
        assertEquals(1L, statisticNoNegativeValues.getConnectorStats(OTHER_CHANNEL_ID, CONNECTOR1_ID).get(Status.SENT).longValue());
    }

    @Test
    public void remove_unknownChannel_changesNothing() {
        statisticNoNegativeValues.update(CHANNEL_ID, CONNECTOR1_ID, Status.SENT, null);

        statisticNoNegativeValues.remove("unknown");

        assertEquals(Collections.singleton(CHANNEL_ID), statisticNoNegativeValues.getStats().keySet());
        assertEquals(1L, connector(CONNECTOR1_ID, Status.SENT));
    }

    @Test
    public void clear_removesAllChannels() {
        statisticNoNegativeValues.update(CHANNEL_ID, CONNECTOR1_ID, Status.SENT, null);
        statisticNoNegativeValues.update(OTHER_CHANNEL_ID, CONNECTOR1_ID, Status.SENT, null);

        statisticNoNegativeValues.clear();

        assertTrue(statisticNoNegativeValues.getStats().isEmpty());
        assertTrue(statisticNoNegativeValues.isEmpty());
    }

    @Test
    public void getTrackedStatuses_returnsExactlyTheFourTrackedStatuses() {
        assertEquals(EnumSet.of(Status.RECEIVED, Status.FILTERED, Status.SENT, Status.ERROR), Statistics.getTrackedStatuses());
    }

    @Test
    public void getTrackedStatuses_returnsFreshSet() {
        Statistics.getTrackedStatuses().clear();

        assertEquals(4, Statistics.getTrackedStatuses().size());
    }
}
