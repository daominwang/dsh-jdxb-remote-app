package dev.dsh.jdxbremote;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class DesktopPaletteBootstrapTest {
    private static final String BASE = "http://100.64.1.2:18443";

    @Test
    public void matchesOnlyItsOwnOriginPath() {
        String bootstrap = DesktopPaletteBootstrap.urlFor(BASE);
        assertEquals("http://100.64.1.2:18443/__jdxb_native__/palette-bootstrap", bootstrap);
        assertTrue(DesktopPaletteBootstrap.isBootstrapUrl(BASE, bootstrap));
        assertFalse(DesktopPaletteBootstrap.isBootstrapUrl(BASE, BASE + "/"));
        assertFalse(DesktopPaletteBootstrap.isBootstrapUrl(BASE, "http://100.64.1.3:18443" + DesktopPaletteBootstrap.PATH));
        assertFalse(DesktopPaletteBootstrap.isBootstrapUrl(BASE, "https://100.64.1.2:18443" + DesktopPaletteBootstrap.PATH));
        assertFalse(DesktopPaletteBootstrap.isBootstrapUrl(BASE, bootstrap + "?x=1"));
        assertFalse(DesktopPaletteBootstrap.isBootstrapUrl(BASE, bootstrap + "#x"));
        assertFalse(DesktopPaletteBootstrap.isBootstrapUrl(BASE, "http://user@100.64.1.2:18443" + DesktopPaletteBootstrap.PATH));
        assertTrue(DesktopPaletteBootstrap.isBootstrapUrl("http://100.64.1.2:18443/", bootstrap));
    }

    @Test
    public void htmlSeedsDesktopPaletteBeforeRedirectingToDsh() {
        String html = DesktopPaletteBootstrap.HTML;
        assertTrue(html.contains("localStorage.setItem(\"dsh.opencode-palette.v2\",\"{\\\"enabled\\\":true,\\\"theme\\\":\\\"ip:evangelion-day\\\",\\\"mode\\\":\\\"mono\\\",\\\"size\\\":14,\\\"fontKey\\\":\\\"Maple Mono NF CN\\\",\\\"followAppearance\\\":true}\")"));
        assertTrue(html.contains("location.replace(\"/\")"));
        assertFalse(html.contains("</script><script"));
        assertFalse(html.toLowerCase().contains("token"));
        assertEquals("no-store", DesktopPaletteBootstrap.responseHeaders().get("Cache-Control"));
    }

    @Test
    public void bootstrapUrlAndMatcherFollowTheConfiguredFullOriginIncludingCustomPort() {
        String[] ports = {"18444", "18614", "1", "65535"};
        for (String port : ports) {
            String base = "http://100.64.1.2:" + port;
            String bootstrap = DesktopPaletteBootstrap.urlFor(base);
            assertEquals(base + DesktopPaletteBootstrap.PATH, bootstrap);
            assertTrue(DesktopPaletteBootstrap.isBootstrapUrl(base, bootstrap));
            assertTrue(DesktopPaletteBootstrap.isBootstrapUrl(base + "/", bootstrap));
            assertTrue(DesktopPaletteBootstrap.isBootstrapUrl("  HTTP://100.64.1.2:" + port + "/  ", bootstrap));
            // Same IP on any other port, including the historical default, is a different origin.
            for (String other : new String[]{"1", "443", "18443", "18444", "18614", "65535"}) {
                if (other.equals(port)) continue;
                String cross = "http://100.64.1.2:" + other;
                assertFalse("cross-port bootstrap must be rejected: " + cross,
                        DesktopPaletteBootstrap.isBootstrapUrl(base, cross + DesktopPaletteBootstrap.PATH));
            }
            assertFalse(DesktopPaletteBootstrap.isBootstrapUrl(base, "http://100.64.1.3:" + port + DesktopPaletteBootstrap.PATH));
            assertFalse(DesktopPaletteBootstrap.isBootstrapUrl(base, "https://100.64.1.2:" + port + DesktopPaletteBootstrap.PATH));
            assertFalse(DesktopPaletteBootstrap.isBootstrapUrl(base, DesktopPaletteBootstrap.urlFor("http://100.64.1.2:18443")));
        }
        assertFalse(DesktopPaletteBootstrap.isBootstrapUrl("http://100.64.1.2:08443", "http://100.64.1.2:8443" + DesktopPaletteBootstrap.PATH));
        assertFalse(DesktopPaletteBootstrap.isBootstrapUrl("http://100.64.1.2:65536", "http://100.64.1.2:65536" + DesktopPaletteBootstrap.PATH));
        String port80 = "http://100.64.1.2:80";
        assertEquals(port80 + DesktopPaletteBootstrap.PATH, DesktopPaletteBootstrap.urlFor(port80));
        assertTrue(DesktopPaletteBootstrap.isBootstrapUrl(port80, port80 + DesktopPaletteBootstrap.PATH));
        assertTrue("WebView may omit :80 on the default http port", DesktopPaletteBootstrap.isBootstrapUrl(port80, "http://100.64.1.2" + DesktopPaletteBootstrap.PATH));
        assertFalse(DesktopPaletteBootstrap.isBootstrapUrl("http://100.64.1.2:18444", "http://100.64.1.2" + DesktopPaletteBootstrap.PATH));
    }
}
