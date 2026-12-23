package dev.dsh.jdxbremote;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import org.junit.Test;

public class SecretVaultTextTest {
    @Test public void transportEncodingMatchesUtf8AndReturnsCallerOwnedBytes() {
        char[] value = "访问秘密-abc_123".toCharArray();
        byte[] encoded = SecretVault.utf8ForTransport(value);
        try {
            assertArrayEquals("访问秘密-abc_123".getBytes(StandardCharsets.UTF_8), encoded);
        } finally {
            Arrays.fill(encoded, (byte) 0);
        }
    }

    @Test public void unpairedSurrogateAndNullAreRejectedBeforeEncryptionOrPost() {
        assertThrows(IllegalArgumentException.class, () -> SecretVault.utf8ForTransport(null));
        assertThrows(IllegalArgumentException.class, () -> SecretVault.utf8ForTransport(new char[]{'a', '\ud800', 'b'}));
        assertThrows(IllegalArgumentException.class, () -> SecretVault.utf8ForTransport(new char[]{'a', '\udc00', 'b'}));
    }
}
