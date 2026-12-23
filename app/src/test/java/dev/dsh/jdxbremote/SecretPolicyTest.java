package dev.dsh.jdxbremote;

import static org.junit.Assert.assertThrows;

import java.security.SecureRandom;
import java.util.Base64;

import org.junit.Test;

public class SecretPolicyTest {
    private static char[] randomSecret(int bytes) {
        byte[] data = new byte[bytes];
        new SecureRandom().nextBytes(data);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(data).toCharArray();
    }

    @Test public void acceptsRandomSecretsLikePlugin() {
        for (int i = 0; i < 20; i++) {
            SecretPolicy.validate(randomSecret(32));
            SecretPolicy.validate(randomSecret(48));
        }
    }

    @Test public void rejectsMissingShortWhitespaceAndLowEntropySecrets() {
        assertThrows(IllegalArgumentException.class, () -> SecretPolicy.validate(null));
        assertThrows(IllegalArgumentException.class, () -> SecretPolicy.validate(new char[0]));
        assertThrows(IllegalArgumentException.class, () -> SecretPolicy.validate("abcdefgh".repeat(4).toCharArray())); // distinct 8, 32 chars, 96 bits < 100
        assertThrows(IllegalArgumentException.class, () -> SecretPolicy.validate("a".repeat(64).toCharArray()));
        assertThrows(IllegalArgumentException.class, () -> SecretPolicy.validate("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa ".toCharArray()));
        String withSpace = "abcdefghijklmnopqrstuvwxyz0123456789ABCDEFGH";
        assertThrows(IllegalArgumentException.class, () -> SecretPolicy.validate((withSpace.substring(0, 20) + " " + withSpace.substring(20)).toCharArray()));
    }
}
