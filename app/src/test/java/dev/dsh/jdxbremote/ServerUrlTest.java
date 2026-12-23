package dev.dsh.jdxbremote;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.net.URI;

import org.junit.Test;

public class ServerUrlTest {
    @Test public void acceptsMeshHttpOriginAndNormalizes() {
        assertEquals("http://100.64.1.2:18443", ServerUrl.normalize("http://100.64.1.2:18443"));
        assertEquals("http://100.64.1.2:18443", ServerUrl.normalize("  http://100.64.1.2:18443/  "));
        assertEquals("http://100.64.0.0:18443", ServerUrl.normalize("HTTP://100.64.0.0:18443"));
        assertEquals("http://100.127.255.255:18443", ServerUrl.normalize("http://100.127.255.255:18443"));
    }

    @Test public void defaultAndLegacySavedConfigStayCompatible() {
        assertEquals("http://100.64.1.2:18443", ServerUrl.DEFAULT);
        ServerUrl.Origin origin = ServerUrl.parse(ServerUrl.DEFAULT);
        assertEquals("http", origin.scheme());
        assertEquals("100.64.1.2", origin.host());
        assertEquals(18443, origin.port());
        assertEquals("100.64.1.2:18443", origin.authority());
        assertEquals(ServerUrl.DEFAULT, origin.origin());
        assertEquals(ServerUrl.DEFAULT, origin.display());
        assertEquals(ServerUrl.DEFAULT, origin.toString());
        assertEquals(origin, ServerUrl.parse("  HTTP://100.64.1.2:18443/  "));
        // Values saved by 1.0.x used the fixed default origin and still normalize identically.
        assertEquals("http://100.64.1.2:18443", ServerUrl.normalize(ServerUrl.DEFAULT));
    }

    @Test public void acceptsCustomPortsAndReturnsCanonicalFullOrigin() {
        int[] ports = {1, 80, 443, 18443, 18444, 18614, 65535};
        for (int port : ports) {
            String expected = "http://100.64.1.2:" + port;
            assertEquals(expected, ServerUrl.normalize("http://100.64.1.2:" + port));
            assertEquals(expected, ServerUrl.normalize("  HTTP://100.64.1.2:" + port + "/  "));
            ServerUrl.Origin origin = ServerUrl.parse("http://100.64.1.2:" + port);
            assertEquals("http", origin.scheme());
            assertEquals("100.64.1.2", origin.host());
            assertEquals(port, origin.port());
            assertEquals("100.64.1.2:" + port, origin.authority());
            assertEquals(expected, origin.origin());
            assertEquals(expected, origin.display());
            assertEquals(expected, origin.toString());
            assertEquals(origin, ServerUrl.parse(expected + "/"));
        }
        assertEquals("http://100.64.0.0:1", ServerUrl.normalize("http://100.64.0.0:1"));
        assertEquals("http://100.127.255.255:65535", ServerUrl.normalize("http://100.127.255.255:65535/"));
        assertEquals("http://100.64.1.2:18614", ServerUrl.parse("http://100.64.1.2:18614").display());
        assertNotEquals(ServerUrl.parse("http://100.64.1.2:18443"), ServerUrl.parse("http://100.64.1.2:18444"));
    }

    @Test public void rejectsHttpsMissingPortAndLegacyLeadingZeroSyntax() {
        assertThrows(IllegalArgumentException.class, () -> ServerUrl.normalize("https://100.64.1.2:18443"));
        assertThrows(IllegalArgumentException.class, () -> ServerUrl.normalize("https://100.64.1.2:18444"));
        assertThrows(IllegalArgumentException.class, () -> ServerUrl.normalize("http://100.64.1.2"));
        assertThrows(IllegalArgumentException.class, () -> ServerUrl.normalize("http://100.64.1.2/"));
        assertThrows(IllegalArgumentException.class, () -> ServerUrl.normalize("http://100.64.1.2:08443"));
        assertThrows(IllegalArgumentException.class, () -> ServerUrl.normalize("http://100.64.1.2:018443"));
        assertThrows(IllegalArgumentException.class, () -> ServerUrl.normalize(null));
    }

    @Test public void rejectsInvalidPortMatrix() {
        String[] bad = {
                // missing, empty or placeholder ports
                "http://100.64.1.2", "http://100.64.1.2:", "http://100.64.1.2:/",
                "http://100.64.1.2:port", "http://100.64.1.2:<port>", "http://100.64.1.2:%PORT%",
                // zero and out of range
                "http://100.64.1.2:0", "http://100.64.1.2:00", "http://100.64.1.2:00000",
                "http://100.64.1.2:65536", "http://100.64.1.2:655360", "http://100.64.1.2:99999",
                // leading zeros, signs, decimals, exponents, hex/binary and non-ASCII digits
                "http://100.64.1.2:018443", "http://100.64.1.2:08443", "http://100.64.1.2:01", "http://100.64.1.2:00080",
                "http://100.64.1.2:+1", "http://100.64.1.2:+18443", "http://100.64.1.2:-1", "http://100.64.1.2:-18443",
                "http://100.64.1.2:1.5", "http://100.64.1.2:18443.0", "http://100.64.1.2:1,5",
                "http://100.64.1.2:1e4", "http://100.64.1.2:0x480b", "http://100.64.1.2:0b10010000001011",
                "http://100.64.1.2:１８４４３",
                // non-numeric suffixes, percent encodings and stray colons
                "http://100.64.1.2:18443x", "http://100.64.1.2:x18443", "http://100.64.1.2:18443%00",
                "http://100.64.1.2:18443:80", "http://100.64.1.2::18443",
                // embedded or surrounding-port whitespace (outer URL whitespace is trimmed)
                "http://100.64.1.2: 18443", "http://100.64.1.2:\t18443", "http://100.64.1.2:18443\t80",
                "http://100.64.1.2:18443 80", "http://100.64.1.2:18 443", "http://100.64.1.2:18443 /",
                "http://100.64.1.2 :18443",
                // a port-looking suffix or path is not a port
                "http://100.64.1.2:18443/path", "http://100.64.1.2:18443//", "http://100.64.1.2:18443:18443"
        };
        for (String value : bad) {
            assertThrows("must reject invalid port: " + value, IllegalArgumentException.class, () -> ServerUrl.normalize(value));
        }
    }

    @Test public void rejectsPathsCredentialsQueriesFragmentsAndOtherSchemes() {
        String[] bad = {
                "", "   ", null, "100.64.1.2:18443", "100.64.1.2:18444", "http://100.64.1.2:18443/path",
                "http://100.64.1.2:18614/path", "http://100.64.1.2:18614//", "http://u:p@100.64.1.2:18443",
                "http://u:p@100.64.1.2:18614", "http://100.64.1.2:18443?x=1", "http://100.64.1.2:18614?x=1",
                "http://100.64.1.2:18443#frag", "http://100.64.1.2:18614#frag", "http://100.64.1.2:18614/path?x#f",
                "https://100.64.1.2:18443", "https://100.64.1.2:18614", "ftp://100.64.1.2:18614",
                "ws://100.64.1.2:18614", "//100.64.1.2:18614", "http:/100.64.1.2:18614",
                "http:100.64.1.2:18614", "http:///100.64.1.2:18614", "http://100.64.1.2:18614\\path",
                "http://example.test:18614"
        };
        for (String value : bad) {
            assertThrows("must reject: " + value, IllegalArgumentException.class, () -> ServerUrl.normalize(value));
        }
    }

    @Test public void rejectsNonMeshHostsAndNonCanonicalIpv4() {
        String[] badHosts = {
                "100.63.255.255", "100.128.0.1", "192.168.1.5", "10.0.0.1", "127.0.0.1", "0.0.0.0",
                "100.64.1.256", "100.64.1.2.3", "100.64.1", "100.64.1.", ".100.64.1.2", "100..1.2",
                "100.64.01.2", "100.066.1.002", "100.64.1.02", "0100.64.1.2", "100.64.1.2.",
                "100.64.1.2.evil.test", "100.64.1.2:80.example", "example.test", "localhost", "[::1]",
                "[::ffff:100.64.1.2]", "0x64420102", "6442451202", "100.64.1.2%00", "100.64.1.2 ", " 100.64.1.2"
        };
        for (String host : badHosts) {
            for (String port : new String[]{"18443", "18614"}) {
                String value = "http://" + host + ":" + port;
                assertThrows("must reject host: " + value, IllegalArgumentException.class, () -> ServerUrl.normalize(value));
            }
        }
    }

    @Test public void sameOriginComparesSchemeHostPortAndCanonicalAuthorityExactly() throws Exception {
        ServerUrl.Origin allowed = ServerUrl.parse("http://100.64.1.2:18614");
        assertTrue(ServerUrl.isSameOrigin(allowed, new URI("http://100.64.1.2:18614/")));
        assertTrue(ServerUrl.isSameOrigin(allowed, new URI("HTTP://100.64.1.2:18614/sessions/a?x=1#f")));
        assertFalse(ServerUrl.isSameOrigin(allowed, new URI("http://100.64.1.2:18443/")));
        assertFalse(ServerUrl.isSameOrigin(allowed, new URI("http://100.64.1.2:18615/")));
        assertFalse(ServerUrl.isSameOrigin(allowed, new URI("http://100.64.1.2/")));
        assertFalse(ServerUrl.isSameOrigin(allowed, new URI("https://100.64.1.2:18614/")));
        assertFalse(ServerUrl.isSameOrigin(allowed, new URI("http://100.64.1.3:18614/")));
        assertFalse(ServerUrl.isSameOrigin(allowed, new URI("http://user@100.64.1.2:18614/")));
        assertFalse(ServerUrl.isSameOrigin(allowed, new URI("http://100.64.1.2:018614/")));
        assertEquals(80, ServerUrl.parse("http://100.64.1.2:80").port());
        ServerUrl.Origin port80 = ServerUrl.parse("http://100.64.1.2:80");
        assertTrue(ServerUrl.isSameOrigin(port80, new URI("http://100.64.1.2:80/")));
        assertTrue("WebView may serialize the configured default port 80 without :80", ServerUrl.isSameOrigin(port80, new URI("http://100.64.1.2/")));
        assertTrue(ServerUrl.isSameOrigin(port80, new URI("http://100.64.1.2/sessions/x?y=1#z")));
        assertFalse(ServerUrl.isSameOrigin(port80, new URI("http://100.64.1.2:81/")));
        assertFalse(ServerUrl.isSameOrigin(port80, new URI("http://100.64.1.2:080/")));
        assertFalse(ServerUrl.isSameOrigin(port80, new URI("https://100.64.1.2/")));
        assertFalse("omitted port is not the non-default configured port", ServerUrl.isSameOrigin(allowed, new URI("http://100.64.1.2/")));
        assertFalse(ServerUrl.isSameOrigin(allowed, null));
        assertFalse(ServerUrl.isSameOrigin(null, new URI("http://100.64.1.2:18614/")));
    }
}
