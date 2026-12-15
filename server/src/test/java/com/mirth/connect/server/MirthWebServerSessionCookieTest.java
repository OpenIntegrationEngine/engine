// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: 2026 Justin Fritz <justin.fritz@amc-gmbh.com>

package com.mirth.connect.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Locale;

import org.apache.commons.configuration2.PropertiesConfiguration;
import org.eclipse.jetty.http.HttpCookie;
import org.eclipse.jetty.server.session.SessionHandler;
import org.junit.Test;

import com.mirth.connect.client.core.PropertiesConfigurationUtil;

public class MirthWebServerSessionCookieTest {

    private static final String PROPERTY = "server.api.sessioncookie.samesite";

    private static SessionHandler createSessionHandler(String sameSite) {
        PropertiesConfiguration mirthProperties = PropertiesConfigurationUtil.create();
        if (sameSite != null) {
            mirthProperties.setProperty(PROPERTY, sameSite);
        }
        return MirthWebServer.createApiSessionHandler(mirthProperties);
    }

    @Test
    // assert that a missing or blank property keeps the previous behavior
    public void testUnsetOrBlankLeavesAttributeUnset() {
        for (String sameSite : new String[] { null, "", "  " }) {
            SessionHandler sessionHandler = createSessionHandler(sameSite);
            assertNull(sessionHandler.getSameSite());
            assertFalse(sessionHandler.getSessionCookieConfig().isSecure());
        }
    }

    @Test
    // assert that the value is case-insensitive and surrounding whitespace is ignored
    public void testMixedCase() {
        assertEquals(HttpCookie.SameSite.LAX, createSessionHandler("lAx").getSameSite());
        assertEquals(HttpCookie.SameSite.STRICT, createSessionHandler(" STRICT ").getSameSite());
        assertEquals(HttpCookie.SameSite.NONE, createSessionHandler("none").getSameSite());
    }

    @Test
    // assert that "Strict" is parsed with a Turkish default locale, where "i".toUpperCase() is not "I"
    public void testStrictWithTurkishDefaultLocale() {
        Locale defaultLocale = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            assertEquals(HttpCookie.SameSite.STRICT, createSessionHandler("Strict").getSameSite());
        } finally {
            Locale.setDefault(defaultLocale);
        }
    }

    @Test
    // assert that None always marks the cookie Secure, because browsers reject SameSite=None without it
    public void testNoneForcesSecure() {
        SessionHandler sessionHandler = createSessionHandler("None");
        assertEquals(HttpCookie.SameSite.NONE, sessionHandler.getSameSite());
        assertTrue(sessionHandler.getSessionCookieConfig().isSecure());
    }

    @Test
    // assert that Lax and Strict do not change the Secure flag
    public void testLaxAndStrictDoNotForceSecure() {
        assertFalse(createSessionHandler("Lax").getSessionCookieConfig().isSecure());
        assertFalse(createSessionHandler("Strict").getSessionCookieConfig().isSecure());
    }

    @Test
    // assert that an invalid value leaves the attribute unset instead of failing
    public void testBadValueLeavesAttributeUnset() {
        SessionHandler sessionHandler = createSessionHandler("bogus");
        assertNull(sessionHandler.getSameSite());
        assertFalse(sessionHandler.getSessionCookieConfig().isSecure());
    }
}
