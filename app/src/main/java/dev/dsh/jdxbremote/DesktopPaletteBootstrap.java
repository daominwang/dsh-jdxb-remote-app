package dev.dsh.jdxbremote;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Serves a tiny same-origin bootstrap document before the first DSH page load. The installed
 * dsh-opencode-palette plugin keeps its selected palette in browser localStorage, which is not
 * shared between dsh-desktop and this WebView. A fresh WebView would otherwise start with the
 * plugin's dark default ('opencode') and persist that appearance into the DSH Host, changing the
 * desktop too. Seed the desktop's existing selection instead: no DSH files, settings API, CSS,
 * JavaScript bundle, or color values are modified; only this WebView's own client preference is
 * initialized to the palette already used by dsh-desktop.
 */
final class DesktopPaletteBootstrap {
    static final String PATH = "/__jdxb_native__/palette-bootstrap";
    static final String STORAGE_KEY = "dsh.opencode-palette.v2";
    // Snapshot of the palette selection stored by dsh-desktop on this computer (OpenCode Palette
    // 2.1.12): EVA day (light) with the desktop's typography. Keep this in sync if that selection
    // is intentionally changed on the desktop.
    static final String DESKTOP_PALETTE_STATE = "{\"enabled\":true,\"theme\":\"ip:evangelion-day\",\"mode\":\"mono\",\"size\":14,\"fontKey\":\"Maple Mono NF CN\",\"followAppearance\":true}";
    static final String HTML = buildHtml();
    private static final byte[] HTML_BYTES = HTML.getBytes(StandardCharsets.UTF_8);

    private DesktopPaletteBootstrap() {}

    static String urlFor(String allowedBaseUrl) {
        return ServerUrl.parse(allowedBaseUrl).origin() + PATH;
    }

    static boolean isBootstrapUrl(String allowedBaseUrl, String candidateUrl) {
        if (allowedBaseUrl == null || candidateUrl == null) return false;
        final ServerUrl.Origin allowed;
        final URI target;
        try {
            allowed = ServerUrl.parse(allowedBaseUrl);
            target = new URI(candidateUrl);
        } catch (IllegalArgumentException | URISyntaxException e) {
            return false;
        }
        return ServerUrl.isSameOrigin(allowed, target)
                && PATH.equals(target.getRawPath())
                && target.getRawQuery() == null && target.getRawFragment() == null;
    }

    static ByteArrayInputStream openHtmlStream() {
        return new ByteArrayInputStream(HTML_BYTES);
    }

    static Map<String, String> responseHeaders() {
        Map<String, String> headers = new HashMap<>();
        headers.put("Cache-Control", "no-store");
        headers.put("X-Content-Type-Options", "nosniff");
        return headers;
    }

    private static String buildHtml() {
        return "<!doctype html><html><head><meta charset=\"utf-8\"><script>"
                + "(function(){try{localStorage.setItem(" + jsString(STORAGE_KEY) + "," + jsString(DESKTOP_PALETTE_STATE) + ");}catch(e){}"
                + "location.replace(\"/\");})();"
                + "</script></head><body></body></html>";
    }

    private static String jsString(String value) {
        StringBuilder out = new StringBuilder(value.length() + 16);
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '\\': out.append("\\\\"); break;
                case '"': out.append("\\\""); break;
                case '<': out.append("\\u003c"); break;
                case '>': out.append("\\u003e"); break;
                case '&': out.append("\\u0026"); break;
                case '\n': out.append("\\n"); break;
                case '\r': out.append("\\r"); break;
                case '\u2028': out.append("\\u2028"); break;
                case '\u2029': out.append("\\u2029"); break;
                default: out.append(c);
            }
        }
        return out.append('"').toString();
    }
}
