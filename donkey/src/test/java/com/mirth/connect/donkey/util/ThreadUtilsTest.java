// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.util;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.After;
import org.junit.Test;

public class ThreadUtilsTest {

    @After
    public void clearInterruptFlag() {
        Thread.interrupted();
    }

    @Test
    public void checkInterruptedStatusReturnsWhenThreadIsNotInterrupted() throws InterruptedException {
        ThreadUtils.checkInterruptedStatus();
        assertFalse(Thread.currentThread().isInterrupted());
    }

    @Test
    public void checkInterruptedStatusThrowsAndKeepsFlagWhenThreadIsInterrupted() {
        Thread.currentThread().interrupt();

        try {
            ThreadUtils.checkInterruptedStatus();
            fail("expected InterruptedException");
        } catch (InterruptedException expected) {
        }
        assertTrue(Thread.currentThread().isInterrupted());
    }

    @Test
    public void checkInterruptedExceptionRethrowsSameInstanceAndRestoresFlag() {
        InterruptedException cause = new InterruptedException();

        try {
            ThreadUtils.checkInterruptedException(cause);
            fail("expected InterruptedException");
        } catch (InterruptedException e) {
            assertSame(cause, e);
        }
        assertTrue(Thread.currentThread().isInterrupted());
    }

    @Test
    public void checkInterruptedExceptionIgnoresOtherThrowables() throws InterruptedException {
        ThreadUtils.checkInterruptedException(new RuntimeException());
        ThreadUtils.checkInterruptedException(null);
        assertFalse(Thread.currentThread().isInterrupted());
    }
}
