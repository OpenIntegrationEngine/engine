// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine

package com.mirth.connect.plugins.datapruner;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Properties;

import org.junit.After;
import org.junit.Test;

public class DefaultDataPrunerControllerTest {

    private final DefaultDataPrunerController controller = new DefaultDataPrunerController();

    @After
    public void stopScheduler() throws Exception {
        controller.stop(false);
    }

    @Test
    public void disabledPrunerIsNotScheduled() throws Exception {
        controller.init(prunerProperties(false));

        assertEquals("Not scheduled", controller.getStatusMap().get("nextProcess"));
    }

    @Test
    public void disabledPrunerIsNotScheduledAfterUpdate() throws Exception {
        controller.init(prunerProperties(true));
        controller.update(prunerProperties(false));

        assertEquals("Not scheduled", controller.getStatusMap().get("nextProcess"));
    }

    @Test
    public void enabledPrunerShowsNextRun() throws Exception {
        controller.init(prunerProperties(true));

        String nextProcess = controller.getStatusMap().get("nextProcess");
        assertTrue(nextProcess, nextProcess.startsWith("Scheduled "));
    }

    private static Properties prunerProperties(boolean enabled) {
        Properties properties = new Properties();
        properties.setProperty("enabled", String.valueOf(enabled));
        return properties;
    }
}
