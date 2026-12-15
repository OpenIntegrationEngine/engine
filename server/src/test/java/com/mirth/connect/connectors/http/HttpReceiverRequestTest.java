// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine

package com.mirth.connect.connectors.http;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.StringUtils;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.eclipse.jetty.server.HttpConnectionFactory;
import org.eclipse.jetty.server.SecureRequestCustomizer;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.server.SslConnectionFactory;
import org.eclipse.jetty.util.ssl.SslContextFactory;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.mirth.connect.donkey.model.channel.ConnectorPluginProperties;
import com.mirth.connect.donkey.model.message.RawMessage;
import com.mirth.connect.donkey.model.message.Response;
import com.mirth.connect.donkey.model.message.Status;
import com.mirth.connect.donkey.server.channel.Channel;
import com.mirth.connect.donkey.server.channel.DispatchResult;
import com.mirth.connect.donkey.server.event.EventDispatcher;
import com.mirth.connect.donkey.testing.StaticOverride;
import com.mirth.connect.plugins.httpauth.basic.BasicHttpAuthProperties;
import com.mirth.connect.plugins.httpauth.digest.DigestHttpAuthProperties;
import com.mirth.connect.server.controllers.ConfigurationController;
import com.mirth.connect.server.controllers.ControllerFactory;
import com.mirth.connect.server.controllers.EventController;
import com.mirth.connect.userutil.MessageHeaders;
import com.mirth.connect.userutil.MessageParameters;

/**
 * Characterizes how the HTTP Listener turns requests into messages and responses: what reaches the
 * channel (raw data and source map) and what the sender gets back. The requests are written to a
 * plain socket so that each test controls the exact bytes, including ones an HTTP client library
 * would refuse to send or would normalize first.
 *
 * These tests record current behavior, odd parts included. A change that makes one fail changes
 * what senders or channels see.
 */
public class HttpReceiverRequestTest {

    private static final String CHANNEL_ID = "a2b1c3d4-0000-0000-0000-000000000001";
    private static final String CLOSE = "Connection: close\r\n";

    private static StaticOverride factoryOverride;

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private RecordingReceiver receiver;

    @BeforeClass
    public static void setupBeforeClass() {
        ControllerFactory controllerFactory = mock(ControllerFactory.class);
        when(controllerFactory.createConfigurationController()).thenReturn(mock(ConfigurationController.class));
        when(controllerFactory.createEventController()).thenReturn(mock(EventController.class));

        factoryOverride = StaticOverride.install(ControllerFactory.class, "factory", controllerFactory);
    }

    @AfterClass
    public static void restoreControllerFactory() {
        if (factoryOverride != null) {
            factoryOverride.close();
        }
    }

    @After
    public void tearDown() throws Exception {
        if (receiver != null) {
            receiver.stop();
            receiver.onUndeploy();
            receiver = null;
        }
    }

    @Test
    public void testBodyHeadersAndQueryReachTheChannel() throws Exception {
        start(new HttpReceiverProperties());

        HttpResult result = send("POST /a/b?x=1&x=2&y= HTTP/1.1\r\nHost: localhost\r\nContent-Type: text/plain\r\nX-Multi: one\r\nX-Multi: two\r\nx-case: Value\r\nContent-Length: 5\r\n" + CLOSE + "\r\nhello");

        assertEquals(200, result.status);
        assertEquals("text/plain;charset=utf-8", result.header("content-type"));
        assertEquals("ok-response", result.bodyText());

        RawMessage message = receiver.onlyMessage();
        assertEquals("hello", message.getRawData());
        Map<String, Object> sourceMap = message.getSourceMap();
        assertEquals("POST", sourceMap.get("method"));
        assertEquals("http://localhost/a/b", sourceMap.get("url"));
        assertEquals("/a/b?x=1&x=2&y=", sourceMap.get("uri"));
        assertEquals("x=1&x=2&y=", sourceMap.get("query"));
        assertEquals("/a/b", sourceMap.get("contextPath"));
        assertEquals("HTTP/1.1", sourceMap.get("protocol"));
        assertEquals("127.0.0.1", sourceMap.get("remoteAddress"));
        assertEquals("127.0.0.1", sourceMap.get("localAddress"));
        assertEquals(receiver.port(), sourceMap.get("localPort"));
        assertEquals("{x=[1, 2], y=[]}", sortedParameters(sourceMap));
        assertEquals("{connection=[close], content-length=[5], content-type=[text/plain], host=[localhost], x-case=[Value], x-multi=[one, two]}", sortedHeaders(sourceMap));
    }

    @Test
    public void testResponseCarriesNoServerOrPoweredByHeader() throws Exception {
        start(new HttpReceiverProperties());

        HttpResult result = send("POST /a HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");

        assertEquals(200, result.status);
        assertNull(result.header("server"));
        assertNull(result.header("x-powered-by"));
        assertTrue(result.headers.containsKey("date"));
    }

    /**
     * Jetty 12 does not say whether the request line carried a full URL, so the uri is the path and
     * query, as for any other request; Jetty 9 gave the full URL.
     */
    @Test
    public void testAbsoluteFormTarget() throws Exception {
        start(new HttpReceiverProperties());

        Map<String, Object> sourceMap = dispatched("POST http://example.com:1234/a?q=1 HTTP/1.1\r\nHost: example.com:1234\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
        assertEquals("http://example.com:1234/a", sourceMap.get("url"));
        assertEquals("/a?q=1", sourceMap.get("uri"));
        assertEquals("/a", sourceMap.get("contextPath"));

        // The URL comes from the request target, not from a Host header that disagrees with it
        sourceMap = dispatched("POST http://example.com/a HTTP/1.1\r\nHost: other.org\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
        assertEquals("http://example.com/a", sourceMap.get("url"));
        assertEquals("{connection=[close], content-length=[0], host=[other.org]}", sortedHeaders(sourceMap));
    }

    /**
     * On a TLS listener the "uri" value is the whole URL for every request, not the path and query
     * as on a plain one.
     */
    @Test
    public void testTlsListenerReportsTheWholeUrlAsTheUri() throws Exception {
        start(new HttpReceiverProperties(), TlsHttpConfiguration.class);

        assertEquals(200, sendTls("POST /a/b?x=1 HTTP/1.1\r\nHost: localhost\r\nContent-Length: 5\r\n" + CLOSE + "\r\nhello").status);

        RawMessage message = receiver.onlyMessage();
        assertEquals("hello", message.getRawData());
        Map<String, Object> sourceMap = message.getSourceMap();
        assertEquals("https://localhost/a/b", sourceMap.get("url"));
        assertEquals("https://localhost/a/b?x=1", sourceMap.get("uri"));
        assertEquals("x=1", sourceMap.get("query"));
        assertEquals("/a/b", sourceMap.get("contextPath"));

        // The host and port are the ones in the Host header
        receiver.received.clear();
        assertEquals(200, sendTls("POST /a HTTP/1.1\r\nHost: example.com:8443\r\nContent-Length: 0\r\n" + CLOSE + "\r\n").status);
        sourceMap = receiver.onlyMessage().getSourceMap();
        assertEquals("https://example.com:8443/a", sourceMap.get("url"));
        assertEquals("https://example.com:8443/a", sourceMap.get("uri"));
    }

    @Test
    public void testPercentEncodingStaysInThePathAndIsDecodedInParameters() throws Exception {
        start(new HttpReceiverProperties());

        assertPathPassedThrough("/a%20b");
        assertPathPassedThrough("/a%2Fb");
        assertPathPassedThrough("/a%5Cb");
        // An escape that is not valid UTF-8 is passed through too
        assertPathPassedThrough("/%E9");
        // So are an incomplete UTF-8 sequence, a %u escape and escaped control characters
        assertPathPassedThrough("/%C3");
        assertPathPassedThrough("/%u0041");
        assertPathPassedThrough("/a%0Ab");
        assertPathPassedThrough("/a%7Fb");
        assertPathPassedThrough("/a%25b");

        Map<String, Object> sourceMap = dispatched("POST /%C3%A9?n=%C3%A9 HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
        assertEquals("/%C3%A9", sourceMap.get("contextPath"));
        assertEquals("{n=[é]}", sortedParameters(sourceMap));
    }

    @Test
    public void testUnusualPathsArePassedThroughUnresolved() throws Exception {
        start(new HttpReceiverProperties());

        assertPathPassedThrough("/a/../b");
        assertPathPassedThrough("/a/%2e%2e/b");
        assertPathPassedThrough("/a/%2e/b");
        assertPathPassedThrough("//a//b");
        assertPathPassedThrough("/a;p=1/b;q=2");
        assertPathPassedThrough("/a\\b");
        // Other characters that a URL may only carry encoded are passed through as sent too
        for (String character : new String[] { "\"", "<", ">", "{", "}", "|", "^", "`", "[", "]" }) {
            assertPathPassedThrough("/a" + character + "b");
        }
        // A DEL byte is rejected. Jetty 9 passed it through, and Jetty 12 has no setting for it.
        assertRejected(400, "POST /a\u007fb HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
    }

    @Test
    public void testUnencodedPunctuationInTheQueryIsPassedThrough() throws Exception {
        start(new HttpReceiverProperties());

        Map<String, Object> sourceMap = dispatched("POST /a?msh=MSH|^~\\&x={\"a\":[1]} HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
        assertEquals("/a?msh=MSH|^~\\&x={\"a\":[1]}", sourceMap.get("uri"));
        assertEquals("msh=MSH|^~\\&x={\"a\":[1]}", sourceMap.get("query"));
        assertEquals("{msh=[MSH|^~\\], x=[{\"a\":[1]}]}", sortedParameters(sourceMap));
    }

    @Test
    public void testRawUtf8BytesInThePathAreDecoded() throws Exception {
        start(new HttpReceiverProperties());

        byte[] request = concat(latin1("POST /"), new byte[] { (byte) 0xC3, (byte) 0xA9 }, latin1(" HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n" + CLOSE + "\r\n"));
        HttpResult result = send(request);

        assertEquals(200, result.status);
        Map<String, Object> sourceMap = receiver.onlyMessage().getSourceMap();
        assertEquals("http://localhost/é", sourceMap.get("url"));
        assertEquals("/é", sourceMap.get("contextPath"));
    }

    @Test
    public void testFragmentIsDropped() throws Exception {
        start(new HttpReceiverProperties());

        Map<String, Object> sourceMap = dispatched("POST /a#frag HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
        assertEquals("http://localhost/a", sourceMap.get("url"));
        assertEquals("/a", sourceMap.get("uri"));
    }

    @Test
    public void testPathsJettyRejectsNeverReachTheChannel() throws Exception {
        start(new HttpReceiverProperties());

        assertRejected(400, "POST /../b HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
        assertRejected(400, "POST /a%00b HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
        assertRejected(400, "POST /a%zz HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
        assertRejected(400, "POST /a/..;/b HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
        assertRejected(400, "POST /a b HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
        // A URL that carries a user name and password
        assertRejected(400, "POST http://user:pw@example.com/a HTTP/1.1\r\nHost: example.com\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
    }

    /**
     * Jetty 9 rejected these with 400. Jetty 12 could only do so by also rejecting paths that Jetty
     * 9 accepted. An encoded slash is no longer decoded before the path is checked for climbing
     * above the root, and a byte above 127 that is not part of a UTF-8 character arrives as the
     * replacement character, U+FFFD.
     */
    @Test
    public void testPathsJettyNoLongerRejects() throws Exception {
        start(new HttpReceiverProperties());

        assertPathPassedThrough("/..%2Fb");

        Map<String, Object> sourceMap = dispatched("POST /é HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
        assertEquals("/\ufffd", sourceMap.get("contextPath"));

        sourceMap = dispatched("POST /a?q=é HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
        assertEquals("q=\ufffd", sourceMap.get("query"));
    }

    /**
     * An invalid escape in the query is not caught by Jetty when the request arrives, but by the
     * listener when it reads the parameters, so the sender gets the listener's error response.
     */
    @Test
    public void testInvalidQueryEscapeIsAnErrorResponse() throws Exception {
        start(new HttpReceiverProperties());

        HttpResult result = send("POST /a?q=%zz&r=1 HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");

        assertEquals(500, result.status);
        assertEquals("text/plain", result.header("content-type"));
        assertEquals("HttpException.IllegalArgumentException: 400: Bad query", result.bodyText());
        assertTrue(receiver.received.isEmpty());
    }

    @Test
    public void testHostHeaderHandling() throws Exception {
        start(new HttpReceiverProperties());

        // HTTP/1.0 needs no Host, and the URL falls back to the address the request arrived on
        HttpResult result = send("POST /a HTTP/1.0\r\nContent-Length: 2\r\n\r\nhi");
        assertEquals(200, result.status);
        RawMessage message = receiver.onlyMessage();
        assertEquals("hi", message.getRawData());
        assertEquals("http://127.0.0.1:" + receiver.port() + "/a", message.getSourceMap().get("url"));
        assertEquals("HTTP/1.0", message.getSourceMap().get("protocol"));

        assertRejected(400, "POST /a HTTP/1.1\r\nContent-Length: 2\r\n" + CLOSE + "\r\nhi");

        // With two Host headers the URL uses the last one. RFC 9112 says to reject the request; this
        // records what the listener does, not what it should do.
        Map<String, Object> sourceMap = dispatched("POST /a HTTP/1.1\r\nHost: a\r\nHost: b\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
        assertEquals("http://b/a", sourceMap.get("url"));
        assertEquals("{connection=[close], content-length=[0], host=[a, b]}", sortedHeaders(sourceMap));
    }

    /**
     * Jetty 12 rejects a Host header that has no value or is not a host name. Jetty 9 only checked
     * that a port in it was a number, and dispatched these with whatever the header held as the
     * host in the URL. An empty Host header cannot be allowed again; the others could, but only
     * with a setting that turns a bad port into the listener's own error response.
     */
    @Test
    public void testHostHeaderThatIsNotAHostName() throws Exception {
        start(new HttpReceiverProperties());

        assertRejected(400, "POST /a HTTP/1.1\r\nHost:\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
        assertRejected(400, "POST /a HTTP/1.1\r\nHost: a b\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
        assertRejected(400, "POST /a HTTP/1.1\r\nHost: a, b\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
        assertRejected(400, "POST /a HTTP/1.1\r\nHost: user@a\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");

        // The same Host header twice
        Map<String, Object> sourceMap = dispatched("POST /a HTTP/1.1\r\nHost: a\r\nHost: a\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
        assertEquals("http://a/a", sourceMap.get("url"));
        assertEquals("{connection=[close], content-length=[0], host=[a, a]}", sortedHeaders(sourceMap));

        // The host is reported in the case it was sent in
        assertEquals("http://LOCALHOST:8080/a", dispatched("POST /a HTTP/1.1\r\nHost: LOCALHOST:8080\r\nContent-Length: 0\r\n" + CLOSE + "\r\n").get("url"));

        assertRejected(400, "POST /a HTTP/1.1\r\nHost: a:b\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
        assertRejected(400, "POST /a HTTP/1.1\r\nHost: localhost:99999\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
    }

    @Test
    public void testAmbiguousFramingIsRejected() throws Exception {
        start(new HttpReceiverProperties());

        assertRejected(400, "POST /a HTTP/1.1\r\nHost: localhost\r\nContent-Length: 3\r\nTransfer-Encoding: chunked\r\n" + CLOSE + "\r\n2\r\nhi\r\n0\r\n\r\n");
        assertRejected(400, "POST /a HTTP/1.1\r\nHost: localhost\r\nContent-Length: 2\r\nContent-Length: 3\r\n" + CLOSE + "\r\nhi");
        assertRejected(400, "POST /a HTTP/1.1\r\nHost: localhost\r\nX-Fold: a\r\n b\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
        assertRejected(400, "POST /a HTTP/1.1\r\nHost: localhost\r\nX-Bad : v\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
        assertRejected(400, "POST /a HTTP/1.1\r\nHost: localhost\r\nX-T\t: v\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
    }

    @Test
    public void testUnsupportedProtocolsAreRejected() throws Exception {
        start(new HttpReceiverProperties());

        assertRejected(505, "GET /a\r\n\r\n");
        assertRejected(505, "POST /a HTTP/1.2\r\nHost: localhost\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
        assertRejected(426, "PRI * HTTP/2.0\r\n\r\nSM\r\n\r\n");
    }

    @Test
    public void testUriLongerThanTheHeaderSizeIsRejected() throws Exception {
        start(new HttpReceiverProperties());

        StringBuilder path = new StringBuilder("/");
        for (int i = 0; i < 9000; i++) {
            path.append('a');
        }
        assertRejected(414, "POST " + path + " HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
    }

    @Test
    public void testHeadersLargerThanTheHeaderSizeAreRejected() throws Exception {
        start(new HttpReceiverProperties());

        assertRejected(431, "POST /a HTTP/1.1\r\nHost: localhost\r\nX-Long: " + StringUtils.repeat('h', 9000) + "\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
    }

    @Test
    public void testTwoRequestsOnOneConnection() throws Exception {
        start(new HttpReceiverProperties());

        HttpResult result = send("POST /a HTTP/1.1\r\nHost: localhost\r\nContent-Length: 1\r\n\r\n1POST /b HTTP/1.1\r\nHost: localhost\r\nContent-Length: 1\r\n" + CLOSE + "\r\n2");

        // The first response is not followed by a close, and the second one comes after it
        assertEquals(200, result.status);
        assertNull(result.header("connection"));
        assertTrue(result.bodyText(), result.bodyText().startsWith("ok-responseHTTP/1.1 200 OK\r\n"));
        assertTrue(result.bodyText(), result.bodyText().endsWith("\r\n\r\nok-response"));
        assertEquals(2, receiver.received.size());
        assertEquals("1", receiver.received.get(0).getRawData());
        assertEquals("2", receiver.received.get(1).getRawData());
    }

    @Test
    public void testBareLineFeedsAreAccepted() throws Exception {
        start(new HttpReceiverProperties());

        HttpResult result = send("POST /a HTTP/1.1\nHost: localhost\nContent-Length: 2\nConnection: close\n\nhi");

        assertEquals(200, result.status);
        assertEquals("hi", receiver.onlyMessage().getRawData());
    }

    @Test
    public void testChunkedBodyIsDecoded() throws Exception {
        start(new HttpReceiverProperties());

        HttpResult result = send("POST /a HTTP/1.1\r\nHost: localhost\r\nTransfer-Encoding: chunked\r\n" + CLOSE + "\r\n2\r\nhi\r\n3;ext=1\r\nyou\r\n0\r\n\r\n");
        assertEquals(200, result.status);
        assertEquals("hiyou", receiver.onlyMessage().getRawData());

        receiver.received.clear();
        result = send("POST /a HTTP/1.1\r\nHost: localhost\r\nTransfer-Encoding: chunked\r\n" + CLOSE + "\r\n2;a=\"x\"\r\nhi\r\n0\r\n\r\n");
        assertEquals(200, result.status);
        assertEquals("hi", receiver.onlyMessage().getRawData());
    }

    /**
     * These bodies do not follow RFC 9112, which requires CRLF line endings and nothing between the
     * chunk size and its extensions or line end. Jetty 9 decoded them; Jetty 12 stops reading, and
     * the sender gets the listener's error response. The listener does not relax this: reading
     * chunk framing leniently is a known way to smuggle a request past a proxy.
     */
    @Test
    public void testChunkedBodyWithLooseFramingIsRejected() throws Exception {
        start(new HttpReceiverProperties());

        String[] bodies = {
                // Line feeds without carriage returns, after every line or after the chunk data only
                "2\nhi\n0\n\n", "2\r\nhi\n0\r\n\r\n",
                // A space after the chunk size
                "2 \r\nhi\r\n0\r\n\r\n",
                // A chunk extension with no name, and a quoted one that is never closed
                "2;\r\nhi\r\n0\r\n\r\n", "2;a=\"x\r\nhi\r\n0\r\n\r\n" };
        for (String body : bodies) {
            receiver.received.clear();
            HttpResult result = send("POST /a HTTP/1.1\r\nHost: localhost\r\nTransfer-Encoding: chunked\r\n" + CLOSE + "\r\n" + body);
            assertEquals(body, 500, result.status);
            assertTrue(body, receiver.received.isEmpty());
        }
    }

    /**
     * A client that sends Expect: 100-continue waits for the interim response before sending the
     * body.
     */
    @Test
    public void testExpectContinueIsHonored() throws Exception {
        start(new HttpReceiverProperties());

        try (Socket socket = new Socket("127.0.0.1", receiver.port())) {
            socket.setSoTimeout(10000);
            OutputStream out = socket.getOutputStream();
            out.write(latin1("POST /a HTTP/1.1\r\nHost: localhost\r\nExpect: 100-continue\r\nContent-Length: 2\r\n" + CLOSE + "\r\n"));
            out.flush();

            InputStream in = socket.getInputStream();
            ByteArrayOutputStream interim = new ByteArrayOutputStream();
            while (!new String(interim.toByteArray(), StandardCharsets.ISO_8859_1).endsWith("\r\n\r\n")) {
                int b = in.read();
                assertTrue("connection closed before the interim response", b >= 0);
                interim.write(b);
            }
            assertTrue(new String(interim.toByteArray(), StandardCharsets.ISO_8859_1).startsWith("HTTP/1.1 100 "));

            out.write(latin1("hi"));
            out.flush();
            assertEquals(200, HttpResult.parse(IOUtils.toByteArray(in)).status);
        }
        assertEquals("hi", receiver.onlyMessage().getRawData());
    }

    @Test
    public void testExpectContinueWithTheBodyAlreadySent() throws Exception {
        start(new HttpReceiverProperties());

        HttpResult result = send("POST /a HTTP/1.1\r\nHost: localhost\r\nExpect: 100-continue\r\nContent-Length: 2\r\n" + CLOSE + "\r\nhi");

        // Jetty 12 sends the interim response even though the body has arrived; Jetty 9 did not
        assertEquals(Collections.singletonList(100), result.interim);
        assertEquals(200, result.status);
        assertEquals("hi", receiver.onlyMessage().getRawData());

        // It sends one to an HTTP/1.0 client too, which Jetty 9 did not either
        receiver.received.clear();
        result = send("POST /a HTTP/1.0\r\nExpect: 100-continue\r\nContent-Length: 2\r\n\r\nhi");
        assertEquals(Collections.singletonList(100), result.interim);
        assertEquals(200, result.status);
        assertEquals("hi", receiver.onlyMessage().getRawData());

        // A request that says it has no body gets none. Jetty 9 sent one here.
        receiver.received.clear();
        result = send("POST /a HTTP/1.1\r\nHost: localhost\r\nExpect: 100-continue\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
        assertEquals(Collections.emptyList(), result.interim);
        assertEquals(200, result.status);
        assertEquals(1, receiver.received.size());
    }

    /**
     * Reading the parameters consumes a form body, so the message is empty and the form fields only
     * appear in the parameters. The default binary MIME types include application/, so the empty
     * message is also marked binary.
     */
    @Test
    public void testFormBodyIsConsumedIntoParameters() throws Exception {
        start(new HttpReceiverProperties());

        HttpResult result = send("POST /a?c=3 HTTP/1.1\r\nHost: localhost\r\nContent-Type: application/x-www-form-urlencoded\r\nContent-Length: 7\r\n" + CLOSE + "\r\na=1&b=2");
        assertEquals(200, result.status);
        RawMessage message = receiver.onlyMessage();
        assertEquals("", new String(message.getRawBytes(), StandardCharsets.UTF_8));
        assertTrue(message.isBinary());
        assertEquals("{a=[1], b=[2], c=[3]}", sortedParameters(message.getSourceMap()));

        receiver.received.clear();
        Map<String, Object> sourceMap = dispatched("POST /a HTTP/1.1\r\nHost: localhost\r\nContent-Type: application/x-www-form-urlencoded; charset=UTF-8\r\nContent-Length: 9\r\n" + CLOSE + "\r\nn=%C3%A9x");
        assertEquals("{n=[éx]}", sortedParameters(sourceMap));
    }

    @Test
    public void testBodyCharsetAndBinaryContent() throws Exception {
        start(new HttpReceiverProperties());

        HttpResult result = send(concat(latin1("POST /a HTTP/1.1\r\nHost: localhost\r\nContent-Type: text/plain; charset=ISO-8859-1\r\nContent-Length: 4\r\n" + CLOSE + "\r\ncaf"), new byte[] { (byte) 0xE9 }));
        assertEquals(200, result.status);
        assertEquals("café", receiver.onlyMessage().getRawData());

        receiver.received.clear();
        result = send(concat(latin1("POST /a HTTP/1.1\r\nHost: localhost\r\nContent-Type: application/octet-stream\r\nContent-Length: 3\r\n" + CLOSE + "\r\n"), new byte[] { 0, 1, 2 }));
        assertEquals(200, result.status);
        RawMessage message = receiver.onlyMessage();
        assertTrue(message.isBinary());
        assertEquals(3, message.getRawBytes().length);
    }

    @Test
    public void testMultipartBodyIsPassedThroughAsText() throws Exception {
        start(new HttpReceiverProperties());

        String body = "--XX\r\nContent-Disposition: form-data; name=\"f\"\r\n\r\nvalue\r\n--XX--\r\n";
        HttpResult result = send("POST /a HTTP/1.1\r\nHost: localhost\r\nContent-Type: multipart/form-data; boundary=XX\r\nContent-Length: " + body.length() + "\r\n" + CLOSE + "\r\n" + body);

        assertEquals(200, result.status);
        assertEquals(body, receiver.onlyMessage().getRawData());
    }

    @Test
    public void testGzipRequestIsDecodedAndResponseIsCompressed() throws Exception {
        start(new HttpReceiverProperties());

        byte[] gzipped = gzip("zipped body");
        HttpResult result = send(concat(latin1("POST /a HTTP/1.1\r\nHost: localhost\r\nContent-Encoding: gzip\r\nAccept-Encoding: gzip, deflate\r\nContent-Length: " + gzipped.length + "\r\n" + CLOSE + "\r\n"), gzipped));

        assertEquals(200, result.status);
        assertEquals("gzip", result.header("content-encoding"));
        assertEquals("ok-response", gunzip(result.body));
        assertEquals("zipped body", receiver.onlyMessage().getRawData());

        // The response is compressed when the sender writes the encoding in upper case too
        result = send("POST /a HTTP/1.1\r\nHost: localhost\r\nAccept-Encoding: GZIP\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
        assertEquals("gzip", result.header("content-encoding"));
        assertEquals("ok-response", gunzip(result.body));
    }

    @Test
    public void testHeaderNamesAndValues() throws Exception {
        start(new HttpReceiverProperties());

        // Names are lower-cased and repeats are collected in order, including across spellings
        Map<String, Object> sourceMap = dispatched("POST /a HTTP/1.1\r\nhOsT: localhost\r\nCONTENT-LENGTH: 0\r\nX-Lower: a\r\nx-lower: b\r\nX-Empty:\r\n" + CLOSE + "\r\n");
        assertEquals("{connection=[close], content-length=[0], host=[localhost], x-empty=[], x-lower=[a, b]}", sortedHeaders(sourceMap));

        // A cookie header is kept as sent
        sourceMap = dispatched("POST /a HTTP/1.1\r\nHost: localhost\r\nCookie: a=1; b=\"x y\"; $Version=1\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
        assertEquals("[a=1; b=\"x y\"; $Version=1]", ((MessageHeaders) sourceMap.get("headers")).getHeaderList("cookie").toString());

        // Header bytes are read as ISO-8859-1, so UTF-8 arrives as mojibake
        receiver.received.clear();
        send(concat(latin1("POST /a HTTP/1.1\r\nHost: localhost\r\nX-L: caf"), new byte[] { (byte) 0xE9 }, latin1("\r\nX-U: caf"), new byte[] { (byte) 0xC3, (byte) 0xA9 }, latin1("\r\nContent-Length: 0\r\n" + CLOSE + "\r\n")));
        MessageHeaders headers = (MessageHeaders) receiver.onlyMessage().getSourceMap().get("headers");
        assertEquals("café", headers.getHeader("x-l"));
        assertEquals("cafÃ©", headers.getHeader("x-u"));
    }

    /**
     * Header values reach the channel as they were sent. Jetty 9 kept a table of common values and
     * gave the channel its own spelling of one when a header matched it in any case: an upper case
     * charset in a Content-Type, a lower case no-cache or close. Jetty 12's table spells the
     * charset in lower case instead, so the listener turns the respelling off rather than change
     * the most common Content-Type values.
     */
    @Test
    public void testHeaderValuesAreReportedAsSent() throws Exception {
        start(new HttpReceiverProperties());

        assertEquals("text/plain; charset=UTF-8", contentTypeSeenByTheChannel("text/plain; charset=UTF-8"));
        // Jetty 9 gave the next four as "text/plain; charset=UTF-8", "text/plain; charset=UTF-8",
        // "application/json;charset=UTF-8" and "text/xml; charset=ISO-8859-1"
        assertEquals("text/plain; charset=utf-8", contentTypeSeenByTheChannel("text/plain; charset=utf-8"));
        assertEquals("TEXT/PLAIN; CHARSET=UTF-8", contentTypeSeenByTheChannel("TEXT/PLAIN; CHARSET=UTF-8"));
        assertEquals("application/json;charset=utf-8", contentTypeSeenByTheChannel("application/json;charset=utf-8"));
        assertEquals("text/xml; charset=iso-8859-1", contentTypeSeenByTheChannel("text/xml; charset=iso-8859-1"));

        assertEquals("application/hl7-v2; charset=utf-8", contentTypeSeenByTheChannel("application/hl7-v2; charset=utf-8"));
        assertEquals("Application/XML; Charset=Utf-8", contentTypeSeenByTheChannel("Application/XML; Charset=Utf-8"));

        // Jetty 9 gave these in lower case
        Map<String, Object> sourceMap = dispatched("POST /a HTTP/1.1\r\nHost: localhost\r\nCache-Control: NO-CACHE\r\nContent-Length: 0\r\nConnection: Close\r\n\r\n");
        assertEquals("{cache-control=[NO-CACHE], connection=[Close], content-length=[0], host=[localhost]}", sortedHeaders(sourceMap));
    }

    private String contentTypeSeenByTheChannel(String contentType) throws Exception {
        receiver.received.clear();
        HttpResult result = send("POST /a HTTP/1.1\r\nHost: localhost\r\nContent-Type: " + contentType + "\r\nContent-Length: 2\r\n" + CLOSE + "\r\nhi");
        assertEquals(contentType, 200, result.status);
        return ((MessageHeaders) receiver.onlyMessage().getSourceMap().get("headers")).getHeader("content-type");
    }

    @Test
    public void testMethodsArePassedThroughAsSent() throws Exception {
        start(new HttpReceiverProperties());

        assertEquals("post", dispatched("post /a HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n" + CLOSE + "\r\n").get("method"));
        assertEquals("FOO", dispatched("FOO /a HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n" + CLOSE + "\r\n").get("method"));

        Map<String, Object> sourceMap = dispatched("OPTIONS * HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
        assertEquals("OPTIONS", sourceMap.get("method"));
        assertEquals("http://localhost*", sourceMap.get("url"));
        assertEquals("*", sourceMap.get("uri"));
        assertEquals("", sourceMap.get("contextPath"));
    }

    @Test
    public void testHeadIsDispatchedAndGetsNoBody() throws Exception {
        start(new HttpReceiverProperties());

        HttpResult result = send("HEAD /a HTTP/1.1\r\nHost: localhost\r\n" + CLOSE + "\r\n");

        assertEquals(200, result.status);
        assertEquals("11", result.header("content-length"));
        assertEquals(0, result.body.length);
        assertEquals("HEAD", receiver.onlyMessage().getSourceMap().get("method"));
    }

    @Test
    public void testDispatchFailureIsAnErrorResponse() throws Exception {
        start(new HttpReceiverProperties());
        receiver.failWith = new RuntimeException("channel exploded");

        HttpResult result = send("POST /a HTTP/1.1\r\nHost: localhost\r\nContent-Length: 2\r\n" + CLOSE + "\r\nhi");

        assertEquals(500, result.status);
        assertEquals("text/plain", result.header("content-type"));
        assertEquals("RuntimeException: channel exploded", result.bodyText());
    }

    @Test
    public void testContextPath() throws Exception {
        HttpReceiverProperties properties = new HttpReceiverProperties();
        properties.setContextPath("/ctx");
        start(properties);

        Map<String, Object> sourceMap = dispatched("POST /ctx/x?a=1 HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
        assertEquals("/ctx/x", sourceMap.get("contextPath"));

        sourceMap = dispatched("POST /ctx/ HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
        assertEquals("/ctx/", sourceMap.get("contextPath"));

        // The context root without its slash is redirected rather than dispatched. Jetty 9 sent 302
        // with an absolute location.
        receiver.received.clear();
        HttpResult result = send("POST /ctx HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
        assertEquals(301, result.status);
        assertEquals("/ctx/", result.header("location"));
        assertTrue(receiver.received.isEmpty());

        assertRejected(404, "POST /other HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
        assertRejected(404, "POST /CTX/x HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
        assertRejected(404, "POST /ctxx HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
        assertRejected(404, "POST //ctx/x HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
        assertRejected(404, "POST /ctx/../other HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");

        // An encoded slash does not end the context path. Jetty 9 matched the context path after
        // decoding and dispatched this.
        assertRejected(404, "POST /ctx%2Fx HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
    }

    @Test
    public void testCustomStaticResources() throws Exception {
        HttpReceiverProperties properties = new HttpReceiverProperties();
        properties.setContextPath("/ctx");
        List<HttpStaticResource> resources = new ArrayList<HttpStaticResource>();
        resources.add(new HttpStaticResource("/static", HttpStaticResource.ResourceType.CUSTOM, "static-value", "text/plain"));
        resources.add(new HttpStaticResource("/withq?k=v", HttpStaticResource.ResourceType.CUSTOM, "q-value", "text/plain"));
        properties.setStaticResources(resources);
        start(properties);

        assertStaticResponse("static-value", "GET /ctx/static HTTP/1.1\r\nHost: localhost\r\n" + CLOSE + "\r\n");
        assertStaticResponse("static-value", "GET /ctx/static/ HTTP/1.1\r\nHost: localhost\r\n" + CLOSE + "\r\n");
        assertStaticResponse("q-value", "GET /ctx/withq?k=v HTTP/1.1\r\nHost: localhost\r\n" + CLOSE + "\r\n");

        // Anything that does not match the resource exactly falls through to the channel
        assertFallsThrough("POST /ctx/static HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
        assertFallsThrough("HEAD /ctx/static HTTP/1.1\r\nHost: localhost\r\n" + CLOSE + "\r\n");
        assertFallsThrough("GET /ctx/static?x=1 HTTP/1.1\r\nHost: localhost\r\n" + CLOSE + "\r\n");
        assertFallsThrough("GET /ctx/withq?k=w HTTP/1.1\r\nHost: localhost\r\n" + CLOSE + "\r\n");
        // So does a path that only resembles the resource's
        assertFallsThrough("GET /ctx/STATIC HTTP/1.1\r\nHost: localhost\r\n" + CLOSE + "\r\n");
        assertFallsThrough("GET /ctx/staticx HTTP/1.1\r\nHost: localhost\r\n" + CLOSE + "\r\n");
        assertFallsThrough("GET /ctx/static%5C HTTP/1.1\r\nHost: localhost\r\n" + CLOSE + "\r\n");
        assertFallsThrough("GET /ctx/x/static HTTP/1.1\r\nHost: localhost\r\n" + CLOSE + "\r\n");

        // The path is matched after decoding, except for an encoded slash after the listener's own
        // context path, which Jetty 9 decoded too
        assertStaticResponse("static-value", "GET /ctx/st%61tic HTTP/1.1\r\nHost: localhost\r\n" + CLOSE + "\r\n");
        assertRejected(404, "GET /ctx%2Fstatic HTTP/1.1\r\nHost: localhost\r\n" + CLOSE + "\r\n");

        assertRejected(404, "GET /static HTTP/1.1\r\nHost: localhost\r\n" + CLOSE + "\r\n");
    }

    @Test
    public void testStaticResourceUnderAnEncodedContextPath() throws Exception {
        HttpReceiverProperties properties = new HttpReceiverProperties();
        properties.setContextPath("/my ctx");
        properties.setStaticResources(Collections.singletonList(new HttpStaticResource("/static", HttpStaticResource.ResourceType.CUSTOM, "static-value", "text/plain")));
        start(properties);

        assertStaticResponse("static-value", "GET /my%20ctx/static HTTP/1.1\r\nHost: localhost\r\n" + CLOSE + "\r\n");
        assertFallsThrough("GET /my%20ctx/other HTTP/1.1\r\nHost: localhost\r\n" + CLOSE + "\r\n");
    }

    @Test
    public void testDirectoryStaticResource() throws Exception {
        File root = temporaryFolder.newFolder("root");
        File directory = new File(root, "dir");
        assertTrue(new File(directory, "sub").mkdirs());
        Files.write(new File(directory, "file.txt").toPath(), "file-content".getBytes(StandardCharsets.UTF_8));
        Files.write(new File(directory, "sub/inner.txt").toPath(), "inner".getBytes(StandardCharsets.UTF_8));
        Files.write(new File(root, "secret.txt").toPath(), "secret".getBytes(StandardCharsets.UTF_8));

        HttpReceiverProperties properties = new HttpReceiverProperties();
        properties.setContextPath("/ctx");
        properties.setStaticResources(Collections.singletonList(new HttpStaticResource("/dir", HttpStaticResource.ResourceType.DIRECTORY, directory.getAbsolutePath(), "text/plain")));
        start(properties);

        assertStaticResponse("file-content", "GET /ctx/dir/file.txt HTTP/1.1\r\nHost: localhost\r\n" + CLOSE + "\r\n");

        HttpResult result = send("GET /ctx/dir/file.txt HTTP/1.1\r\nHost: localhost\r\nAccept-Encoding: gzip\r\n" + CLOSE + "\r\n");
        assertEquals("gzip", result.header("content-encoding"));
        assertEquals("file-content", gunzip(result.body));

        // Subdirectories, the directory itself, missing files and anything that climbs out of the
        // directory are not served; the request falls through to the channel instead
        assertFallsThrough("GET /ctx/dir/sub/inner.txt HTTP/1.1\r\nHost: localhost\r\n" + CLOSE + "\r\n");
        assertFallsThrough("GET /ctx/dir/sub%5Cinner.txt HTTP/1.1\r\nHost: localhost\r\n" + CLOSE + "\r\n");
        assertFallsThrough("GET /ctx/dir HTTP/1.1\r\nHost: localhost\r\n" + CLOSE + "\r\n");
        assertFallsThrough("GET /ctx/dir/missing.txt HTTP/1.1\r\nHost: localhost\r\n" + CLOSE + "\r\n");
        assertFallsThrough("GET /ctx/dir/../secret.txt HTTP/1.1\r\nHost: localhost\r\n" + CLOSE + "\r\n");
        assertFallsThrough("GET /ctx/dir/%2e%2e/secret.txt HTTP/1.1\r\nHost: localhost\r\n" + CLOSE + "\r\n");
        assertFallsThrough("GET /ctx/dir/..%2Fsecret.txt HTTP/1.1\r\nHost: localhost\r\n" + CLOSE + "\r\n");
        assertFallsThrough("GET /ctx/dir/..%5Csecret.txt HTTP/1.1\r\nHost: localhost\r\n" + CLOSE + "\r\n");
        assertFallsThrough("GET /ctx/dir/sub/../../secret.txt HTTP/1.1\r\nHost: localhost\r\n" + CLOSE + "\r\n");
        assertFallsThrough("GET /ctx/DIR/file.txt HTTP/1.1\r\nHost: localhost\r\n" + CLOSE + "\r\n");
        assertFallsThrough("GET /ctx/dirx/file.txt HTTP/1.1\r\nHost: localhost\r\n" + CLOSE + "\r\n");
    }

    @Test
    public void testFileStaticResource() throws Exception {
        File file = temporaryFolder.newFile("doc.txt");
        Files.write(file.toPath(), "doc-content".getBytes(StandardCharsets.UTF_8));

        HttpReceiverProperties properties = new HttpReceiverProperties();
        properties.setContextPath("/ctx");
        properties.setStaticResources(Collections.singletonList(new HttpStaticResource("/doc", HttpStaticResource.ResourceType.FILE, file.getAbsolutePath(), "text/plain")));
        start(properties);

        assertStaticResponse("doc-content", "GET /ctx/doc HTTP/1.1\r\nHost: localhost\r\n" + CLOSE + "\r\n");
        assertStaticResponse("doc-content", "GET /ctx/doc/ HTTP/1.1\r\nHost: localhost\r\n" + CLOSE + "\r\n");

        assertFallsThrough("GET /ctx/doc/x HTTP/1.1\r\nHost: localhost\r\n" + CLOSE + "\r\n");
        assertFallsThrough("GET /ctx/DOC HTTP/1.1\r\nHost: localhost\r\n" + CLOSE + "\r\n");
        assertFallsThrough("GET /ctx/doc.txt HTTP/1.1\r\nHost: localhost\r\n" + CLOSE + "\r\n");
        assertFallsThrough("POST /ctx/doc HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
    }

    @Test
    public void testBasicAuthentication() throws Exception {
        start(basicAuthProperties());

        HttpResult result = send("POST /a HTTP/1.1\r\nHost: localhost\r\nContent-Length: 2\r\n" + CLOSE + "\r\nhi");
        assertEquals(401, result.status);
        assertEquals("Basic realm=\"Test Realm\"", result.header("www-authenticate"));
        assertTrue(receiver.received.isEmpty());

        result = send("POST /a HTTP/1.1\r\nHost: localhost\r\nAuthorization: Basic dXNlcjp3cm9uZw==\r\nContent-Length: 2\r\n" + CLOSE + "\r\nhi");
        assertEquals(401, result.status);
        assertTrue(receiver.received.isEmpty());

        // user:pass
        Map<String, Object> sourceMap = dispatched("POST /a?x=1 HTTP/1.1\r\nHost: localhost\r\nAuthorization: Basic dXNlcjpwYXNz\r\nContent-Length: 2\r\n" + CLOSE + "\r\nhi");
        assertEquals("{x=[1]}", sortedParameters(sourceMap));

        // An authenticated form body is consumed into the parameters too
        sourceMap = dispatched("POST /a HTTP/1.1\r\nHost: localhost\r\nAuthorization: Basic dXNlcjpwYXNz\r\nContent-Type: application/x-www-form-urlencoded\r\nContent-Length: 3\r\n" + CLOSE + "\r\na=1");
        assertEquals("{a=[1]}", sortedParameters(sourceMap));
    }

    @Test
    public void testAuthenticationWithAContextPath() throws Exception {
        HttpReceiverProperties properties = basicAuthProperties();
        properties.setContextPath("/ctx");
        start(properties);

        assertEquals(401, send("POST /ctx/x HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n" + CLOSE + "\r\n").status);
        // A request outside the context path is not found without being authenticated, and the
        // context root without its slash is redirected without being authenticated. In Jetty 9 the
        // security handler sat in front of every context, so both were challenged first.
        assertEquals(404, send("POST /other HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n" + CLOSE + "\r\n").status);
        assertEquals(301, send("POST /ctx HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n" + CLOSE + "\r\n").status);
        assertEquals(301, send("POST /ctx HTTP/1.1\r\nHost: localhost\r\nAuthorization: Basic dXNlcjpwYXNz\r\nContent-Length: 0\r\n" + CLOSE + "\r\n").status);
        assertTrue(receiver.received.isEmpty());
    }

    @Test
    public void testBasicAuthenticationHeaderForms() throws Exception {
        start(basicAuthProperties());

        // The scheme name is matched in any case, and extra spaces after it are ignored
        dispatched("POST /a HTTP/1.1\r\nHost: localhost\r\nAuthorization: basic dXNlcjpwYXNz\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
        dispatched("POST /a HTTP/1.1\r\nHost: localhost\r\nAuthorization: BASIC  dXNlcjpwYXNz\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");

        // No credentials, not Base64, another scheme, an empty password, an empty user name
        for (String authorization : new String[] { "Basic", "Basic !!!", "Bearer dXNlcjpwYXNz", "Basic dXNlcjo=", "Basic OnBhc3M=" }) {
            receiver.received.clear();
            HttpResult result = send("POST /a HTTP/1.1\r\nHost: localhost\r\nAuthorization: " + authorization + "\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
            assertEquals(authorization, 401, result.status);
            assertEquals(authorization, "Basic realm=\"Test Realm\"", result.header("www-authenticate"));
            assertTrue(authorization, receiver.received.isEmpty());
        }
    }

    @Test
    public void testDigestAuthentication() throws Exception {
        start(digestAuthProperties());

        HttpResult result = send("POST /a HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
        assertEquals(401, result.status);
        assertTrue(result.header("www-authenticate"), result.header("www-authenticate").startsWith("Digest "));
        assertTrue(result.header("www-authenticate"), result.header("www-authenticate").contains("realm=\"Test Realm\""));
        assertTrue(receiver.received.isEmpty());

        // The placeholders are the user name, realm, nonce, URI, response and opaque value. Clients
        // differ in how they quote and space the directives.
        String[] templates = {
                "Digest username=\"%s\", realm=\"%s\", nonce=\"%s\", uri=\"%s\", response=\"%s\", opaque=\"%s\"",
                "Digest username=\"%s\",realm=\"%s\",nonce=\"%s\",uri=\"%s\",response=\"%s\",opaque=\"%s\"",
                "Digest username='%s', realm='%s', nonce='%s', uri='%s', response='%s', opaque='%s'",
                "Digest username=%s, realm=\"%s\", nonce=%s, uri=%s, response=%s, opaque=%s",
                "Digest  username = \"%s\" , realm = \"%s\" , nonce = \"%s\" , uri = \"%s\" , response = \"%s\" , opaque = \"%s\"",
                "DIGEST USERNAME=\"%s\", REALM=\"%s\", NONCE=\"%s\", URI=\"%s\", RESPONSE=\"%s\", OPAQUE=\"%s\"",
                "Digest username=\"%s\", realm=\"%s\", nonce=\"%s\", uri=\"%s\", response=\"%s\", opaque=\"%s\", extra=\"a, b=c\"" };
        for (String template : templates) {
            assertEquals(template, 200, sendWithDigest(template, "user", "user", "pass", "/a").status);
            assertEquals(template, 1, receiver.received.size());
        }

        // A quote in the user name can be sent as it is or escaped with a backslash
        String standard = templates[0];
        assertEquals(200, sendWithDigest(standard, "o'neil", "o'neil", "pa\"ss", "/a").status);
        assertEquals(200, sendWithDigest(standard, "o\\'neil", "o'neil", "pa\"ss", "/a").status);

        result = sendWithDigest(standard, "user", "user", "wrong", "/a");
        assertEquals(401, result.status);
        assertTrue(result.header("www-authenticate"), result.header("www-authenticate").startsWith("Digest "));
        assertTrue(receiver.received.isEmpty());

        assertEquals(401, sendWithDigest(standard, "nobody", "nobody", "pass", "/a").status);
        // The URI directive has to be the one requested
        assertEquals(401, sendWithDigest(standard, "user", "user", "pass", "/b").status);
        assertTrue(receiver.received.isEmpty());

        // A nonce the listener did not issue is answered with a new challenge marked stale
        String response = md5(md5("user:Test Realm:pass") + ":made-up:" + md5("POST:/a"));
        result = send("POST /a HTTP/1.1\r\nHost: localhost\r\nAuthorization: " + String.format(standard, "user", "Test Realm", "made-up", "/a", response, "") + "\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
        assertEquals(401, result.status);
        assertTrue(result.header("www-authenticate"), result.header("www-authenticate").contains("stale=\"true\""));
        assertTrue(receiver.received.isEmpty());
    }

    /**
     * The administrator web server lifts Jetty's form size limit for the whole JVM before any
     * listener starts, so a listener in a running server accepts forms of any size.
     */
    @Test
    public void testLargeFormWithTheServerFormSizeSetting() throws Exception {
        String previous = System.setProperty("org.eclipse.jetty.server.Request.maxFormContentSize", "-1");
        try {
            start(new HttpReceiverProperties());

            String value = StringUtils.repeat('x', 300000);
            Map<String, Object> sourceMap = dispatched("POST /a HTTP/1.1\r\nHost: localhost\r\nContent-Type: application/x-www-form-urlencoded\r\nContent-Length: " + (value.length() + 2) + "\r\n" + CLOSE + "\r\na=" + value);
            assertEquals(value, ((MessageParameters) sourceMap.get("parameters")).getParameter("a"));
        } finally {
            if (previous == null) {
                System.clearProperty("org.eclipse.jetty.server.Request.maxFormContentSize");
            } else {
                System.setProperty("org.eclipse.jetty.server.Request.maxFormContentSize", previous);
            }
        }
    }

    private HttpReceiverProperties basicAuthProperties() {
        BasicHttpAuthProperties auth = new BasicHttpAuthProperties();
        auth.setRealm("Test Realm");
        Map<String, String> credentials = new HashMap<String, String>();
        credentials.put("user", "pass");
        auth.setCredentialsMap(credentials);
        Set<ConnectorPluginProperties> pluginProperties = new HashSet<ConnectorPluginProperties>();
        pluginProperties.add(auth);
        HttpReceiverProperties properties = new HttpReceiverProperties();
        properties.setPluginProperties(pluginProperties);
        return properties;
    }

    private HttpReceiverProperties digestAuthProperties() {
        DigestHttpAuthProperties auth = new DigestHttpAuthProperties();
        auth.setRealm("Test Realm");
        Map<String, String> credentials = new HashMap<String, String>();
        credentials.put("user", "pass");
        credentials.put("o'neil", "pa\"ss");
        auth.setCredentialsMap(credentials);
        Set<ConnectorPluginProperties> pluginProperties = new HashSet<ConnectorPluginProperties>();
        pluginProperties.add(auth);
        HttpReceiverProperties properties = new HttpReceiverProperties();
        properties.setPluginProperties(pluginProperties);
        return properties;
    }

    /**
     * Asks the listener for a challenge, then sends a POST to /a that answers it as RFC 2069 does,
     * without the quality-of-protection directives.
     */
    private HttpResult sendWithDigest(String template, String sentUsername, String username, String password, String uri) throws Exception {
        String challenge = send("POST /a HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n" + CLOSE + "\r\n").header("www-authenticate");
        String nonce = StringUtils.substringBetween(challenge, "nonce=\"", "\"");
        String opaque = StringUtils.substringBetween(challenge, "opaque=\"", "\"");
        String response = md5(md5(username + ":Test Realm:" + password) + ":" + nonce + ":" + md5("POST:" + uri));

        receiver.received.clear();
        return send("POST /a HTTP/1.1\r\nHost: localhost\r\nAuthorization: " + String.format(template, sentUsername, "Test Realm", nonce, uri, response, opaque) + "\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
    }

    private static String md5(String text) throws Exception {
        StringBuilder hex = new StringBuilder();
        for (byte b : MessageDigest.getInstance("MD5").digest(text.getBytes(StandardCharsets.ISO_8859_1))) {
            hex.append(String.format("%02x", b));
        }
        return hex.toString();
    }

    private void start(HttpReceiverProperties properties) throws Exception {
        start(properties, DefaultHttpConfiguration.class);
    }

    private void start(HttpReceiverProperties properties, Class<? extends HttpConfiguration> configurationClass) throws Exception {
        properties.getListenerConnectorProperties().setHost("127.0.0.1");
        properties.getListenerConnectorProperties().setPort("0");

        receiver = new RecordingReceiver(properties, configurationClass);

        Channel channel = new TestChannel();
        channel.setChannelId(CHANNEL_ID);
        channel.setName("Test HTTP Listener Channel");
        receiver.setChannel(channel);

        receiver.onDeploy();
        receiver.start();
    }

    /**
     * Sends a request that should be dispatched with an empty body and returns its source map.
     */
    private Map<String, Object> dispatched(String request) throws Exception {
        receiver.received.clear();
        HttpResult result = send(request);
        assertEquals(200, result.status);
        assertEquals("ok-response", result.bodyText());
        return receiver.onlyMessage().getSourceMap();
    }

    /**
     * The headers in name order. The order of the map the listener builds is not part of its
     * behavior.
     */
    private static String sortedHeaders(Map<String, Object> sourceMap) {
        MessageHeaders headers = (MessageHeaders) sourceMap.get("headers");
        Map<String, List<String>> sorted = new TreeMap<String, List<String>>();
        for (String key : headers.getKeys()) {
            sorted.put(key, headers.getHeaderList(key));
        }
        return sorted.toString();
    }

    /**
     * The parameters in name order, for the same reason.
     */
    private static String sortedParameters(Map<String, Object> sourceMap) {
        MessageParameters parameters = (MessageParameters) sourceMap.get("parameters");
        Map<String, List<String>> sorted = new TreeMap<String, List<String>>();
        for (String key : parameters.getKeys()) {
            sorted.put(key, parameters.getParameterList(key));
        }
        return sorted.toString();
    }

    private void assertPathPassedThrough(String path) throws Exception {
        Map<String, Object> sourceMap = dispatched("POST " + path + " HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
        assertEquals("http://localhost" + path, sourceMap.get("url"));
        assertEquals(path, sourceMap.get("uri"));
        assertEquals(path, sourceMap.get("contextPath"));
    }

    private void assertRejected(int status, String request) throws Exception {
        receiver.received.clear();
        HttpResult result = send(request);
        assertEquals(request, status, result.status);
        assertTrue(receiver.received.isEmpty());
    }

    private void assertStaticResponse(String body, String request) throws Exception {
        receiver.received.clear();
        HttpResult result = send(request);
        assertEquals(200, result.status);
        assertEquals("text/plain", result.header("content-type"));
        assertEquals(body, result.bodyText());
        assertTrue(receiver.received.isEmpty());
    }

    private void assertFallsThrough(String request) throws Exception {
        receiver.received.clear();
        HttpResult result = send(request);
        assertEquals(request, 200, result.status);
        assertEquals("text/plain;charset=utf-8", result.header("content-type"));
        assertFalse(request, receiver.received.isEmpty());
    }

    private HttpResult send(String request) throws IOException {
        return send(latin1(request));
    }

    /**
     * Writes the request and reads until the server closes the connection, which every request here
     * asks for or which Jetty does after rejecting one.
     */
    private HttpResult send(byte[] request) throws IOException {
        try (Socket socket = new Socket("127.0.0.1", receiver.port())) {
            socket.setSoTimeout(10000);
            OutputStream out = socket.getOutputStream();
            out.write(request);
            out.flush();
            return HttpResult.parse(IOUtils.toByteArray(socket.getInputStream()));
        }
    }

    private HttpResult sendTls(String request) throws Exception {
        try (Socket socket = trustAll().getSocketFactory().createSocket("127.0.0.1", receiver.port())) {
            socket.setSoTimeout(10000);
            OutputStream out = socket.getOutputStream();
            out.write(latin1(request));
            out.flush();
            return HttpResult.parse(IOUtils.toByteArray(socket.getInputStream()));
        }
    }

    private static byte[] latin1(String text) {
        return text.getBytes(StandardCharsets.ISO_8859_1);
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.write(part, 0, part.length);
        }
        return out.toByteArray();
    }

    private static byte[] gzip(String text) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(out)) {
            gzip.write(text.getBytes(StandardCharsets.UTF_8));
        }
        return out.toByteArray();
    }

    private static String gunzip(byte[] bytes) throws IOException {
        try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(bytes))) {
            return IOUtils.toString(in, StandardCharsets.UTF_8);
        }
    }

    private static class HttpResult {
        List<Integer> interim = new ArrayList<Integer>();
        int status;
        Map<String, List<String>> headers = new LinkedHashMap<String, List<String>>();
        byte[] body;

        String header(String name) {
            List<String> values = headers.get(name);
            return values == null ? null : values.get(0);
        }

        String bodyText() {
            return new String(body, StandardCharsets.UTF_8);
        }

        static HttpResult parse(byte[] response) {
            String text = new String(response, StandardCharsets.ISO_8859_1);
            int headerEnd = text.indexOf("\r\n\r\n");
            assertTrue("no complete response: " + text, headerEnd >= 0);
            String[] lines = text.substring(0, headerEnd).split("\r\n");

            HttpResult result = new HttpResult();
            // Interim 1xx responses come before the final one, each ending in a blank line
            while (lines[0].split(" ")[1].startsWith("1")) {
                result.interim.add(Integer.parseInt(lines[0].split(" ")[1]));
                int start = headerEnd + 4;
                headerEnd = text.indexOf("\r\n\r\n", start);
                assertTrue("no complete response: " + text, headerEnd >= 0);
                lines = text.substring(start, headerEnd).split("\r\n");
            }
            result.status = Integer.parseInt(lines[0].split(" ")[1]);
            for (int i = 1; i < lines.length; i++) {
                int colon = lines[i].indexOf(':');
                String name = lines[i].substring(0, colon).trim().toLowerCase();
                List<String> values = result.headers.get(name);
                if (values == null) {
                    values = new ArrayList<String>();
                    result.headers.put(name, values);
                }
                values.add(lines[i].substring(colon + 1).trim());
            }
            result.body = new byte[response.length - headerEnd - 4];
            System.arraycopy(response, headerEnd + 4, result.body, 0, result.body.length);
            return result;
        }
    }

    /**
     * Records each message instead of sending it through a channel, and answers with a fixed
     * response.
     */
    private static class RecordingReceiver extends HttpReceiver {

        final List<RawMessage> received = Collections.synchronizedList(new ArrayList<RawMessage>());
        final Class<? extends HttpConfiguration> configurationClass;
        volatile RuntimeException failWith;

        RecordingReceiver(HttpReceiverProperties properties, Class<? extends HttpConfiguration> configurationClass) {
            this.configurationClass = configurationClass;
            setChannelId(CHANNEL_ID);
            setMetaDataId(0);
            setConnectorProperties(properties);
        }

        @Override
        protected String getConfigurationClass() {
            return configurationClass.getName();
        }

        @Override
        public DispatchResult dispatchRawMessage(RawMessage rawMessage) {
            received.add(rawMessage);
            if (failWith != null) {
                throw failWith;
            }
            return new TestDispatchResult(new Response(Status.SENT, "ok-response"));
        }

        @Override
        public void finishDispatch(DispatchResult dispatchResult) {}

        int port() {
            return ((ServerConnector) getServer().getConnectors()[0]).getLocalPort();
        }

        RawMessage onlyMessage() {
            assertEquals(1, received.size());
            return received.get(0);
        }
    }

    /**
     * The core has no TLS listener. A plugin adds one by supplying its own HttpConfiguration, and
     * this does the least such a plugin does: a TLS connector with Jetty's SecureRequestCustomizer.
     */
    public static class TlsHttpConfiguration extends DefaultHttpConfiguration {

        @Override
        public void configureReceiver(HttpReceiver connector) throws Exception {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            KeyPair keyPair = generator.generateKeyPair();
            X500Name name = new X500Name("CN=localhost");
            Date now = new Date();
            X509Certificate certificate = new JcaX509CertificateConverter().getCertificate(new JcaX509v3CertificateBuilder(name, BigInteger.ONE, now, new Date(now.getTime() + 86400000L), name, keyPair.getPublic()).build(new JcaContentSignerBuilder("SHA256withRSA").build(keyPair.getPrivate())));
            KeyStore keyStore = KeyStore.getInstance(KeyStore.getDefaultType());
            keyStore.load(null, null);
            keyStore.setKeyEntry("listener", keyPair.getPrivate(), "keypass".toCharArray(), new Certificate[] {
                    certificate });

            SslContextFactory.Server contextFactory = new SslContextFactory.Server();
            contextFactory.setKeyStore(keyStore);
            contextFactory.setKeyManagerPassword("keypass");

            // With Jetty 12 a plugin needs both of these to keep what its listener accepted before:
            // the settings of the plain listener, and no check of the host against the certificate
            org.eclipse.jetty.server.HttpConfiguration httpConfig = createHttpConfig(connector);
            httpConfig.addCustomizer(new SecureRequestCustomizer(false));

            ServerConnector listener = new ServerConnector(connector.getServer(), new SslConnectionFactory(contextFactory, "http/1.1"), new HttpConnectionFactory(httpConfig));
            listener.setHost(connector.getHost());
            listener.setPort(connector.getPort());
            connector.getServer().addConnector(listener);
        }
    }

    private static SSLContext trustAll() throws Exception {
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, new TrustManager[] { new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) {}

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) {}

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        } }, null);
        return context;
    }

    private static class TestDispatchResult extends DispatchResult {
        TestDispatchResult(Response response) {
            super(1L, null, response, true, true);
        }
    }

    private static class TestChannel extends Channel {
        @Override
        protected EventDispatcher getEventDispatcher() {
            return mock(EventDispatcher.class);
        }
    }
}
