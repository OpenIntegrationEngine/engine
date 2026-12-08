// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine

package com.mirth.connect.server.migration;

import java.util.Iterator;
import java.util.List;

import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.mirth.connect.model.DatabaseSettings;
import com.mirth.connect.model.DriverInfo;
import com.mirth.connect.model.util.MigrationException;
import com.mirth.connect.server.controllers.ConfigurationController;
import com.mirth.connect.server.controllers.ControllerFactory;
import com.mirth.connect.server.util.JtdsSupport;
import com.mirth.connect.server.util.JtdsUsageScanner;

/**
 * jTDS is no longer bundled. Removes the stock jTDS entry from the stored Database Reader/Writer
 * driver list unless the user has put the driver on the server classpath, and schedules the
 * one-time report of configuration that still refers to jTDS. Channels are not rewritten: jTDS
 * URL properties don't map one-to-one onto the Microsoft driver's.
 */
public class Migrate4_8_0 extends Migrator {

    static final String SHIPPED_JTDS_TEMPLATE = "jdbc:jtds:sqlserver://host:port/dbname";

    private Logger logger = LogManager.getLogger(getClass());

    @Override
    public void migrate() throws MigrationException {
        ConfigurationController configurationController = ControllerFactory.getFactory().createConfigurationController();

        try {
            if (!isJtdsAvailable()) {
                List<DriverInfo> drivers = configurationController.getDatabaseDrivers();
                boolean changed = false;

                for (Iterator<DriverInfo> it = drivers.iterator(); it.hasNext();) {
                    DriverInfo driver = it.next();

                    // An entry the user edited is theirs to keep
                    if (StringUtils.equals(driver.getClassName(), DatabaseSettings.JTDS_DRIVER) && StringUtils.equals(driver.getTemplate(), SHIPPED_JTDS_TEMPLATE)) {
                        logger.info("Removing the jTDS driver \"" + driver.getName() + "\" from the database driver list, since it is no longer included. " + JtdsSupport.seeDocs() + ".");
                        it.remove();
                        changed = true;
                    }
                }

                if (changed) {
                    configurationController.setDatabaseDrivers(drivers);
                }
            }

            configurationController.saveProperty(JtdsUsageScanner.SCAN_PENDING_GROUP, JtdsUsageScanner.SCAN_PENDING_NAME, Boolean.TRUE.toString());
        } catch (Exception e) {
            throw new MigrationException(e);
        }
    }

    boolean isJtdsAvailable() {
        return JtdsSupport.isDriverAvailable(getClass().getClassLoader());
    }

    @Override
    public void migrateSerializedData() throws MigrationException {}
}
