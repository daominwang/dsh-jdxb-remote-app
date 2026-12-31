package dev.dsh.jdxbremote;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.Map;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.Test;
import org.w3c.dom.NodeList;

/** Verifies the shipped Chinese UI copy and its dynamic-origin contract on the JVM. */
public class ResourceStringsTest {
    private static final String PHRASE = "将向此地址发送访问密钥";

    private static Path resDir() {
        Path cwd = Paths.get("").toAbsolutePath();
        Path direct = cwd.resolve("src/main/res");
        if (Files.isDirectory(direct)) return direct;
        Path nested = cwd.resolve("app/src/main/res");
        if (Files.isDirectory(nested)) return nested;
        throw new IllegalStateException("Cannot locate app/src/main/res from " + cwd);
    }

    private static Map<String, String> loadStrings() throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        NodeList nodes = factory.newDocumentBuilder()
                .parse(resDir().resolve("values/strings.xml").toFile())
                .getElementsByTagName("string");
        Map<String, String> strings = new HashMap<>();
        for (int i = 0; i < nodes.getLength(); i++) {
            org.w3c.dom.Element e = (org.w3c.dom.Element) nodes.item(i);
            String key = e.getAttribute("name");
            strings.put(key, e.getTextContent());
        }
        return strings;
    }

    @Test public void hardcodedDefaultPortIsGoneFromAllCopyAndHelpIsGeneric() throws Exception {
        String xml = new String(Files.readAllBytes(resDir().resolve("values/strings.xml")), StandardCharsets.UTF_8);
        assertFalse("strings.xml must not hardcode the old fixed port", xml.contains("18443"));
        assertFalse(xml.contains("端口固定"));
        Map<String, String> strings = loadStrings();
        String help = strings.get("help_server");
        assertTrue(help.contains("%1$s"));
        assertTrue(help.contains("1–65535"));
        assertTrue(help.contains("100.64.0.0/10"));
        assertTrue(help.contains("不会自动升级为 HTTPS"));
        assertTrue(strings.get("hint_server").contains("端口"));
    }

    @Test public void runtimeMessagesReceiveTheActualCanonicalOrigin() throws Exception {
        Map<String, String> strings = loadStrings();
        String[] dynamicOrigin = {
                "help_server", "network_unreachable", "login_timeout", "navigation_blocked",
                "navigation_blocked_toast", "connection_summary", "origin_change_clear_failed",
                "origin_change_cleared_waiting", "origin_change_confirm", "origin_switch_failed_kept_old"
        };
        for (String key : dynamicOrigin) {
            assertTrue(key + " must inject the actual origin via placeholder", strings.get(key).contains("%1$s"));
        }
        assertTrue(strings.get("navigation_blocked").contains("已保存的服务器 origin"));
        assertTrue(strings.get("navigation_blocked_toast").contains("已保存的服务器 origin"));
        assertTrue(strings.get("connection_summary").contains("完整 origin"));
        assertTrue(strings.get("navigation_blocked_toast").length() > 0);
        // Applying the production template with two different custom origins shows the exact
        // final address in both the change summary and the sending warning.
        String template = strings.get("origin_change_confirm");
        String current = "http://100.64.1.2:18443";
        for (String target : new String[]{"http://100.64.1.2:18444", "http://100.64.1.2:18614", "http://100.64.1.2:1", "http://100.64.1.2:65535", "http://100.64.1.3:18443"}) {
            String message = OriginSwitchCoordinator.confirmationMessage(template, current, target);
            assertTrue("must name old origin", message.contains(current));
            assertTrue("must contain final canonical target", message.contains(target));
            assertTrue("must warn before sending access secret to this address", message.contains(PHRASE + "：" + target));
            int phraseAt = message.indexOf(PHRASE);
            int targetAfterPhrase = message.indexOf(target, phraseAt);
            assertTrue(targetAfterPhrase > phraseAt);
            assertTrue("must explain cancellation", message.contains("取消"));
            assertTrue("must state old session reset and fresh verification", message.contains("Cookie") && message.contains("重新"));
            assertTrue("must not overclaim cache/WebStorage confirmation", message.contains("尽力") && message.contains("不提供逐项回执"));
            assertFalse("message must not leak an unresolved placeholder", message.contains("%1$s") || message.contains("%2$s"));
        }
    }

    @Test public void retryAndSecurityCopyRemainAvailable() throws Exception {
        Map<String, String> strings = loadStrings();
        for (String key : new String[]{"action_retry_origin_clear", "action_retry_origin_connect",
                "origin_change_clearing", "origin_change_cleared_waiting", "origin_change_auth_subtitle",
                "origin_change_auth_cancelled", "origin_change_clear_failed_generic", "origin_change_title",
                "origin_change_confirm_action", "auth_subtitle_auto", "auth_subtitle_save",
                "action_logout", "action_clear_secret", "action_retry_clear", "action_retry_cookie_clear",
                "cleanup_best_effort_warning", "vault_prefs_write_failed", "vault_rollback_unconfirmed",
                "origin_switch_rollback_unconfirmed"}) {
            assertTrue("missing copy for " + key, strings.containsKey(key) && !strings.get(key).trim().isEmpty());
        }
    }

    @Test public void cleanupSuccessCopyConfirmsOnlyCookiesAndDisclosesBestEffortScope() throws Exception {
        Map<String, String> strings = loadStrings();
        String originWaiting = strings.get("origin_change_cleared_waiting");
        assertTrue(originWaiting.contains("已确认清除旧会话 Cookie"));
        assertTrue(originWaiting.contains("尽力而为"));
        assertTrue(originWaiting.contains("不提供逐项完成回执"));
        assertFalse("must not claim cache/WebStorage are confirmed removed",
                originWaiting.contains("缓存与网页存储已清理") || originWaiting.contains("WebStorage 已清理"));
        for (String key : new String[]{"status_logged_out", "status_secret_cleared"}) {
            String copy = strings.get(key);
            assertTrue(key + " confirms Cookie result only", copy.contains("确认") && copy.contains("Cookie"));
            assertTrue(key + " discloses best-effort cache/WebStorage", copy.contains("尽力") && copy.contains("不提供逐项"));
        }
        String warning = strings.get("cleanup_best_effort_warning");
        assertTrue(warning.contains("可能仍有残留"));
        assertTrue(warning.contains("以上述说明为准"));
        String rollback = strings.get("origin_switch_rollback_unconfirmed");
        assertTrue(rollback.contains("未能确认原服务器配置"));
        assertTrue(rollback.contains("未向新地址发送访问密钥"));
    }

    @Test public void onlyDefaultChineseValuesResourcesExist() throws Exception {
        Path values = resDir().resolve("values");
        assertTrue(Files.isDirectory(values));
        int dirs = 0;
        try (DirectoryStream<Path> children = Files.newDirectoryStream(resDir())) {
            for (Path child : children) {
                if (!Files.isDirectory(child)) continue;
                dirs++;
                String name = child.getFileName().toString();
                assertFalse("no localized values-* overrides expected: " + name, name.startsWith("values-"));
            }
        }
        assertEquals(3, dirs); // drawable + default values + backup rules XML only
        assertTrue(Files.isRegularFile(resDir().resolve("xml/data_extraction_rules.xml")));
    }
}
