// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine

package org.openintegrationengine.tools.derbytoh2;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

import com.mirth.connect.client.core.Version;
import com.mirth.connect.server.migration.ServerMigrator;

/**
 * The tool copies a 4.5.2, 4.6.0 or 4.7.0 database into tables of the current version and writes
 * the current version, without running the engine's migration steps in between. That is right only
 * while none of those steps has a migrator. This test fails when one is added, so whoever adds it
 * decides how the tool handles it.
 */
public class MigrationGuardTest {

    @Test
    public void noVersionStepAfterTheOldestSupportedVersionHasAMigrator() throws Exception {
        Method getMigrator = ServerMigrator.class.getDeclaredMethod("getMigrator", Version.class);
        getMigrator.setAccessible(true);
        ServerMigrator migrator = new ServerMigrator();

        Version oldest = Version.fromString(Conversion.SUPPORTED_VERSIONS.get(0));
        List<String> stepsWithMigrators = new ArrayList<>();
        for (Version version = oldest.getNextVersion(); version != null; version = version.getNextVersion()) {
            if (getMigrator.invoke(migrator, version) != null) {
                stepsWithMigrators.add(version.toString());
            }
        }
        assertEquals("version steps after " + oldest + " with a migrator, which the tool would skip", List.of(),
                stepsWithMigrators);
    }

    @Test
    public void everySupportedVersionIsAnEngineVersion() {
        for (String version : Conversion.SUPPORTED_VERSIONS) {
            assertNotNull(version, Version.fromString(version));
        }
    }
}
