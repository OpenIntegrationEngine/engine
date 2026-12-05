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

    // "e" with an acute accent: 1 character, 2 bytes in UTF-8.
    private static final char ACCENTED = 'é';
    // A CJK ideograph: 1 character, 3 bytes in UTF-8.
    private static final char CJK = '名';

    @Test
    public void acceptsANameAtTheColumnLimit() throws Exception {
        DefaultChannelController.validateChannelName(StringUtils.repeat('a', Channel.MAX_NAME_LENGTH), "derby");
    }

    @Test
    public void rejectsANameOverTheColumnLimitWithAClearMessage() {
        // A clone of "TEST credentials via Configuration Map" (38 characters), from the issue.
        String cloned = "Copy of TEST credentials via Configuration Map";
        assertRejected(cloned, "derby", "Channel name must be at most 40 characters");
    }

    @Test
    public void leavesAMissingNameToTheExistingChecks() throws Exception {
        DefaultChannelController.validateChannelName(null, "derby");
        DefaultChannelController.validateChannelName(null, "oracle");
    }

    @Test
    public void countsCharactersNotBytesOnCharacterBasedDatabases() throws Exception {
        for (String databaseType : new String[] { "derby", "postgres", "mysql", "sqlserver" }) {
            DefaultChannelController.validateChannelName(StringUtils.repeat(ACCENTED, Channel.MAX_NAME_LENGTH), databaseType);
            DefaultChannelController.validateChannelName(StringUtils.repeat(CJK, Channel.MAX_NAME_LENGTH), databaseType);
        }
    }

    @Test
    public void acceptsANameThatFillsTheColumnInBytesOnOracle() throws Exception {
        DefaultChannelController.validateChannelName(StringUtils.repeat('a', Channel.MAX_NAME_LENGTH), "oracle");
        // 20 accented characters are 40 bytes.
        DefaultChannelController.validateChannelName(StringUtils.repeat(ACCENTED, Channel.MAX_NAME_LENGTH / 2), "oracle");
    }

    @Test
    public void rejectsAMultibyteNameOverTheColumnLimitInBytesOnOracle() {
        String bytesMessage = "Channel name must be at most 40 bytes on Oracle, where accented and non-Latin characters take two or more bytes each";
        // The two names from the review: 40 characters each, 80 and 120 bytes.
        assertRejected(StringUtils.repeat(ACCENTED, Channel.MAX_NAME_LENGTH), "oracle", bytesMessage);
        assertRejected(StringUtils.repeat(CJK, Channel.MAX_NAME_LENGTH), "oracle", bytesMessage);
        // One byte over: 20 accented characters plus one ASCII character.
        assertRejected(StringUtils.repeat(ACCENTED, Channel.MAX_NAME_LENGTH / 2) + "a", "oracle", bytesMessage);
    }

    @Test
    public void reportsTheCharacterLimitFirstOnOracle() {
        assertRejected(StringUtils.repeat('a', Channel.MAX_NAME_LENGTH + 1), "oracle", "Channel name must be at most 40 characters");
    }

    private static void assertRejected(String name, String databaseType, String expectedMessage) {
        try {
            DefaultChannelController.validateChannelName(name, databaseType);
            fail("A " + name.length() + " character name was accepted on " + databaseType);
        } catch (ControllerException e) {
            assertEquals(expectedMessage, e.getMessage());
        }
    }
}
