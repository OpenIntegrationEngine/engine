// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine

package com.mirth.connect.server.controllers;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import org.apache.commons.lang3.StringUtils;
import org.junit.Test;

import com.mirth.connect.client.core.ControllerException;
import com.mirth.connect.model.Channel;

public class DefaultChannelControllerNameTest {

    @Test
    public void acceptsANameAtTheColumnLimit() throws Exception {
        DefaultChannelController.validateChannelName(StringUtils.repeat('a', Channel.MAX_NAME_LENGTH));
    }

    @Test
    public void rejectsANameOverTheColumnLimitWithAClearMessage() {
        // A clone of "TEST credentials via Configuration Map" (38 characters), from the issue.
        String cloned = "Copy of TEST credentials via Configuration Map";
        try {
            DefaultChannelController.validateChannelName(cloned);
            fail("A " + cloned.length() + " character name was accepted");
        } catch (ControllerException e) {
            assertEquals("Channel name must be at most 40 characters", e.getMessage());
        }
    }

    @Test
    public void leavesAMissingNameToTheExistingChecks() throws Exception {
        DefaultChannelController.validateChannelName(null);
    }
}
