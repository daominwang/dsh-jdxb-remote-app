package dev.dsh.jdxbremote;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;

public class JdxbClientTest {
    private static final String TARGET_ORIGIN = "http://100.64.1.2:18444";

    private static final class MockServer implements AutoCloseable {
        final ServerSocket server;
        final AtomicReference<String> body = new AtomicReference<>();
        final Thread thread;

        MockServer(int status, Map<String, String> headers) throws IOException {
            server = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
            thread = new Thread(() -> {
                try (Socket socket = server.accept()) {
                    socket.setSoTimeout(5000);
                    InputStream in = socket.getInputStream();
                    ByteArrayOutputStream head = new ByteArrayOutputStream();
                    int matched = 0;
                    byte[] end = {'\r', '\n', '\r', '\n'};
                    while (matched < 4) {
                        int b = in.read();
                        if (b < 0) throw new IOException("eof in headers");
                        head.write(b);
                        if (b == end[matched]) matched++; else matched = (b == '\r') ? 1 : 0;
                    }
                    String headerText = head.toString(StandardCharsets.ISO_8859_1);
                    int contentLength = 0;
                    for (String line : headerText.split("\r\n")) {
                        if (line.toLowerCase().startsWith("content-length:")) contentLength = Integer.parseInt(line.substring(15).trim());
                    }
                    byte[] requestBody = new byte[contentLength];
                    int read = 0;
                    while (read < contentLength) {
                        int n = in.read(requestBody, read, contentLength - read);
                        if (n < 0) break;
                        read += n;
                    }
                    body.set(new String(requestBody, 0, read, StandardCharsets.UTF_8));
                    StringBuilder response = new StringBuilder();
                    response.append("HTTP/1.1 ").append(status).append(" Mock\r\n");
                    response.append("Connection: close\r\nContent-Length: 0\r\n");
                    for (Map.Entry<String, String> h : headers.entrySet()) response.append(h.getKey()).append(": ").append(h.getValue()).append("\r\n");
                    response.append("\r\n");
                    socket.getOutputStream().write(response.toString().getBytes(StandardCharsets.ISO_8859_1));
                    socket.getOutputStream().flush();
                } catch (IOException ignored) {
                }
            }, "jdxb-mock-server");
            thread.setDaemon(true);
            thread.start();
        }

        String baseUrl() { return "http://127.0.0.1:" + server.getLocalPort(); }
        @Override public void close() throws IOException { server.close(); }
    }

    /**
     * Routes the already-validated production request URL to the loopback mock while recording
     * the exact URL JdxbClient built. Only transport is redirected; validation, method, headers
     * and secret handling stay on the production code path.
     */
    private static JdxbClient.ConnectionFactory routingTo(MockServer mock, AtomicReference<String> requested) {
        return url -> {
            if (requested != null) requested.set(url.toExternalForm());
            URL loopback = new URL("http://127.0.0.1:" + mock.server.getLocalPort() + url.getFile());
            return (HttpURLConnection) loopback.openConnection();
        };
    }

    private static JdxbClient.Result loginMock(MockServer mock, byte[] secret) {
        return JdxbClient.login(TARGET_ORIGIN, secret, routingTo(mock, null));
    }

    private static Map<String, String> headers(String... keyValues) {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) map.put(keyValues[i], keyValues[i + 1]);
        return map;
    }

    @Test public void successfulLoginReturnsOnlySessionCookieAndFormEncodesSecret() throws Exception {
        try (MockServer mock = new MockServer(303, headers("Set-Cookie", "jdxb_session=signed-value; Max-Age=43200; Path=/; HttpOnly; SameSite=Strict"))) {
            AtomicReference<String> requested = new AtomicReference<>();
            JdxbClient.Result result = JdxbClient.login("  HTTP://100.64.1.2:18444/  ", "abc+/= 123".getBytes(StandardCharsets.UTF_8), routingTo(mock, requested));
            assertEquals("native POST must target canonical validated origin + session path", "http://100.64.1.2:18444/__jdxb/session", requested.get());
            assertEquals(JdxbClient.Kind.SUCCESS, result.kind);
            assertEquals(303, result.status);
            assertEquals("access_secret=abc%2B%2F%3D%20123", mock.body.get());
            assertNotNull(result.setCookie);
            assertEquals(true, result.setCookie.startsWith("jdxb_session="));
        }
    }

    @Test public void mapsRejectedSecretRateLimitAndServerError() throws Exception {
        try (MockServer mock = new MockServer(401, headers())) {
            assertEquals(JdxbClient.Kind.INVALID_SECRET, loginMock(mock, new byte[]{'x'}).kind);
        }
        try (MockServer mock = new MockServer(429, headers("Retry-After", "7"))) {
            JdxbClient.Result limited = loginMock(mock, new byte[]{'x'});
            assertEquals(JdxbClient.Kind.RATE_LIMITED, limited.kind);
            assertEquals(7, limited.retryAfterSec);
        }
        try (MockServer mock = new MockServer(503, headers())) {
            JdxbClient.Result serverError = loginMock(mock, new byte[]{'x'});
            assertEquals(JdxbClient.Kind.SERVER_ERROR, serverError.kind);
            assertEquals(503, serverError.status);
        }
    }

    @Test public void missingRedirectOrCookieIsNotTreatedAsSuccess() throws Exception {
        try (MockServer mock = new MockServer(303, headers())) {
            assertEquals(JdxbClient.Kind.UNEXPECTED, loginMock(mock, new byte[]{'x'}).kind);
        }
    }

    @Test public void unreachableServerIsClassifiedWithoutThrowing() throws Exception {
        int port;
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) { port = socket.getLocalPort(); }
        AtomicReference<String> requested = new AtomicReference<>();
        JdxbClient.Result result = JdxbClient.login("http://100.64.1.2:18614", new byte[]{'x'}, url -> {
            requested.set(url.toExternalForm());
            return (HttpURLConnection) new URL("http://127.0.0.1:" + port + url.getFile()).openConnection();
        });
        assertEquals("http://100.64.1.2:18614/__jdxb/session", requested.get());
        assertEquals(JdxbClient.Kind.NETWORK_UNREACHABLE, result.kind);
        assertNull(result.setCookie);
    }

    @Test public void only303WithUsableCookieIsSuccess() throws Exception {
        String valid = "jdxb_session=signed-value; Max-Age=43200; Path=/; HttpOnly; SameSite=Strict";
        try (MockServer mock = new MockServer(302, headers("Set-Cookie", valid))) {
            JdxbClient.Result result = loginMock(mock, new byte[]{'x'});
            assertEquals(JdxbClient.Kind.UNEXPECTED, result.kind);
            assertNull(result.setCookie);
        }
        try (MockServer mock = new MockServer(303, headers("Set-Cookie", "other=value; Path=/; HttpOnly"))) {
            assertEquals(JdxbClient.Kind.UNEXPECTED, loginMock(mock, new byte[]{'x'}).kind);
        }
        try (MockServer mock = new MockServer(303, headers("Set-Cookie", "jdxb_session=; Max-Age=0; Path=/; HttpOnly"))) {
            assertEquals(JdxbClient.Kind.UNEXPECTED, loginMock(mock, new byte[]{'x'}).kind);
        }
    }

    @Test public void sessionCookieIsCanonicalizedWithHttpOnlyRootPathAndBoundedMaxAge() {
        assertEquals("jdxb_session=signed-value; Max-Age=43200; Path=/; HttpOnly; SameSite=Strict",
                JdxbClient.parseSessionCookieForStorage("jdxb_session=signed-value; Max-Age=43200; Path=/; HttpOnly; SameSite=Strict"));
        // HttpOnly is enforced even if a broken upstream response omitted it; unknown attributes
        // are never forwarded. The opaque token is restricted to visible non-separator ASCII.
        assertEquals("jdxb_session=abc_DEF-123.xyz; Path=/; HttpOnly",
                JdxbClient.parseSessionCookieForStorage(" jdxb_session=abc_DEF-123.xyz; Path=/; HttpOnly; Priority=High; Partitioned "));
        assertEquals("jdxb_session=t; Max-Age=60; Path=/; HttpOnly",
                JdxbClient.parseSessionCookieForStorage("jdxb_session=t;Max-Age=00060;Path=/;HttpOnly"));
        assertEquals("jdxb_session=t; Path=/; HttpOnly",
                JdxbClient.parseSessionCookieForStorage("jdxb_session=t"));
        assertEquals("jdxb_session=t; Path=/; HttpOnly; SameSite=Strict",
                JdxbClient.parseSessionCookieForStorage("jdxb_session=t; SameSite=Strict; Path=/; HttpOnly"));
        assertEquals("jdxb_session=t; Max-Age=7; Path=/; HttpOnly; SameSite=Lax",
                JdxbClient.parseSessionCookieForStorage("jdxb_session=t; Max-Age=7; Path=/; HttpOnly; SameSite=lax"));
    }

    @Test public void unsafeOrMalformedSessionCookiesAreRejected() {
        String[] bad = {
                null, "", "   ", "jdxb_session=", "other=1; Path=/; HttpOnly",
                "jdxb_session=; Path=/; HttpOnly", "jdxb_session=abc def; Path=/; HttpOnly",
                "jdxb_session=abc,evil=1; Path=/; HttpOnly", "jdxb_session=\"abc\"; Path=/; HttpOnly",
                "jdxb_session=abc\\def; Path=/; HttpOnly",
                "jdxb_session=t; Domain=example.test; Path=/; HttpOnly",
                "jdxb_session=t; Domain=; Path=/; HttpOnly",
                "jdxb_session=t; Secure; Path=/; HttpOnly",
                "jdxb_session=t; Path=/admin; HttpOnly", "jdxb_session=t; Path=/; HttpOnly; Path=/admin",
                "jdxb_session=t; Max-Age=0; Path=/; HttpOnly",
                "jdxb_session=t; Max-Age=-1; Path=/; HttpOnly",
                "jdxb_session=t; Max-Age=+1; Path=/; HttpOnly",
                "jdxb_session=t; Max-Age=99999999999; Path=/; HttpOnly",
                "jdxb_session=t; SameSite=None; Path=/; HttpOnly",
                "jdxb_session=t; SameSite=Unknown; Path=/; HttpOnly",
                "jdxb_session=t; Path=/; HttpOnly\r\nInjected: yes",
                "jdxb_session=t\n; Path=/; HttpOnly", "jdxb_session=t; Path=/; HttpOnly\r",
                "jdxb_session=t; Path=/; HttpOnly; bad=\u0000value"
        };
        for (String header : bad) {
            assertNull("must reject: " + header, JdxbClient.parseSessionCookieForStorage(header));
        }
        StringBuilder huge = new StringBuilder("jdxb_session=t; Path=/; HttpOnly; X=");
        while (huge.length() <= 4096) huge.append('a');
        assertNull(JdxbClient.parseSessionCookieForStorage(huge.toString()));
    }

    @Test public void nativeLoginRequestTargetsEachConfiguredPortOriginExactly() throws Exception {
        String[] targets = {
                "http://100.64.1.2:18443", "http://100.64.1.2:18444", "http://100.64.1.2:18614",
                "http://100.64.1.2:1", "http://100.64.1.2:80", "http://100.64.1.2:65535"
        };
        for (String target : targets) {
            try (MockServer mock = new MockServer(303, headers("Set-Cookie", "jdxb_session=signed-value; Max-Age=43200; Path=/; HttpOnly; SameSite=Strict"))) {
                AtomicReference<String> requested = new AtomicReference<>();
                JdxbClient.Result result = JdxbClient.login(target, new byte[]{'x'}, routingTo(mock, requested));
                assertEquals(JdxbClient.Kind.SUCCESS, result.kind);
                assertEquals(target + "/__jdxb/session", requested.get());
                URL requestedUrl = new URL(requested.get());
                assertEquals("http", requestedUrl.getProtocol());
                assertEquals("100.64.1.2", requestedUrl.getHost());
                assertEquals(Integer.parseInt(target.substring(target.lastIndexOf(':') + 1)), requestedUrl.getPort());
                assertEquals("/__jdxb/session", requestedUrl.getPath());
                assertNull(requestedUrl.getQuery());
                assertNull(requestedUrl.getRef());
                assertEquals("access_secret=x", mock.body.get());
            }
        }
        assertEquals("/__jdxb/session", JdxbClient.SESSION_PATH);
    }

    @Test public void invalidTargetOriginIsRejectedBeforeAnyConnectionIsOpened() {
        String[] bad = {
                null, "", "http://100.64.1.2", "http://100.64.1.2:", "http://100.64.1.2:0",
                "http://100.64.1.2:65536", "http://100.64.1.2:018614", "http://100.64.1.2:+18614",
                "http://100.64.1.2:18614x", "http://100.64.1.2:18614.5", "http://100.64.1.2:184 44",
                "https://100.64.1.2:18614", "http://127.0.0.1:18443", "http://192.168.1.5:18443",
                "http://100.64.1.2:18614/path", "http://user@100.64.1.2:18614",
                "http://100.64.1.2:18614?x=1", "http://100.64.1.2:18614#frag",
                "http://100.64.1.2:18614/__jdxb/session", "http://100.066.1.2:18614"
        };
        for (String value : bad) {
            AtomicInteger opened = new AtomicInteger();
            JdxbClient.Result result = JdxbClient.login(value, new byte[]{'x'}, url -> {
                opened.incrementAndGet();
                throw new IOException("must not open " + url);
            });
            assertEquals("must not open connection for " + value, 0, opened.get());
            assertEquals("invalid target kind for " + value, JdxbClient.Kind.UNEXPECTED, result.kind);
            assertEquals(0, result.status);
            assertNull(result.setCookie);
        }
        AtomicInteger opened = new AtomicInteger();
        assertEquals(JdxbClient.Kind.UNEXPECTED,
                JdxbClient.login("http://100.64.1.2:18444", new byte[]{'x'}, null).kind);
        assertEquals(0, opened.get());
    }
}
