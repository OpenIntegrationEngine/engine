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
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.StringUtils;
import org.eclipse.jetty.server.ServerConnector;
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

    @Test
    public void testAbsoluteFormTargetIsReportedAsTheUri() throws Exception {
        start(new HttpReceiverProperties());

        Map<String, Object> sourceMap = dispatched("POST http://example.com:1234/a?q=1 HTTP/1.1\r\nHost: example.com:1234\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
        assertEquals("http://example.com:1234/a", sourceMap.get("url"));
        assertEquals("http://example.com:1234/a?q=1", sourceMap.get("uri"));
        assertEquals("/a", sourceMap.get("contextPath"));

        // The URL comes from the request target, not from a Host header that disagrees with it
        sourceMap = dispatched("POST http://example.com/a HTTP/1.1\r\nHost: other.org\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
        assertEquals("http://example.com/a", sourceMap.get("url"));
        assertEquals("{connection=[close], content-length=[0], host=[other.org]}", sortedHeaders(sourceMap));
    }

    @Test
    public void testPercentEncodingStaysInThePathAndIsDecodedInParameters() throws Exception {
        start(new HttpReceiverProperties());

        assertPathPassedThrough("/a%20b");
        assertPathPassedThrough("/a%2Fb");
        assertPathPassedThrough("/a%5Cb");
        // An escape that is not valid UTF-8 is passed through too
        assertPathPassedThrough("/%E9");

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
        assertEquals("IllegalArgumentException: Not valid encoding '%zz'", result.bodyText());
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

        // The body has arrived, so no interim response is sent
        assertEquals(Collections.emptyList(), result.interim);
        assertEquals(200, result.status);
        assertEquals("hi", receiver.onlyMessage().getRawData());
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

        // The context root without its slash is redirected rather than dispatched
        receiver.received.clear();
        HttpResult result = send("POST /ctx HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
        assertEquals(302, result.status);
        assertEquals("http://localhost/ctx/", result.header("location"));
        assertTrue(receiver.received.isEmpty());

        assertRejected(404, "POST /other HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
        assertRejected(404, "POST /CTX/x HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n" + CLOSE + "\r\n");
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
        // A request outside the context path is challenged too
        assertEquals(401, send("POST /other HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n" + CLOSE + "\r\n").status);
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

    private void start(HttpReceiverProperties properties) throws Exception {
        properties.getListenerConnectorProperties().setHost("127.0.0.1");
        properties.getListenerConnectorProperties().setPort("0");

        receiver = new RecordingReceiver(properties);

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
        volatile RuntimeException failWith;

        RecordingReceiver(HttpReceiverProperties properties) {
            setChannelId(CHANNEL_ID);
            setMetaDataId(0);
            setConnectorProperties(properties);
        }

        @Override
        protected String getConfigurationClass() {
            return DefaultHttpConfiguration.class.getName();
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
