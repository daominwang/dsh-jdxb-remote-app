package dev.dsh.jdxbremote;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class JdxbNavigationTest {
    private static final String BASE = "http://100.64.1.2:18443";

    @Test public void allowsOnlyTheValidatedMeshHttpOrigin() {
        assertEquals(JdxbNavigation.Target.ALLOWED, JdxbNavigation.classify(BASE, BASE + "/"));
        assertEquals(JdxbNavigation.Target.ALLOWED, JdxbNavigation.classify(BASE, BASE + "/sessions/abc?x=1#part"));
        assertEquals(JdxbNavigation.Target.ALLOWED, JdxbNavigation.classify(BASE, "HTTP://100.64.1.2:18443/__jdxb/loginish"));
        assertEquals(JdxbNavigation.Target.ALLOWED, JdxbNavigation.classify(BASE, "http://100.64.1.2:18443/__jdxb/session/extra"));
        assertEquals(JdxbNavigation.Target.ALLOWED, JdxbNavigation.classify("http://100.127.255.254:18443/", "http://100.127.255.254:18443/app"));
        assertEquals(JdxbNavigation.Target.INTERNAL, JdxbNavigation.classify(BASE, "about:blank"));
    }

    @Test public void recognizesOnlyLoginOnTheValidatedOrigin() {
        assertEquals(JdxbNavigation.Target.LOGIN, JdxbNavigation.classify(BASE, BASE + "/__jdxb/login"));
        assertEquals(JdxbNavigation.Target.LOGIN, JdxbNavigation.classify(BASE, BASE + "/__jdxb/login?next=%2F"));
        assertEquals(JdxbNavigation.Target.LOGIN, JdxbNavigation.classify(BASE, BASE + "/__jdxb/%6cogin"));
        assertEquals(JdxbNavigation.Target.BLOCKED, JdxbNavigation.classify(BASE, "http://100.64.1.3:18443/__jdxb/login"));
        assertEquals(JdxbNavigation.Target.BLOCKED, JdxbNavigation.classify(BASE, "https://100.64.1.2:18443/__jdxb/login"));
        assertEquals(JdxbNavigation.Target.ALLOWED, JdxbNavigation.classify(BASE, BASE + "/__jdxb/login/"));
        assertEquals(JdxbNavigation.Target.ALLOWED, JdxbNavigation.classify(BASE, BASE + "/__jdxb"));
    }

    @Test public void blocksOtherHostsPortsSchemesAndMalformedOrCredentialUrls() {
        String[] bad = {
                null, "", "not a url", "file:///android_asset/index.html", "javascript:alert(1)",
                "data:text/html,hello", "about:blank#fragment", "content://dev.dsh.jdxbremote/x",
                "https://100.64.1.2:18443/", "http://100.64.1.2/", "http://100.64.1.2:443/",
                "http://100.64.1.2:18443@evil.test/", "http://user:pass@100.64.1.2:18443/",
                "http://100.64.1.3:18443/", "http://100.63.255.255:18443/", "http://100.128.0.1:18443/",
                "http://192.168.1.5:18443/", "http://127.0.0.1:18443/", "http://localhost:18443/",
                "http://100.64.1.2.evil.test:18443/", "http://100.066.1.002:18443/",
                "http://[::ffff:100.64.1.2]:18443/", "http:100.64.1.2:18443/", "http:///__jdxb/login",
                " http://100.64.1.2:18443/"
        };
        for (String value : bad) {
            assertEquals("must block: " + value, JdxbNavigation.Target.BLOCKED, JdxbNavigation.classify(BASE, value));
        }
    }

    @Test public void resolvesDotSegmentsBeforeLoginDecision() {
        String[] dotSegmentLogins = {
                "/__jdxb/x/../login", "/__jdxb/./login", "/__jdxb/session/../login",
                "/__jdxb/../__jdxb/login", "/__jdxb/%2e%2e/__jdxb/login",
                "/__jdxb/x/%2e%2e/login", "/foo/../__jdxb/login",
                "/../../__jdxb/login", "/a/b/../../../__jdxb/login",
                "/__jdxb/x/%2E./login", "/__jdxb/x/.%2e/login"
        };
        for (String path : dotSegmentLogins) {
            assertEquals("must normalize and detect login: " + path, JdxbNavigation.Target.LOGIN, JdxbNavigation.classify(BASE, BASE + path));
        }
        // Normalization must not turn distinct slash/extra-segment paths into the exact login path.
        assertEquals(JdxbNavigation.Target.ALLOWED, JdxbNavigation.classify(BASE, BASE + "/__jdxb/login/."));
        assertEquals(JdxbNavigation.Target.ALLOWED, JdxbNavigation.classify(BASE, BASE + "/__jdxb//login"));
        assertEquals(JdxbNavigation.Target.ALLOWED, JdxbNavigation.classify(BASE, BASE + "/__jdxb/login/extra/.."));
        assertEquals(JdxbNavigation.Target.ALLOWED, JdxbNavigation.classify(BASE, BASE + "/__jdxb/%2E./login"));
        assertEquals("/login", JdxbNavigation.removeDotSegments("/__jdxb/../login"));
        assertEquals("/__jdxb/login/", JdxbNavigation.removeDotSegments("/__jdxb/login/extra/.."));
        assertEquals("/a/g", JdxbNavigation.removeDotSegments("/a/b/c/./../../g"));
        assertEquals("mid/6", JdxbNavigation.removeDotSegments("mid/content=5/../6"));
        assertEquals("/x", JdxbNavigation.removeDotSegments("/../x"));
        assertEquals("/__jdxb/login", JdxbNavigation.removeDotSegments("/__jdxb/login"));
    }

    @Test public void rejectsInvalidAllowedBase() {
        assertEquals(JdxbNavigation.Target.BLOCKED, JdxbNavigation.classify("https://100.64.1.2:18443", "https://100.64.1.2:18443/"));
        assertEquals(JdxbNavigation.Target.BLOCKED, JdxbNavigation.classify("http://192.168.1.5:18443", "http://192.168.1.5:18443/"));
        assertEquals(JdxbNavigation.Target.BLOCKED, JdxbNavigation.classify(null, BASE + "/"));
        assertEquals(JdxbNavigation.Target.BLOCKED, JdxbNavigation.classify(BASE, null));
    }
    @Test public void customPortsAllowSameOriginAndDetectLogin() {
        String[] ports = {"18444", "18614", "1", "65535"};
        for (String port : ports) {
            String base = "http://100.64.1.2:" + port;
            assertEquals(base, ServerUrl.normalize(base));
            assertEquals(JdxbNavigation.Target.ALLOWED, JdxbNavigation.classify(base, base + "/"));
            assertEquals(JdxbNavigation.Target.ALLOWED, JdxbNavigation.classify(base, base + "/sessions/abc?x=1#part"));
            assertEquals(JdxbNavigation.Target.ALLOWED, JdxbNavigation.classify(base, base + "/__jdxb/loginish"));
            assertEquals(JdxbNavigation.Target.ALLOWED, JdxbNavigation.classify(base, base + "/__jdxb/session/extra"));
            assertEquals(JdxbNavigation.Target.ALLOWED, JdxbNavigation.classify(base, base + "/?next=%2F"));
            assertEquals(JdxbNavigation.Target.ALLOWED, JdxbNavigation.classify(base, base + "/__jdxb/login/"));
            assertEquals(JdxbNavigation.Target.LOGIN, JdxbNavigation.classify(base, base + "/__jdxb/login"));
            assertEquals(JdxbNavigation.Target.LOGIN, JdxbNavigation.classify(base, base + "/__jdxb/login?next=%2F"));
            assertEquals(JdxbNavigation.Target.LOGIN, JdxbNavigation.classify(base, base + "/__jdxb/%6cogin"));
            assertEquals(JdxbNavigation.Target.LOGIN, JdxbNavigation.classify(base, base + "/__jdxb/x/../login"));
            assertEquals(JdxbNavigation.Target.LOGIN, JdxbNavigation.classify(base, base + "/__jdxb/%2e%2e/__jdxb/login"));
            assertEquals(JdxbNavigation.Target.LOGIN, JdxbNavigation.classify(base, base + "/__jdxb/x/%2E./login"));
            assertEquals(JdxbNavigation.Target.INTERNAL, JdxbNavigation.classify(base, "about:blank"));
            assertEquals(JdxbNavigation.Target.ALLOWED, JdxbNavigation.classify(base + "/", base + "/app"));
            assertEquals(JdxbNavigation.Target.ALLOWED, JdxbNavigation.classify("HTTP://100.64.1.2:" + port + "/", "HTTP://100.64.1.2:" + port + "/app"));
        }
        assertEquals(JdxbNavigation.Target.ALLOWED, JdxbNavigation.classify("http://100.127.255.255:18614/", "http://100.127.255.255:18614/app"));
        assertEquals(JdxbNavigation.Target.ALLOWED, JdxbNavigation.classify("http://100.64.0.0:1", "http://100.64.0.0:1/app"));
        // Port 80 is a valid configured port; WebView may omit the default :80 when serializing.
        String port80 = "http://100.64.1.2:80";
        assertEquals(JdxbNavigation.Target.ALLOWED, JdxbNavigation.classify(port80, "http://100.64.1.2:80/"));
        assertEquals(JdxbNavigation.Target.ALLOWED, JdxbNavigation.classify(port80, "http://100.64.1.2/"));
        assertEquals(JdxbNavigation.Target.ALLOWED, JdxbNavigation.classify(port80, "http://100.64.1.2/app?x=1#y"));
        assertEquals(JdxbNavigation.Target.LOGIN, JdxbNavigation.classify(port80, "http://100.64.1.2/__jdxb/login"));
        assertEquals(JdxbNavigation.Target.LOGIN, JdxbNavigation.classify(port80, "http://100.64.1.2/__jdxb/x/../login"));
        assertEquals(JdxbNavigation.Target.BLOCKED, JdxbNavigation.classify(port80, "http://100.64.1.2:81/"));
        assertEquals(JdxbNavigation.Target.BLOCKED, JdxbNavigation.classify(port80, "http://100.64.1.2:080/"));
        assertEquals(JdxbNavigation.Target.BLOCKED, JdxbNavigation.classify(BASE, "http://100.64.1.2/"));
    }

    @Test public void customPortOriginBlocksSameIpCrossPortSchemesHostsAndRedirectTargets() {
        String[] ports = {"18444", "18614", "1", "65535"};
        String[] otherPorts = {"1", "80", "443", "18443", "18444", "18614", "65534", "65535"};
        for (String port : ports) {
            String base = "http://100.64.1.2:" + port;
            java.util.ArrayList<String> bad = new java.util.ArrayList<>();
            for (String other : otherPorts) {
                if (other.equals(port)) continue;
                String cross = "http://100.64.1.2:" + other;
                bad.add(cross + "/");
                bad.add(cross + "/sessions/1?next=" + base + "/");
                bad.add(cross + "/__jdxb/login");
                bad.add(cross + "/__jdxb/login?next=" + base + "/");
                bad.add(cross + "/__jdxb/x/../login");
            }
            bad.add("https://100.64.1.2:" + port + "/");
            bad.add("https://100.64.1.2:" + port + "/__jdxb/login");
            bad.add("http://100.64.1.3:" + port + "/");
            bad.add("http://100.64.1.3:" + port + "/__jdxb/login");
            bad.add("http://100.64.0.0:" + port + "/");
            bad.add("http://100.127.255.255:" + port + "/");
            bad.add("http://127.0.0.1:" + port + "/");
            bad.add("http://100.64.1.2/");
            bad.add("http://100.64.1.2/__jdxb/login");
            bad.add("http://100.64.1.2:" + port + "@evil.test/");
            bad.add("http://user@100.64.1.2:" + port + "/__jdxb/login");
            bad.add("http://100.64.1.2:0" + port + "/");
            bad.add("http://100.64.1.2:+" + port + "/");
            bad.add("http://100.64.1.2:" + port + "x/");
            bad.add("https://evil.test/?redirect=http://100.64.1.2:" + port + "/__jdxb/login");
            bad.add("file:///android_asset/index.html");
            bad.add("javascript:location.href='http://100.64.1.2:" + port + "/'");
            for (String candidate : bad) {
                assertEquals("must block " + candidate + " for base " + base,
                        JdxbNavigation.Target.BLOCKED, JdxbNavigation.classify(base, candidate));
            }
        }
    }

    @Test public void invalidCustomPortBasesNeverBecomeAllowed() {
        String[] badBases = {
                "http://100.64.1.2:08443", "http://100.64.1.2:0", "http://100.64.1.2:65536",
                "http://100.64.1.2", "http://100.64.1.2:", "http://100.64.1.2:+18444",
                "https://100.64.1.2:18444", "http://100.64.1.2:18444/path",
                "http://192.168.1.5:18444", "http://100.64.01.2:18444", "http://100.64.1.2:18444?x=1"
        };
        for (String badBase : badBases) {
            assertEquals("must reject base " + badBase, JdxbNavigation.Target.BLOCKED,
                    JdxbNavigation.classify(badBase, "http://100.64.1.2:18444/"));
            assertEquals("must reject base with its own candidate " + badBase, JdxbNavigation.Target.BLOCKED,
                    JdxbNavigation.classify(badBase, badBase));
        }
    }
}
