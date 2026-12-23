package dev.dsh.jdxbremote;

import java.net.URI;
import java.util.Locale;

/**
 * Validates and normalizes the only server shape this wrapper connects to:
 * http://<JDXB mesh IPv4>:<explicit port 1..65535>.
 *
 * <p>The returned {@link Origin} is the single source of truth for scheme, host and port;
 * every URL, native request, navigation check and cookie decision derives from it. The
 * legacy saved default value remains valid and normalizes unchanged.</p>
 */
final class ServerUrl {
    static final String SCHEME = "http";
    static final int DEFAULT_PORT = 18443;
    static final String DEFAULT = "http://100.64.1.2:" + DEFAULT_PORT;
    static final int MIN_PORT = 1;
    static final int MAX_PORT = 65535;
    private static final String PREFIX = "http://";
    private static final int MAX_INPUT_LENGTH = 64;
    private static final int HTTP_DEFAULT_PORT = 80;

    /** Canonical http://IPv4:port origin. Instances are only produced by strict validation. */
    static final class Origin {
        private final String host;
        private final int port;

        private Origin(String host, int port) {
            this.host = host;
            this.port = port;
        }

        String scheme() { return SCHEME; }

        String host() { return host; }

        int port() { return port; }

        /** host:port exactly as validated, including the explicit port. */
        String authority() { return host + ":" + port; }

        /** Canonical full origin: scheme://host:port (no path, userinfo, query or fragment). */
        String origin() { return PREFIX + host + ":" + port; }

        /** Human-readable display form; identical to the canonical origin that is dialled. */
        String display() { return origin(); }

        @Override public String toString() { return origin(); }

        @Override public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof Origin)) return false;
            Origin that = (Origin) other;
            return port == that.port && host.equals(that.host);
        }

        @Override public int hashCode() { return 31 * host.hashCode() + port; }
    }

    private ServerUrl() {}

    /**
     * Parses a submitted server address or returns a canonical Origin. Accepts only http://
     * (scheme case-insensitive), one mesh IPv4 literal in 100.64.0.0/10, an explicit decimal
     * port 1..65535 and an optional single root slash. Outer surrounding whitespace is trimmed
     * for backwards compatibility; whitespace inside the authority/port is never accepted.
     */
    static Origin parse(String raw) {
        if (raw == null) throw new IllegalArgumentException("请输入服务器地址");
        String value = raw.trim();
        if (value.isEmpty()) throw new IllegalArgumentException("请输入服务器地址");
        if (value.length() > MAX_INPUT_LENGTH) throw new IllegalArgumentException("服务器地址过长");
        if (value.length() < PREFIX.length()
                || !PREFIX.equals(value.substring(0, PREFIX.length()).toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException("仅支持 http:// 节点小宝虚拟组网地址，不会自动改成 HTTPS");
        }
        String rest = value.substring(PREFIX.length());
        if (rest.isEmpty()) throw invalidAddress();
        if (rest.indexOf('?') >= 0 || rest.indexOf('#') >= 0 || rest.indexOf('@') >= 0) {
            throw new IllegalArgumentException("服务器地址不能包含账号、查询参数或片段");
        }
        if (rest.indexOf('\\') >= 0) throw invalidAddress();
        if (rest.endsWith("/")) rest = rest.substring(0, rest.length() - 1);
        if (rest.indexOf('/') >= 0) throw new IllegalArgumentException("服务器地址只填写根地址，不要带路径");
        if (rest.isEmpty()) throw invalidAddress();
        int colon = rest.indexOf(':');
        if (colon <= 0 || colon != rest.lastIndexOf(':') || colon == rest.length() - 1) {
            throw new IllegalArgumentException("服务器地址必须明确包含端口（" + MIN_PORT + "–" + MAX_PORT + "）");
        }
        String host = rest.substring(0, colon);
        String portText = rest.substring(colon + 1);
        int port = parsePort(portText);
        if (!isMeshIpv4(host)) {
            throw new IllegalArgumentException("服务器必须是 100.64.0.0/10 内的节点小宝虚拟组网 IPv4 地址");
        }
        return new Origin(host, port);
    }

    /** Convenience API: returns the canonical full origin (scheme://host:port). */
    static String normalize(String raw) { return parse(raw).origin(); }

    /**
     * Exact origin comparison for WebView/native URLs: scheme, host and effective port must
     * all equal the validated allowed origin. The raw authority must be the canonical host:port
     * so alternate numeric/encoding spellings never alias into the allowed origin. The one
     * canonicalization exception is a configured port 80, for which WebView/Chromium may omit
     * the default http port when serializing an otherwise identical URL (effective port is
     * still 80). Userinfo, opaque URIs and missing ports for non-80 origins are rejected.
     */
    static boolean isSameOrigin(Origin allowed, URI candidate) {
        if (allowed == null || candidate == null) return false;
        if (!candidate.isAbsolute() || candidate.isOpaque()) return false;
        if (!SCHEME.equalsIgnoreCase(candidate.getScheme())) return false;
        if (candidate.getRawUserInfo() != null) return false;
        String host = candidate.getHost();
        if (host == null || !allowed.host.equals(host)) return false;
        int rawPort = candidate.getPort();
        int effectivePort = rawPort == -1 ? HTTP_DEFAULT_PORT : rawPort;
        if (effectivePort != allowed.port) return false;
        String rawAuthority = candidate.getRawAuthority();
        if (rawAuthority == null) return false;
        if (allowed.authority().equals(rawAuthority)) return true;
        return allowed.port == HTTP_DEFAULT_PORT && rawPort == -1 && allowed.host.equals(rawAuthority);
    }

    /** Explicit decimal port only: no missing value, sign, leading zero, decimal point or whitespace. */
    private static int parsePort(String text) {
        if (text.isEmpty()) throw missingPort();
        if (text.length() > 5) throw invalidPort();
        if (text.length() > 1 && text.charAt(0) == '0') {
            throw new IllegalArgumentException("端口不能包含前导零，请填写 " + MIN_PORT + "–" + MAX_PORT + " 的十进制整数");
        }
        int port = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < '0' || c > '9') {
                throw new IllegalArgumentException("端口必须是 " + MIN_PORT + "–" + MAX_PORT + " 的十进制整数，不能包含符号、小数或空白");
            }
            port = port * 10 + (c - '0');
        }
        if (port < MIN_PORT || port > MAX_PORT) throw invalidPort();
        return port;
    }

    private static IllegalArgumentException missingPort() {
        return new IllegalArgumentException("服务器地址必须明确包含端口（" + MIN_PORT + "–" + MAX_PORT + "）");
    }

    private static IllegalArgumentException invalidPort() {
        return new IllegalArgumentException("端口必须是 " + MIN_PORT + "–" + MAX_PORT + " 的十进制整数");
    }

    private static IllegalArgumentException invalidAddress() {
        return new IllegalArgumentException("服务器地址格式无效，请填写 http://组网IPv4:端口");
    }

    static boolean isMeshIpv4(String host) {
        if (host == null) return false;
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) return false;
        int[] octets = new int[4];
        for (int i = 0; i < 4; i++) {
            String p = parts[i];
            if (p.isEmpty() || p.length() > 3) return false;
            if (p.length() > 1 && p.charAt(0) == '0') return false;
            for (int j = 0; j < p.length(); j++) {
                char c = p.charAt(j);
                if (c < '0' || c > '9') return false;
            }
            int n = Integer.parseInt(p);
            if (n > 255) return false;
            octets[i] = n;
        }
        return octets[0] == 100 && octets[1] >= 64 && octets[1] <= 127;
    }
}
