/*
 * Copyright (c) Mirth Corporation. All rights reserved.
 * 
 * http://www.mirthcorp.com
 * 
 * The software in this package is published under the terms of the MPL license a copy of which has
 * been included with this distribution in the LICENSE.txt file.
 */

package com.mirth.connect.connectors.http;

import java.util.HashMap;
import java.util.Map;

import javax.servlet.ServletRequest;

import org.apache.http.config.RegistryBuilder;
import org.apache.http.conn.socket.ConnectionSocketFactory;
import org.apache.http.conn.ssl.NoopHostnameVerifier;
import org.apache.http.conn.ssl.SSLConnectionSocketFactory;
import org.apache.http.ssl.SSLContexts;
import org.eclipse.jetty.http.HttpCompliance;
import org.eclipse.jetty.http.UriCompliance;
import org.eclipse.jetty.server.HttpConnectionFactory;
import org.eclipse.jetty.server.ServerConnector;

import com.mirth.connect.donkey.model.channel.ConnectorPluginProperties;
import com.mirth.connect.donkey.server.channel.Connector;
import com.mirth.connect.server.controllers.ConfigurationController;
import com.mirth.connect.server.controllers.ControllerFactory;
import com.mirth.connect.util.MirthSSLUtil;

public class DefaultHttpConfiguration implements HttpConfiguration {

    private ConfigurationController configurationController = ControllerFactory.getFactory().createConfigurationController();

    @Override
    public void configureConnectorDeploy(Connector connector) throws Exception {
        if (connector instanceof HttpDispatcher) {
            configureSocketFactoryRegistry(null, ((HttpDispatcher) connector).getSocketFactoryRegistry());
        }
    }

    @Override
    public void configureConnectorUndeploy(Connector connector) {}

    @Override
    public void configureReceiver(HttpReceiver connector) throws Exception {
        ServerConnector listener = new ServerConnector(connector.getServer(), new HttpConnectionFactory(createHttpConfig(connector)));
        listener.setHost(connector.getHost());
        listener.setPort(connector.getPort());
        listener.setIdleTimeout(connector.getTimeout());
        connector.getServer().addConnector(listener);
    }

    /**
     * Builds the Jetty configuration the listener is created with. An implementation that overrides
     * {@link #configureReceiver(HttpReceiver)} should build its own listener from this rather than
     * repeating the settings, so that it keeps up with changes to the defaults.
     */
    protected org.eclipse.jetty.server.HttpConfiguration createHttpConfig(HttpReceiver connector) {
        org.eclipse.jetty.server.HttpConfiguration httpConfig = new org.eclipse.jetty.server.HttpConfiguration();
        httpConfig.setSendServerVersion(false);
        httpConfig.setSendXPoweredBy(false);
        httpConfig.setRequestHeaderSize(connector.getRequestHeaderSize());
        /*
         * Jetty 12 rejects request paths and Host headers that Jetty 9 passed to the channel. The
         * senders are other systems, which are not upgraded along with the engine, so the listener
         * keeps accepting what it accepted before. None of this is good practice, and a new
         * listener would be better off without it; it is here for backwards compatibility only.
         *
         * Paths: Jetty's LEGACY mode allows empty and dot segments (//, %2e%2e), encoded slashes,
         * percent signs, backslashes and control characters (%2F, %25, %5C, %0A), %u escapes,
         * incomplete UTF-8 escapes and a fragment. Jetty 9 also passed on characters that should
         * have been encoded, such as a vertical bar or a backslash, and escapes that are not UTF-8
         * (%E9), so those are added. It rejected a URL with a user name in it, which LEGACY would
         * allow, so that is removed.
         */
        httpConfig.setUriCompliance(UriCompliance.LEGACY.with("JETTY_9_LISTENER", UriCompliance.Violation.ILLEGAL_PATH_CHARACTERS, UriCompliance.Violation.BAD_UTF8_ENCODING).without("JETTY_9_LISTENER", UriCompliance.Violation.USER_INFO));
        /*
         * Host: Jetty 9 dispatched a request with more than one Host header, or with one that
         * differs from the host in a full request URL.
         *
         * Two things Jetty 9 accepted are deliberately not allowed again, although Jetty 12 has a
         * setting for each. LF_CHUNK_TERMINATION would accept a chunked body whose lines end in a
         * bare line feed; reading chunk framing leniently is a known way to smuggle a request past
         * a proxy. UNSAFE_HOST_HEADER would accept a Host header that is not a host name, but with
         * it Jetty also stops rejecting a Host header with a bad port, and the listener then fails
         * on it with a 500.
         */
        httpConfig.setHttpCompliance(HttpCompliance.RFC9110.with("JETTY_9_LISTENER", HttpCompliance.Violation.DUPLICATE_HOST_HEADERS, HttpCompliance.Violation.MISMATCHED_AUTHORITY));
        /*
         * Jetty replaces a header value it knows with its own spelling of it, whatever case it was
         * sent in. Jetty 9 spelled the charset of a common Content-Type in upper case and Jetty 12
         * spells it in lower case, so "text/plain; charset=UTF-8" would reach the channel changed.
         * With this set, header values reach the channel as they were sent. That is what Jetty 9
         * gave for a sender that used Jetty 9's spelling, and a change for one that did not.
         */
        httpConfig.setHeaderCacheCaseSensitive(true);
        return httpConfig;
    }

    @Override
    public void configureDispatcher(HttpDispatcher connector, HttpDispatcherProperties connectorProperties) throws Exception {}

    @Override
    public void configureSocketFactoryRegistry(ConnectorPluginProperties properties, RegistryBuilder<ConnectionSocketFactory> registry) throws Exception {
        String[] enabledProtocols = MirthSSLUtil.getEnabledHttpsProtocols(configurationController.getHttpsClientProtocols());
        String[] enabledCipherSuites = MirthSSLUtil.getEnabledHttpsCipherSuites(configurationController.getHttpsCipherSuites());
        SSLConnectionSocketFactory sslConnectionSocketFactory = new SSLConnectionSocketFactory(SSLContexts.createSystemDefault(), enabledProtocols, enabledCipherSuites, NoopHostnameVerifier.INSTANCE);
        registry.register("https", sslConnectionSocketFactory);
    }

    @Override
    public Map<String, Object> getRequestInformation(ServletRequest request) {
        return new HashMap<String, Object>();
    }
}