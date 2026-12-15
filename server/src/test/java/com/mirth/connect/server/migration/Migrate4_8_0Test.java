// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine

package com.mirth.connect.server.migration;

import static org.junit.Assert.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

import com.mirth.connect.donkey.testing.StaticOverride;
import com.mirth.connect.model.DriverInfo;
import com.mirth.connect.server.controllers.ConfigurationController;
import com.mirth.connect.server.controllers.ControllerFactory;
import com.mirth.connect.server.util.JtdsUsageScanner;

public class Migrate4_8_0Test {

    private static final DriverInfo MYSQL = new DriverInfo("MySQL", "com.mysql.cj.jdbc.Driver", "jdbc:mysql://host:port/dbname");
    private static final DriverInfo SHIPPED_JTDS = new DriverInfo("SQL Server/Sybase (jTDS)", "net.sourceforge.jtds.jdbc.Driver", "jdbc:jtds:sqlserver://host:port/dbname");
    // Pre-3.8 installs stored the entry under this name
    private static final DriverInfo OLD_SHIPPED_JTDS = new DriverInfo("SQL Server/Sybase", "net.sourceforge.jtds.jdbc.Driver", "jdbc:jtds:sqlserver://host:port/dbname");
    private static final DriverInfo EDITED_JTDS = new DriverInfo("Sybase", "net.sourceforge.jtds.jdbc.Driver", "jdbc:jtds:sybase://host:port/dbname");
    private static final DriverInfo MICROSOFT = new DriverInfo("Microsoft SQL Server", "com.microsoft.sqlserver.jdbc.SQLServerDriver", "jdbc:sqlserver://host:port;databaseName=dbname");

    private static StaticOverride factoryOverride;
    private static ConfigurationController configurationController;

    @BeforeClass
    public static void setup() throws Exception {
        ControllerFactory controllerFactory = mock(ControllerFactory.class);
        configurationController = mock(ConfigurationController.class);
        when(controllerFactory.createConfigurationController()).thenReturn(configurationController);
        factoryOverride = StaticOverride.install(ControllerFactory.class, "factory", controllerFactory);
    }

    @AfterClass
    public static void restoreControllerFactory() {
        if (factoryOverride != null) {
            factoryOverride.close();
        }
    }

    @Before
    public void resetMock() {
        reset(configurationController);
    }

    @Test
    public void migrate_RemovesShippedEntriesOnly() throws Exception {
        when(configurationController.getDatabaseDrivers()).thenReturn(drivers(MYSQL, SHIPPED_JTDS, OLD_SHIPPED_JTDS, EDITED_JTDS, MICROSOFT));

        migrator(false).migrate();

        verify(configurationController).setDatabaseDrivers(drivers(MYSQL, EDITED_JTDS, MICROSOFT));
        verifyScanScheduled();
    }

    @Test
    public void migrate_KeepsEntryWhenJtdsSupplied() throws Exception {
        migrator(true).migrate();

        verify(configurationController, never()).getDatabaseDrivers();
        verify(configurationController, never()).setDatabaseDrivers(any());
        verifyScanScheduled();
    }

    @Test
    public void migrate_NothingToRemove() throws Exception {
        when(configurationController.getDatabaseDrivers()).thenReturn(drivers(MYSQL, MICROSOFT));

        migrator(false).migrate();

        verify(configurationController, never()).setDatabaseDrivers(any());
        verifyScanScheduled();
    }

    @Test
    public void isJtdsAvailable_NotBundled() {
        assertEquals(false, new Migrate4_8_0().isJtdsAvailable());
    }

    private void verifyScanScheduled() {
        verify(configurationController).saveProperty(JtdsUsageScanner.SCAN_PENDING_GROUP, JtdsUsageScanner.SCAN_PENDING_NAME, "true");
    }

    private static Migrate4_8_0 migrator(boolean jtdsAvailable) {
        return new Migrate4_8_0() {
            @Override
            boolean isJtdsAvailable() {
                return jtdsAvailable;
            }
        };
    }

    private static List<DriverInfo> drivers(DriverInfo... drivers) {
        return new ArrayList<DriverInfo>(Arrays.asList(drivers));
    }
}
