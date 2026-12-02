// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine

package com.mirth.connect.server.controllers;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import org.apache.logging.log4j.Logger;
import org.junit.Test;

import com.mirth.connect.donkey.server.channel.ChannelException;

public class DonkeyMessageControllerReprocessTest {

    private static final String CHANNEL_ID = "1f2e3d4c-0000-4000-8000-000000000001";

    @Test
    public void logsAChannelExceptionThatDoesNotStopTheChannelAndMovesOn() {
        Logger logger = mock(Logger.class);
        ChannelException error = new ChannelException(false);

        boolean stop = DonkeyMessageController.logReprocessFailure(logger, CHANNEL_ID, 7L, error);

        assertFalse(stop);
        verify(logger).error(contains("Could not reprocess message 7 for channel " + CHANNEL_ID), same(error));
    }

    @Test
    public void logsAnUnexpectedErrorAndMovesOn() {
        Logger logger = mock(Logger.class);
        RuntimeException error = new IllegalStateException("Synthetic dispatch failure");

        boolean stop = DonkeyMessageController.logReprocessFailure(logger, CHANNEL_ID, 8L, error);

        assertFalse(stop);
        verify(logger).error(contains("Could not reprocess message 8 for channel " + CHANNEL_ID), same(error));
    }

    @Test
    public void stopsTheJobWhenTheChannelIsStopping() {
        Logger logger = mock(Logger.class);
        ChannelException error = new ChannelException(true);

        boolean stop = DonkeyMessageController.logReprocessFailure(logger, CHANNEL_ID, 9L, error);

        assertTrue(stop);
        verify(logger).error(contains("Reprocessing job cancelled"), same(error));
    }
}
