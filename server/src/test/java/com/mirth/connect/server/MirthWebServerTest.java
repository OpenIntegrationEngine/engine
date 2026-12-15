// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine

package com.mirth.connect.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.net.HttpURLConnection;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLServerSocketFactory;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import org.apache.commons.configuration2.PropertiesConfiguration;
import org.apache.commons.io.IOUtils;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.KeyUsage;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.eclipse.jetty.server.Connector;
import org.eclipse.jetty.server.ServerConnector;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.ClassRule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.mirth.connect.client.core.BrandingConstants;
import com.mirth.connect.donkey.testing.StaticOverride;
import com.mirth.connect.server.controllers.ConfigurationController;
import com.mirth.connect.server.controllers.ControllerFactory;
import com.mirth.connect.server.controllers.ExtensionController;

/**
 * Characterizes what the administrator web server serves: the static contexts, the launcher
 * downloads, the API and its filters, a deployed web app with JSP and JSTL, and how HTTPS and plain
 * HTTP differ. The controllers are mocked, so API calls only get as far as the servlets, but every
 * request goes through the real handlers, filters and connectors.
 *
 * These tests record current behavior. A change that makes one fail changes what the
 * Administrator, launchers or browsers see.
 *
 * The OpenAPI document is not requested here. Building it loads every API servlet class, and those
 * classes keep the controllers they were loaded with in static fields. They would keep the mocks
 * from this class, and the tests of those servlets would fail if they ran later in the same JVM.
 */
public class MirthWebServerTest {

    @ClassRule
    public static TemporaryFolder temporaryFolder = new TemporaryFolder();

    private static StaticOverride factoryOverride;
    private static File baseDir;
    private static PropertiesConfiguration properties;
    private static MirthWebServer server;
    private static String https;
    private static String http;
    private static int httpsPort;
    private static String previousMaxFormContentSize;

    @BeforeClass
    public static void startServer() throws Exception {
        baseDir = temporaryFolder.getRoot();
        write("public_html/index.html", "<html>index</html>");
        write("public_html/app.js", "var a;");
        write("public_html/installers/oie-launcher-windows.exe", "WINDOWS-INSTALLER");
        write("public_api_html/index.html", "<html>swagger ui</html>");
        write("client-lib/test.jar", "CLIENT-JAR");
        write("extensions/myext/lib.jar", "EXT-JAR");
        write("docs/javadocs/index.html", "<html>javadocs</html>");
        write("docs/javadocs/pkg/a.html", "a");
        writeWebApp(new File(baseDir, "webapps/hello.war"));

        ConfigurationController configurationController = mock(ConfigurationController.class);
        when(configurationController.getBaseDir()).thenReturn(baseDir.getAbsolutePath());
        when(configurationController.getMaxInactiveSessionInterval()).thenReturn(3600);
        when(configurationController.getHttpsServerProtocols()).thenReturn(new String[] { "TLSv1.3", "TLSv1.2" });
        when(configurationController.getHttpsCipherSuites()).thenReturn(((SSLServerSocketFactory) SSLServerSocketFactory.getDefault()).getDefaultCipherSuites());
        ExtensionController extensionController = mock(ExtensionController.class);
        when(extensionController.getPluginMetaData()).thenReturn(Collections.emptyMap());
        when(extensionController.getConnectorMetaData()).thenReturn(Collections.emptyMap());
        ControllerFactory controllerFactory = mock(ControllerFactory.class);
        when(controllerFactory.createConfigurationController()).thenReturn(configurationController);
        when(controllerFactory.createExtensionController()).thenReturn(extensionController);
        factoryOverride = StaticOverride.install(ControllerFactory.class, "factory", controllerFactory);

        properties = new PropertiesConfiguration();
        // A port of 0 turns the HTTP connector off, so it needs a real free port
        properties.setProperty("http.port", String.valueOf(freePort()));
        properties.setProperty("http.host", "127.0.0.1");
        properties.setProperty("https.port", "0");
        properties.setProperty("https.host", "127.0.0.1");
        properties.setProperty("keystore.path", writeKeyStore("keystore.jks", null).getAbsolutePath());
        properties.setProperty("keystore.type", "JCEKS");
        properties.setProperty("keystore.storepass", "storepass");
        properties.setProperty("keystore.keypass", "keypass");

        // The server sets this for the whole JVM; it is put back afterwards
        previousMaxFormContentSize = System.getProperty("org.eclipse.jetty.server.Request.maxFormContentSize");
        server = new MirthWebServer(properties);
        server.startup();

        for (Connector connector : server.getConnectors()) {
            ServerConnector serverConnector = (ServerConnector) connector;
            if (serverConnector.getName().equals("sslconnector")) {
                httpsPort = serverConnector.getLocalPort();
                https = "https://localhost:" + httpsPort;
            } else {
                http = "http://127.0.0.1:" + serverConnector.getLocalPort();
            }
        }
    }

    @AfterClass
    public static void stopServer() throws Exception {
        try {
            if (server != null) {
                server.stop();
            }
        } finally {
            if (factoryOverride != null) {
                factoryOverride.close();
            }
            if (previousMaxFormContentSize == null) {
                System.clearProperty("org.eclipse.jetty.server.Request.maxFormContentSize");
            } else {
                System.setProperty("org.eclipse.jetty.server.Request.maxFormContentSize", previousMaxFormContentSize);
            }
        }
    }

    @Test
    public void testPublicHtmlIsServedOverHttpsAndHttp() throws Exception {
        for (String base : new String[] { https, http }) {
            Result result = request("GET", base + "/");
            assertEquals(200, result.status);
            assertEquals("text/html", result.header("Content-Type"));
            assertEquals("<html>index</html>", result.bodyText());
        }

        Result result = request("HEAD", https + "/index.html");
        assertEquals(200, result.status);
        assertEquals("18", result.header("Content-Length"));

        assertNull(request("GET", https + "/").header("Server"));

        // Jetty 9 served script files as application/javascript
        assertEquals("text/javascript", request("GET", https + "/app.js").header("Content-Type"));
    }

    @Test
    public void testOtherMethodsOnStaticContentAreNotAllowed() throws Exception {
        assertEquals(405, request("POST", https + "/").status);
        assertEquals(405, request("PUT", https + "/").status);
        assertEquals(405, request("DELETE", https + "/index.html").status);

        // In the file-only contexts other methods are not found. Jetty 9 passed them on to the root
        // context, which answered 405.
        assertEquals(404, request("POST", https + "/webstart/client-lib/test.jar").status);
        assertEquals(404, request("PUT", https + "/webstart/extensions/libs/myext/lib.jar").status);
        assertEquals(404, request("POST", https + "/javadocs/").status);

        // The servlet in the root context answers the other methods, but no longer for the file-only
        // contexts, where Jetty 9 gave its 200 and 501 too
        assertEquals(200, request("OPTIONS", https + "/").status);
        assertEquals(404, request("OPTIONS", https + "/webstart/client-lib/test.jar").status);
        assertEquals(404, request("OPTIONS", https + "/javadocs/").status);
        assertEquals("HTTP/1.1 501 Not Implemented", statusLine("localhost", "PATCH /index.html HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"));
        assertEquals("HTTP/1.1 404 Not Found", statusLine("localhost", "PATCH /webstart/client-lib/test.jar HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"));
    }

    /**
     * API clients put names in the path, as the command line client does with a user name, and
     * encode the characters a path segment cannot hold. The user servlet fails on the mocked
     * controllers, so a request that reaches it gets the API's 500, as the one for a plain name
     * shows. Jetty refusing the path would be a 400 without the API's headers, and a name split in
     * two at a slash matches no API resource, which is a 404.
     */
    @Test
    public void testApiPathParametersWithEncodedCharacters() throws Exception {
        assertEquals(500, request("GET", https + "/api/users/plain", "X-Requested-With", "test").status);
        assertEquals(404, request("GET", https + "/api/users/a/b", "X-Requested-With", "test").status);

        // A slash, a percent sign, a backslash, a line feed, a vertical bar, and a byte that is not UTF-8
        for (String path : new String[] { "/api/users/a%2Fb", "/api/users/a%25b", "/api/users/DOMAIN%5Cjsmith", "/api/users/a%0Ab", "/api/users/a%7Cb", "/api/users/%E9" }) {
            Result result = request("GET", https + path, "X-Requested-With", "test");
            assertEquals(path, 500, result.status);
            assertEquals(path, "DENY", result.header("X-Frame-Options"));
        }

        // Some clients, curl among them, send a backslash or a vertical bar as it is
        for (String path : new String[] { "/api/users/DOMAIN\\jsmith", "/api/users/a|b" }) {
            String statusLine = statusLine("localhost", "GET " + path + " HTTP/1.1\r\nHost: localhost\r\nX-Requested-With: test\r\nConnection: close\r\n\r\n");
            assertTrue(path + ": " + statusLine, statusLine.startsWith("HTTP/1.1 500 "));
        }
    }

    /**
     * Request lines that a browser or the Administrator would not send. These record what the
     * server does with them, not what it should do.
     */
    @Test
    public void testUnusualRequestPaths() throws Exception {
        // An encoded dot segment is resolved like a plain one, and a fragment is ignored
        assertEquals("HTTP/1.1 200 OK", statusLine("localhost", "GET /javadocs/%2e%2e/index.html HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n"));
        assertEquals("HTTP/1.1 200 OK", statusLine("localhost", "GET /index.html#frag HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n"));

        // An empty path segment is skipped when a file is looked up, so the file is served. With
        // Jetty 9 that was so everywhere but on Windows, where it answered 404.
        assertEquals("HTTP/1.1 200 OK", statusLine("localhost", "GET //index.html HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n"));
        // It is not skipped when a context or an API resource is matched
        assertEquals("HTTP/1.1 404 Not Found", statusLine("localhost", "GET /api//server/version HTTP/1.1\r\nHost: localhost\r\nX-Requested-With: test\r\nConnection: close\r\n\r\n"));
        assertEquals("HTTP/1.1 404 Not Found", statusLine("localhost", "GET //api/server/version HTTP/1.1\r\nHost: localhost\r\nX-Requested-With: test\r\nConnection: close\r\n\r\n"));
        assertEquals(404, request("GET", http + "//api/server/version", "X-Requested-With", "test").status);

        // A %u escape is decoded, here to the i of index.html
        assertEquals("HTTP/1.1 200 OK", statusLine("localhost", "GET /%u0069ndex.html HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n"));

        // Nothing above a context's folder is served, however the path is written. The key store is
        // in the folder above public_html. The backslash forms only mean anything on Windows, where
        // a backslash separates folders.
        for (String path : new String[] { "/../keystore.jks", "/%2e%2e/keystore.jks", "/..%2Fkeystore.jks", "/..%5Ckeystore.jks", "/..\\keystore.jks", "/javadocs/..%5C..%5Ckeystore.jks", "/webstart/client-lib/..%5Ckeystore.jks", "/..;/keystore.jks" }) {
            String statusLine = statusLine("localhost", "GET " + path + " HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n");
            assertTrue(path + ": " + statusLine, statusLine.startsWith("HTTP/1.1 400 ") || statusLine.startsWith("HTTP/1.1 404 "));
        }

        // A URL with a user name is rejected
        assertTrue(statusLine("localhost", "GET https://user@localhost/index.html HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n").startsWith("HTTP/1.1 400 "));

        // Two Host headers are accepted
        assertEquals("HTTP/1.1 200 OK", statusLine("localhost", "GET /index.html HTTP/1.1\r\nHost: a\r\nHost: b\r\nConnection: close\r\n\r\n"));

        // So is a full URL whose host differs from the Host header
        assertEquals("HTTP/1.1 200 OK", statusLine("localhost", "GET https://other.example/index.html HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n"));

        // The plain HTTP connector treats paths and Host headers the same way
        assertEquals(200, request("GET", http + "/javadocs/%2e%2e/index.html").status);
        assertEquals(404, request("GET", http + "/..%5Ckeystore.jks").status);
        try (Socket socket = new Socket("127.0.0.1", new URL(http).getPort())) {
            socket.setSoTimeout(10000);
            socket.getOutputStream().write("GET /index.html HTTP/1.1\r\nHost: a\r\nHost: b\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
            assertTrue(new String(IOUtils.toByteArray(socket.getInputStream()), StandardCharsets.ISO_8859_1).startsWith("HTTP/1.1 200 OK\r\n"));
        }
    }

    @Test
    public void testWebstartLibraries() throws Exception {
        Result result = request("GET", https + "/webstart/client-lib/test.jar");
        assertEquals(200, result.status);
        assertEquals("application/java-archive", result.header("Content-Type"));
        assertEquals("CLIENT-JAR", result.bodyText());

        assertEquals("EXT-JAR", request("GET", https + "/webstart/extensions/libs/myext/lib.jar").bodyText());
        assertEquals(404, request("GET", https + "/webstart/client-lib/missing.jar").status);

        // The client-lib directory is listed
        result = request("GET", https + "/webstart/client-lib/");
        assertEquals(200, result.status);
        assertTrue(result.bodyText().contains("test.jar"));

        // Climbing from the extensions context into client-lib is not served
        assertEquals(404, request("GET", https + "/webstart/extensions/libs/../client-lib/test.jar").status);
        assertEquals(404, request("GET", https + "/webstart/extensions/libs/%2e%2e/client-lib/test.jar").status);

        // An encoded slash does not separate folders. In Jetty 9 it did, and this served the file.
        assertEquals(404, request("GET", https + "/webstart/client-lib%2Ftest.jar").status);
    }

    @Test
    public void testJavadocs() throws Exception {
        // Jetty 9 redirected with 302 and an absolute location
        Result result = request("GET", https + "/javadocs");
        assertEquals(301, result.status);
        assertEquals("/javadocs/", result.header("Location"));

        assertEquals("<html>javadocs</html>", request("GET", https + "/javadocs/").bodyText());

        // Directories without an index are listed
        result = request("GET", https + "/javadocs/pkg/");
        assertEquals(200, result.status);
        assertTrue(result.bodyText().contains("a.html"));

        // A folder inside the context is redirected to its slash too, still with 302. Jetty 9 sent an
        // absolute location here as well.
        result = request("GET", https + "/javadocs/pkg");
        assertEquals(302, result.status);
        assertEquals("/javadocs/pkg/", result.header("Location"));
    }

    @Test
    public void testLauncherInstallerDownloads() throws Exception {
        Result result = request("GET", https + "/launcher/windows.exe");
        assertEquals(200, result.status);
        assertEquals("application/octet-stream", result.header("Content-Type"));
        assertEquals("attachment; filename=oie-launcher-windows.exe", result.header("Content-Disposition"));
        assertEquals("WINDOWS-INSTALLER", result.bodyText());

        result = request("GET", https + "/launcher/windows.exe", "Accept-Encoding", "gzip");
        assertEquals(200, result.status);
        assertEquals("gzip", result.header("Content-Encoding"));
        assertEquals("WINDOWS-INSTALLER", gunzip(result.body));

        assertEquals(200, request("HEAD", https + "/launcher/windows.exe").status);

        // Anything below the installer's path gets the installer too
        assertEquals("WINDOWS-INSTALLER", request("GET", https + "/launcher/windows.exe/x").bodyText());

        // Other methods are not found. Jetty 9 passed them on to the next context, which answered 405.
        assertEquals(404, request("POST", https + "/launcher/windows.exe").status);

        // An installer that was not shipped is a 404 with no body
        result = request("GET", https + "/launcher/macos.dmg");
        assertEquals(404, result.status);
        assertEquals(0, result.body.length);
    }

    @Test
    public void testApiIsOnlyServedOverHttps() throws Exception {
        assertEquals(404, request("GET", http + "/api/").status);
        assertEquals(404, request("GET", http + "/api/server/version", "X-Requested-With", "test").status);

        Result result = request("GET", https + "/api");
        assertEquals(301, result.status);
        assertEquals("/api/", result.header("Location"));

        assertEquals("<html>swagger ui</html>", request("GET", https + "/api/").bodyText());
    }

    @Test
    public void testApiRequiresRequestedWithHeader() throws Exception {
        Result result = request("GET", https + "/api/server/version");
        assertEquals(400, result.status);
        assertTrue(result.bodyText().contains("All requests must have &apos;X-Requested-With&apos; header"));
        assertEquals("DENY", result.header("X-Frame-Options"));
        assertEquals("nosniff", result.header("X-Content-Type-Options"));
        assertEquals("frame-ancestors 'none'", result.header("Content-Security-Policy"));
    }

    @Test
    public void testApiRequestsReachTheServlets() throws Exception {
        // The mocked controller returns no version, which the API sends as 204
        Result result = request("GET", https + "/api/server/version", "X-Requested-With", "test");
        assertEquals(204, result.status);
        assertEquals("DENY", result.header("X-Frame-Options"));
        assertEquals("max-age=31536000; includeSubDomains", result.header("Strict-Transport-Security"));
        assertNull(result.header("Server"));

        // An unauthenticated call gets a session cookie scoped to the API and marked Secure
        result = request("GET", https + "/api/system/info", "X-Requested-With", "test");
        assertEquals(401, result.status);
        String cookie = result.header("Set-Cookie");
        assertTrue(cookie, cookie.startsWith("JSESSIONID="));
        assertTrue(cookie, cookie.endsWith("; Path=/api; Secure"));

        assertEquals(404, request("GET", https + "/api/nonexistent", "X-Requested-With", "test").status);
    }

    @Test
    public void testApiExamples() throws Exception {
        assertEquals(301, request("GET", https + "/apiexamples").status);

        Result result = request("GET", https + "/apiexamples/x");
        assertEquals(200, result.status);
        assertEquals("No Example Found", result.bodyText());
    }

    @Test
    public void testTraceIsRejected() throws Exception {
        assertEquals("HTTP/1.1 405 Method Not Allowed", statusLine("localhost", "TRACE /webstart.jnlp HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n"));
        assertEquals("HTTP/1.1 405 Method Not Allowed", statusLine("localhost", "TRACE /api/server/version HTTP/1.1\r\nHost: localhost\r\nX-Requested-With: test\r\nConnection: close\r\n\r\n"));
        assertEquals("HTTP/1.1 405 Method Not Allowed", statusLine("localhost", "TRACE / HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n"));
        // In a file-only context it is not found; Jetty 9 answered 405 there too
        assertEquals("HTTP/1.1 404 Not Found", statusLine("localhost", "TRACE /webstart/client-lib/test.jar HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n"));
    }

    @Test
    public void testWebAppWithJspAndJstl() throws Exception {
        Result result = request("GET", https + "/hello/index.jsp?name=bob");
        assertEquals(200, result.status);
        assertEquals("text/html;charset=utf-8", result.header("Content-Type"));
        assertEquals("sum=2 el=bob jstl=bob", result.bodyText().trim());
        assertEquals("DENY", result.header("X-Frame-Options"));
        assertEquals("max-age=31536000; includeSubDomains", result.header("Strict-Transport-Security"));
        String cookie = result.header("Set-Cookie");
        assertTrue(cookie, cookie.startsWith("JSESSIONID="));
        assertTrue(cookie, cookie.endsWith("; Path=/hello; Secure"));

        assertEquals("sum=2 el= jstl=", request("GET", https + "/hello/").bodyText().trim());
        assertEquals("plain", request("GET", https + "/hello/plain.txt").bodyText());
        assertEquals(301, request("GET", https + "/hello").status);
        assertEquals(404, request("GET", https + "/hello/WEB-INF/web.xml").status);
        // A web app is not given a request path that Jetty 12 rejects by default. Jetty 9 gave it
        // this one, and it was not found.
        assertEquals(400, request("GET", https + "/hello/WEB-INF%5Cweb.xml").status);
        assertEquals(404, request("GET", https + "/hello/%57EB-INF/web.xml").status);
        assertEquals(404, request("GET", https + "/hello/x/%2e%2e/WEB-INF/web.xml").status);

        // A JSP under WEB-INF runs when a page of the web app includes it, and not when it is
        // requested, however the path to it is written. Jetty 9 answered 404 to all but the last.
        assertEquals("hidden=42", request("GET", https + "/hello/show.jsp").bodyText().trim());
        assertEquals(404, request("GET", https + "/hello/WEB-INF/hidden.jsp").status);
        for (String path : new String[] { "/hello/x/..%2FWEB-INF/hidden.jsp", "/hello/.%2FWEB-INF/hidden.jsp", "/hello/x/..%252FWEB-INF/hidden.jsp", "/hello/x/..%u002FWEB-INF/hidden.jsp", "/hello/x/..%5CWEB-INF/hidden.jsp", "/hello/x/..;/WEB-INF/hidden.jsp" }) {
            result = request("GET", https + path);
            assertEquals(path, 400, result.status);
            assertFalse(path, result.bodyText().contains("hidden=42"));
        }

        // The JSP servlet answers OPTIONS; the one Jetty 9 used answered 405
        assertEquals(200, request("OPTIONS", https + "/hello/index.jsp").status);
    }

    /**
     * The webstart servlet shares the root context with public_html. A query parameter it does not
     * accept makes it answer without building a JNLP, which shows the request reached it.
     */
    @Test
    public void testWebstartServletIsReached() throws Exception {
        for (String path : new String[] { "/webstart.jnlp?x=1", "/webstart?x=1" }) {
            Result result = request("GET", https + path);
            assertEquals(path, 200, result.status);
            assertEquals(path, "no-cache", result.header("Pragma"));
        }
    }

    @Test
    public void testUnknownPaths() throws Exception {
        assertEquals(404, request("GET", https + "/nothing").status);
        // The Jetty favicon is not served
        assertEquals(404, request("GET", https + "/favicon.ico").status);
    }

    /**
     * The certificate is issued to the server's own name, which clients rarely use to reach it. A
     * request is served whatever name it was sent to, with or without SNI.
     */
    @Test
    public void testHttpsDoesNotRequireTheHostToMatchTheCertificate() throws Exception {
        assertEquals("HTTP/1.1 200 OK", statusLine("localhost", "GET /index.html HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n"));
        assertEquals("HTTP/1.1 200 OK", statusLine(null, "GET /index.html HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n"));
        assertEquals("HTTP/1.1 200 OK", statusLine(BrandingConstants.SERVER_CERTIFICATE_CN, "GET /index.html HTTP/1.1\r\nHost: other.example\r\nConnection: close\r\n\r\n"));
        assertEquals("HTTP/1.1 200 OK", statusLine("other.example", "GET /index.html HTTP/1.1\r\nHost: other.example\r\nConnection: close\r\n\r\n"));
    }

    /**
     * A certificate that is allowed to sign other certificates, as a self-signed one often is, is
     * served like any other.
     */
    @Test
    public void testCertificateThatCanSignCertificatesIsServed() throws Exception {
        PropertiesConfiguration signerProperties = (PropertiesConfiguration) properties.clone();
        signerProperties.clearProperty("http.port");
        signerProperties.setProperty("keystore.path", writeKeyStore("signer.jks", new KeyUsage(KeyUsage.keyCertSign | KeyUsage.digitalSignature | KeyUsage.keyEncipherment)).getAbsolutePath());

        MirthWebServer signerServer = new MirthWebServer(signerProperties);
        try {
            signerServer.startup();
            int port = ((ServerConnector) signerServer.getConnectors()[0]).getLocalPort();
            assertEquals("HTTP/1.1 200 OK", statusLine(port, "localhost", "GET /index.html HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n"));
            assertEquals("HTTP/1.1 200 OK", statusLine(port, null, "GET /index.html HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n"));
        } finally {
            signerServer.stop();
        }
    }

    private static void write(String path, String content) throws IOException {
        File file = new File(baseDir, path);
        assertTrue(file.getParentFile().isDirectory() || file.getParentFile().mkdirs());
        Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * A web app with a JSP page that uses scripting, EL and a JSTL tag, so that the page only
     * renders if the JSP engine and the JSTL tag library are both set up.
     */
    private static void writeWebApp(File war) throws IOException {
        assertTrue(war.getParentFile().mkdirs());
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(war))) {
            zip.putNextEntry(new ZipEntry("WEB-INF/web.xml"));
            zip.write("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<web-app xmlns=\"http://xmlns.jcp.org/xml/ns/javaee\" version=\"3.1\"></web-app>\n".getBytes(StandardCharsets.UTF_8));
            zip.putNextEntry(new ZipEntry("index.jsp"));
            zip.write("<%@ taglib prefix=\"c\" uri=\"http://java.sun.com/jsp/jstl/core\" %>sum=<%= 1 + 1 %> el=${param.name} jstl=<c:out value=\"${param.name}\"/>\n".getBytes(StandardCharsets.UTF_8));
            zip.putNextEntry(new ZipEntry("plain.txt"));
            zip.write("plain".getBytes(StandardCharsets.UTF_8));
            zip.putNextEntry(new ZipEntry("WEB-INF/hidden.jsp"));
            zip.write("hidden=<%= 40 + 2 %>\n".getBytes(StandardCharsets.UTF_8));
            zip.putNextEntry(new ZipEntry("show.jsp"));
            zip.write("<jsp:include page=\"/WEB-INF/hidden.jsp\"/>\n".getBytes(StandardCharsets.UTF_8));
        }
    }

    /**
     * A key store like the one the server generates: one self-signed certificate under the
     * "mirthconnect" alias, issued to the server certificate CN. The server's own certificate has no
     * key usage; one can be given here.
     */
    private static File writeKeyStore(String fileName, KeyUsage keyUsage) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair keyPair = generator.generateKeyPair();
        X500Name name = new X500Name("CN=" + BrandingConstants.SERVER_CERTIFICATE_CN);
        Date now = new Date();
        JcaX509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(name, BigInteger.ONE, now, new Date(now.getTime() + 86400000L), name, keyPair.getPublic());
        if (keyUsage != null) {
            builder.addExtension(Extension.keyUsage, true, keyUsage);
        }
        X509Certificate certificate = new JcaX509CertificateConverter().getCertificate(builder.build(new JcaContentSignerBuilder("SHA256withRSA").build(keyPair.getPrivate())));

        KeyStore keyStore = KeyStore.getInstance("JCEKS");
        keyStore.load(null, null);
        keyStore.setKeyEntry("mirthconnect", keyPair.getPrivate(), "keypass".toCharArray(), new Certificate[] {
                certificate });

        File file = new File(baseDir, fileName);
        try (FileOutputStream out = new FileOutputStream(file)) {
            keyStore.store(out, "storepass".toCharArray());
        }
        return file;
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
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

    private static Result request(String method, String url, String... headers) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        if (connection instanceof HttpsURLConnection) {
            ((HttpsURLConnection) connection).setSSLSocketFactory(trustAll().getSocketFactory());
            ((HttpsURLConnection) connection).setHostnameVerifier((hostname, session) -> true);
        }
        connection.setInstanceFollowRedirects(false);
        connection.setRequestMethod(method);
        for (int i = 0; i < headers.length; i += 2) {
            connection.setRequestProperty(headers[i], headers[i + 1]);
        }
        if (method.equals("POST") || method.equals("PUT")) {
            connection.setDoOutput(true);
            connection.getOutputStream().write("a=1".getBytes(StandardCharsets.UTF_8));
        }

        Result result = new Result();
        result.status = connection.getResponseCode();
        for (Map.Entry<String, List<String>> header : connection.getHeaderFields().entrySet()) {
            // The status line is listed under a null name
            if (header.getKey() != null) {
                result.headers.put(header.getKey(), header.getValue());
            }
        }
        InputStream in = result.status >= 400 ? connection.getErrorStream() : connection.getInputStream();
        result.body = in == null ? new byte[0] : IOUtils.toByteArray(in);
        return result;
    }

    /**
     * Sends a request over a TLS connection with the given SNI name, or none, and returns the status
     * line of the response.
     */
    private static String statusLine(String sniHostName, String request) throws Exception {
        return statusLine(httpsPort, sniHostName, request);
    }

    private static String statusLine(int port, String sniHostName, String request) throws Exception {
        try (SSLSocket socket = (SSLSocket) trustAll().getSocketFactory().createSocket("127.0.0.1", port)) {
            SSLParameters parameters = socket.getSSLParameters();
            if (sniHostName != null) {
                parameters.setServerNames(Collections.singletonList(new SNIHostName(sniHostName)));
            }
            socket.setSSLParameters(parameters);
            socket.setSoTimeout(10000);
            socket.getOutputStream().write(request.getBytes(StandardCharsets.ISO_8859_1));
            String response = new String(IOUtils.toByteArray(socket.getInputStream()), StandardCharsets.ISO_8859_1);
            assertFalse(response.isEmpty());
            return response.substring(0, response.indexOf("\r\n"));
        }
    }

    private static String gunzip(byte[] bytes) throws IOException {
        try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(bytes))) {
            return IOUtils.toString(in, StandardCharsets.UTF_8);
        }
    }

    private static class Result {
        int status;
        // Header names are case-insensitive
        Map<String, List<String>> headers = new TreeMap<String, List<String>>(String.CASE_INSENSITIVE_ORDER);
        byte[] body;

        String header(String name) {
            List<String> values = headers.get(name);
            return values == null ? null : values.get(0);
        }

        String bodyText() {
            return new String(body, StandardCharsets.UTF_8);
        }
    }
}
