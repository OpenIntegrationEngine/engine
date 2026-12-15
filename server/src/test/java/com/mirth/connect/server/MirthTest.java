// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine

package com.mirth.connect.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

/** Which database the server closes when it stops, and through which URL. */
public class MirthTest {

    private static final String FILE_URL = "jdbc:h2:file:/opt/oie/appdata/mirthdb;DB_CLOSE_ON_EXIT=FALSE;WRITE_DELAY=0;LOCK_TIMEOUT=60000";

    @Test
    public void getShutdownUrl_EmbeddedH2_AddsIfExists() {
        assertEquals(FILE_URL + ";IFEXISTS=TRUE", Mirth.getShutdownUrl("h2", FILE_URL));
    }

    @Test
    public void getShutdownUrl_AutoServer_AddsIfExists() {
        String url = "jdbc:h2:file:/opt/oie/appdata/mirthdb;AUTO_SERVER=TRUE;WRITE_DELAY=0;LOCK_TIMEOUT=60000";

        assertEquals(url + ";IFEXISTS=TRUE", Mirth.getShutdownUrl("h2", url));
    }

    /** H2 refuses a URL that sets IFEXISTS twice to different values, so a URL that already sets it is left unchanged. */
    @Test
    public void getShutdownUrl_UrlSetsIfExists_UsedAsIs() {
        assertEquals(FILE_URL + ";IFEXISTS=TRUE", Mirth.getShutdownUrl("h2", FILE_URL + ";IFEXISTS=TRUE"));
        assertEquals(FILE_URL + ";ifexists=false", Mirth.getShutdownUrl("h2", FILE_URL + ";ifexists=false"));
    }

    /** A separate H2 server is left running. */
    @Test
    public void getShutdownUrl_SeparateH2Server_NotShutDown() {
        assertNull(Mirth.getShutdownUrl("h2", "jdbc:h2:tcp://localhost:9092/mirthdb"));
        assertNull(Mirth.getShutdownUrl("h2", "jdbc:h2:ssl://localhost:9092/mirthdb"));
    }

    @Test
    public void getShutdownUrl_OtherDatabaseOrNoUrl_NotShutDown() {
        assertNull(Mirth.getShutdownUrl("postgres", "jdbc:postgresql://localhost:5432/mirthdb"));
        assertNull(Mirth.getShutdownUrl(null, FILE_URL));
        assertNull(Mirth.getShutdownUrl("h2", null));
    }
}
