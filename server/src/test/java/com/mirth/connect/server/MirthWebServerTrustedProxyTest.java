// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine

package com.mirth.connect.server;

import static org.junit.Assert.assertEquals;

import java.io.IOException;

import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.apache.commons.configuration2.PropertiesConfiguration;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClients;
import org.apache.http.util.EntityUtils;
import org.eclipse.jetty.server.HttpConfiguration;
import org.eclipse.jetty.server.HttpConnectionFactory;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.server.handler.AbstractHandler;
import org.junit.After;
import org.junit.Test;

import com.mirth.connect.client.core.PropertiesConfigurationUtil;

/**
 * Sends forwarded headers from 127.0.0.1 to a real Jetty connector configured by
 * MirthWebServer.addTrustedProxyCustomizer, and checks what the request reports.
 */
public class MirthWebServerTrustedProxyTest {

    private Server server;

    @After
    public void tearDown() throws Exception {
        if (server != null) {
            server.stop();
            server = null;
        }
    }

    @Test
    // assert that forwarded headers are ignored when no proxy is configured
    public void testBlankIgnoresForwardedHeaders() throws Exception {
        assertEquals("127.0.0.1 false", sendForwardedRequest(null));
        assertEquals("127.0.0.1 false", sendForwardedRequest(""));
    }

    @Test
    // assert that forwarded headers are applied when the connection comes from a listed proxy
    public void testTrustedPeerAppliesForwardedHeaders() throws Exception {
        assertEquals("10.0.0.5 true", sendForwardedRequest("127.0.0.1"));
        assertEquals("10.0.0.5 true", sendForwardedRequest(" 192.168.1.5, 127.0.0.0/8 "));
    }

    @Test
    // assert that forwarded headers are ignored when the connection comes from an unlisted address
    public void testUntrustedPeerIgnoresForwardedHeaders() throws Exception {
        assertEquals("127.0.0.1 false", sendForwardedRequest("10.0.0.0/8"));
    }

    @Test
    // assert that an invalid entry is skipped instead of stopping the connector from starting
    public void testInvalidEntryIsSkipped() throws Exception {
        assertEquals("127.0.0.1 false", sendForwardedRequest("172.30.0.10x"));
        assertEquals("127.0.0.1 false", sendForwardedRequest("proxy.example.com"));
        assertEquals("10.0.0.5 true", sendForwardedRequest("172.30.0.10x, 127.0.0.1"));
    }

    private String sendForwardedRequest(String trustedProxies) throws Exception {
        PropertiesConfiguration mirthProperties = PropertiesConfigurationUtil.create();
        if (trustedProxies != null) {
            mirthProperties.setProperty("server.api.trustedproxies", trustedProxies);
        }
        int port = startServer(mirthProperties);

        try (CloseableHttpClient client = HttpClients.createDefault()) {
            HttpGet get = new HttpGet("http://127.0.0.1:" + port + "/");
            get.addHeader("X-Forwarded-For", "10.0.0.5");
            get.addHeader("X-Forwarded-Proto", "https");

            try (CloseableHttpResponse response = client.execute(get)) {
                return EntityUtils.toString(response.getEntity());
            }
        } finally {
            server.stop();
            server = null;
        }
    }

    private int startServer(PropertiesConfiguration mirthProperties) throws Exception {
        server = new Server();

        HttpConfiguration config = new HttpConfiguration();
        MirthWebServer.addTrustedProxyCustomizer(config, mirthProperties);
        ServerConnector connector = new ServerConnector(server, new HttpConnectionFactory(config));
        connector.setHost("127.0.0.1");
        connector.setPort(0);
        server.addConnector(connector);

        server.setHandler(new AbstractHandler() {
            @Override
            public void handle(String target, Request baseRequest, HttpServletRequest request, HttpServletResponse response) throws IOException, ServletException {
                baseRequest.setHandled(true);
                response.setStatus(HttpServletResponse.SC_OK);
                response.getWriter().print(request.getRemoteAddr() + " " + request.isSecure());
            }
        });

        server.start();
        return connector.getLocalPort();
    }
}
