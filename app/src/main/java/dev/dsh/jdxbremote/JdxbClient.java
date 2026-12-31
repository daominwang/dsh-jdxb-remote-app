package dev.dsh.jdxbremote;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;

/** Native one-shot login against /__jdxb/session. It never follows redirects or logs secrets/cookies. */
final class JdxbClient {
    enum Kind { SUCCESS, INVALID_SECRET, RATE_LIMITED, NETWORK_UNREACHABLE, TIMEOUT, SERVER_ERROR, UNEXPECTED }
    static final String SESSION_PATH = "/__jdxb/session";

    /** Transport seam; production always opens the validated origin's own URL. */
    interface ConnectionFactory {
        HttpURLConnection open(URL url) throws IOException;
    }

    private static final ConnectionFactory SYSTEM_CONNECTION_FACTORY =
            url -> (HttpURLConnection) url.openConnection();

    static final class Result {
        final Kind kind;
        final int status;
        final String setCookie;
        final int retryAfterSec;

        private Result(Kind kind, int status, String setCookie, int retryAfterSec) {
            this.kind = kind;
            this.status = status;
            this.setCookie = setCookie;
            this.retryAfterSec = retryAfterSec;
        }

        static Result of(Kind kind, int status) { return new Result(kind, status, null, 0); }
    }

    private static final int CONNECT_TIMEOUT_MS = 4500;
    private static final int READ_TIMEOUT_MS = 8000;
    private static final byte[] PREFIX = "access_secret=".getBytes(StandardCharsets.US_ASCII);
    private static final String SESSION_COOKIE_NAME = "jdxb_session";
    private static final String SESSION_COOKIE_PREFIX = SESSION_COOKIE_NAME + "=";
    private static final int MAX_SET_COOKIE_CHARS = 4096;
    private static final int MAX_COOKIE_VALUE_CHARS = 1024;

    private JdxbClient() {}

    static Result login(String normalizedBaseUrl, byte[] secretUtf8) {
        return login(normalizedBaseUrl, secretUtf8, SYSTEM_CONNECTION_FACTORY);
    }

    /**
     * Validates the target with the same strict ServerUrl rules as every other origin and builds
     * the native POST URL only from that canonical Origin. Invalid, non-mesh, missing-port or
     * otherwise unsafe input never opens a connection. The factory overload is package-private
     * so JVM tests can observe the exact URL and redirect transport to a loopback mock.
     */
    static Result login(String normalizedBaseUrl, byte[] secretUtf8, ConnectionFactory connectionFactory) {
        if (connectionFactory == null) return Result.of(Kind.UNEXPECTED, 0);
        final ServerUrl.Origin origin;
        try {
            origin = ServerUrl.parse(normalizedBaseUrl);
        } catch (IllegalArgumentException e) {
            return Result.of(Kind.UNEXPECTED, 0);
        }
        return loginToValidatedOrigin(origin, secretUtf8, connectionFactory);
    }

    private static Result loginToValidatedOrigin(ServerUrl.Origin origin, byte[] secretUtf8, ConnectionFactory connectionFactory) {
        HttpURLConnection connection = null;
        byte[] encoded = null;
        byte[] body = null;
        try {
            encoded = formEncode(secretUtf8);
            body = new byte[PREFIX.length + encoded.length];
            System.arraycopy(PREFIX, 0, body, 0, PREFIX.length);
            System.arraycopy(encoded, 0, body, PREFIX.length, encoded.length);
            if (Thread.currentThread().isInterrupted()) return Result.of(Kind.UNEXPECTED, 0);
            URL url = new URL(origin.origin() + SESSION_PATH);
            connection = connectionFactory.open(url);
            if (connection == null) return Result.of(Kind.UNEXPECTED, 0);
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(body.length);
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("Cache-Control", "no-store");
            connection.setRequestProperty("User-Agent", "dsh-jdxb-remote-android/1.1");
            if (Thread.currentThread().isInterrupted()) return Result.of(Kind.UNEXPECTED, 0);
            try (OutputStream out = connection.getOutputStream()) {
                out.write(body);
            }
            int status = connection.getResponseCode();
            if (status == 303) {
                String cookie = parseSessionCookieForStorage(connection.getHeaderField("Set-Cookie"));
                if (cookie != null) return new Result(Kind.SUCCESS, status, cookie, 0);
                return Result.of(Kind.UNEXPECTED, status);
            }
            if (status == 401) return Result.of(Kind.INVALID_SECRET, status);
            if (status == 429) return new Result(Kind.RATE_LIMITED, status, null, parseRetryAfter(connection.getHeaderField("Retry-After")));
            if (status >= 500) return Result.of(Kind.SERVER_ERROR, status);
            if (status == 403) return Result.of(Kind.INVALID_SECRET, status);
            return Result.of(Kind.UNEXPECTED, status);
        } catch (SocketTimeoutException e) {
            return Result.of(Kind.TIMEOUT, 0);
        } catch (ConnectException | NoRouteToHostException | UnknownHostException e) {
            return Result.of(Kind.NETWORK_UNREACHABLE, 0);
        } catch (IOException e) {
            return Result.of(Kind.NETWORK_UNREACHABLE, 0);
        } catch (RuntimeException e) {
            return Result.of(Kind.UNEXPECTED, 0);
        } finally {
            if (body != null) Arrays.fill(body, (byte) 0);
            if (encoded != null) Arrays.fill(encoded, (byte) 0);
            if (connection != null) connection.disconnect();
        }
    }

    /**
     * Accepts only a single opaque jdxb_session cookie from the plugin's 303 response and returns
     * a canonical Set-Cookie value safe for CookieManager. Unknown attributes are dropped; a
     * Domain scope or Secure flag (which cannot work on the required HTTP origin) rejects the
     * header. HttpOnly and Path=/ are always enforced, Max-Age must be a positive integer, and
     * line breaks/header separators are rejected. The token value is never logged.
     */
    static String parseSessionCookieForStorage(String header) {
        if (header == null || header.length() > MAX_SET_COOKIE_CHARS) return null;
        for (int i = 0; i < header.length(); i++) {
            char c = header.charAt(i);
            if (c == '\r' || c == '\n' || c == 0) return null;
        }
        String value = header.trim();
        if (value.isEmpty()) return null;
        String[] parts = value.split(";", -1);
        String pair = parts[0].trim();
        if (!pair.startsWith(SESSION_COOKIE_PREFIX)) return null;
        String token = pair.substring(SESSION_COOKIE_PREFIX.length());
        if (token.isEmpty() || token.length() > MAX_COOKIE_VALUE_CHARS) return null;
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            if (c < 0x21 || c > 0x7e || c == ';' || c == ',' || c == '"' || c == '\\') return null;
        }
        long maxAge = -1;
        String sameSite = null;
        for (int i = 1; i < parts.length; i++) {
            String attribute = parts[i].trim();
            if (attribute.isEmpty()) continue;
            int eq = attribute.indexOf('=');
            String name = (eq < 0 ? attribute : attribute.substring(0, eq)).trim().toLowerCase(Locale.ROOT);
            String attributeValue = eq < 0 ? null : attribute.substring(eq + 1).trim();
            if ("max-age".equals(name)) {
                if (attributeValue == null || attributeValue.isEmpty() || attributeValue.length() > 10) return null;
                for (int j = 0; j < attributeValue.length(); j++) {
                    char c = attributeValue.charAt(j);
                    if (c < '0' || c > '9') return null;
                }
                try { maxAge = Long.parseLong(attributeValue); } catch (NumberFormatException e) { return null; }
                if (maxAge <= 0 || maxAge > Integer.MAX_VALUE) return null;
            } else if ("path".equals(name)) {
                if (!"/".equals(attributeValue)) return null;
            } else if ("samesite".equals(name)) {
                if ("strict".equalsIgnoreCase(attributeValue)) sameSite = "Strict";
                else if ("lax".equalsIgnoreCase(attributeValue)) sameSite = "Lax";
                else return null;
            } else if ("domain".equals(name) || "secure".equals(name)) {
                return null;
            }
            // HttpOnly is accepted and always re-emitted below. Unknown attributes (for example
            // Priority) are intentionally not forwarded to CookieManager.
        }
        StringBuilder normalized = new StringBuilder(pair);
        if (maxAge > 0) normalized.append("; Max-Age=").append(maxAge);
        normalized.append("; Path=/; HttpOnly");
        if (sameSite != null) normalized.append("; SameSite=").append(sameSite);
        return normalized.toString();
    }

    static byte[] formEncode(byte[] raw) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(raw.length + 16);
        final char[] HEX = "0123456789ABCDEF".toCharArray();
        for (byte value : raw) {
            int b = value & 0xff;
            if ((b >= 'A' && b <= 'Z') || (b >= 'a' && b <= 'z') || (b >= '0' && b <= '9') || b == '-' || b == '.' || b == '_' || b == '~') {
                out.write(b);
            } else {
                out.write('%');
                out.write(HEX[b >>> 4]);
                out.write(HEX[b & 0x0f]);
            }
        }
        return out.toByteArray();
    }

    private static int parseRetryAfter(String value) {
        if (value == null) return 0;
        try {
            int seconds = Integer.parseInt(value.trim());
            return seconds > 0 ? Math.min(seconds, 3600) : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
