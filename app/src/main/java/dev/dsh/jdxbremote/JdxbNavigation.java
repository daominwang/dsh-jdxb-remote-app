package dev.dsh.jdxbremote;

import java.net.URI;
import java.net.URISyntaxException;

/**
 * Pure URL policy for WebView navigations. Only the currently saved/validated full origin
 * (http scheme + mesh IPv4 + explicit port, all three compared exactly) may be displayed;
 * /__jdxb/login on that origin (after RFC 3986 dot-segment removal on the percent-decoded path)
 * is the signal to re-authenticate and log in again. about:blank is the app's own clearing state.
 */
final class JdxbNavigation {
    enum Target { ALLOWED, LOGIN, INTERNAL, BLOCKED }

    private static final String LOGIN_PATH = "/__jdxb/login";

    private JdxbNavigation() {}

    static Target classify(String allowedBaseUrl, String candidateUrl) {
        if (candidateUrl == null) return Target.BLOCKED;
        if ("about:blank".equals(candidateUrl)) return Target.INTERNAL;
        final ServerUrl.Origin allowed;
        final URI target;
        try {
            allowed = ServerUrl.parse(allowedBaseUrl);
            target = new URI(candidateUrl);
        } catch (IllegalArgumentException | URISyntaxException e) {
            return Target.BLOCKED;
        }
        // Exact scheme + host + port comparison against the one saved origin: same IPv4 on a
        // different port (including the historical default), another host or another scheme is
        // never treated as the app's origin, even for /__jdxb/login or redirect targets.
        if (!ServerUrl.isSameOrigin(allowed, target)) return Target.BLOCKED;
        String path = target.getPath();
        if (path != null && LOGIN_PATH.equals(removeDotSegments(path))) return Target.LOGIN;
        return Target.ALLOWED;
    }

    /**
     * RFC 3986 section 5.2.4 remove_dot_segments on an already percent-decoded path. Dot segments
     * that arrive literally or as %2e forms are therefore resolved before the login comparison;
     * extra leading slashes are preserved and never become the exact login path.
     */
    static String removeDotSegments(String path) {
        if (path == null || path.isEmpty()) return "";
        StringBuilder input = new StringBuilder(path);
        StringBuilder output = new StringBuilder(path.length());
        while (input.length() > 0) {
            if (startsWith(input, "../")) {
                input.delete(0, 3);
            } else if (startsWith(input, "./")) {
                input.delete(0, 2);
            } else if (startsWith(input, "/./")) {
                input.delete(0, 2); // "/./x" -> "/x"
            } else if (equals(input, "/.")) {
                input.setLength(0);
                input.append('/');
            } else if (startsWith(input, "/../")) {
                input.delete(0, 3); // "/../x" -> "/x"
                removeLastOutputSegment(output);
            } else if (equals(input, "/..")) {
                input.setLength(0);
                input.append('/');
                removeLastOutputSegment(output);
            } else if (equals(input, ".") || equals(input, "..")) {
                input.setLength(0);
            } else {
                int searchFrom = input.charAt(0) == '/' ? 1 : 0;
                int nextSlash = input.indexOf("/", searchFrom);
                if (nextSlash < 0) {
                    output.append(input);
                    input.setLength(0);
                } else {
                    output.append(input, 0, nextSlash);
                    input.delete(0, nextSlash);
                }
            }
        }
        return output.toString();
    }

    private static boolean startsWith(StringBuilder value, String prefix) {
        if (value.length() < prefix.length()) return false;
        for (int i = 0; i < prefix.length(); i++) {
            if (value.charAt(i) != prefix.charAt(i)) return false;
        }
        return true;
    }

    private static boolean equals(StringBuilder value, String expected) {
        if (value.length() != expected.length()) return false;
        for (int i = 0; i < expected.length(); i++) {
            if (value.charAt(i) != expected.charAt(i)) return false;
        }
        return true;
    }

    private static void removeLastOutputSegment(StringBuilder output) {
        int slash = output.lastIndexOf("/");
        output.setLength(slash >= 0 ? slash : 0);
    }
}
