package dev.dsh.jdxbremote;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyPermanentlyInvalidatedException;
import android.security.keystore.KeyProperties;
import android.security.keystore.UserNotAuthenticatedException;
import android.util.Base64;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.KeyStoreException;
import java.util.Arrays;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Stores only AES-256-GCM ciphertext and its random IV in app-private SharedPreferences.
 *
 * <p>The non-exportable AES key lives in Android Keystore. It is auth-per-use: every encrypt and
 * decrypt needs a fresh CryptoObject authorization from BiometricPrompt (strong biometric or
 * device credential), and is unusable while the device is locked. Ciphertext is authenticated but
 * not encrypted for confidentiality in memory; plaintext is only returned to the caller that
 * completed the system authentication. Nothing here logs a secret, ciphertext or IV.</p>
 */
final class SecretVault {
    static final class VaultException extends Exception {
        final String reason;
        VaultException(String reason) { super(reason); this.reason = reason; }
    }

    /**
     * Holds a decrypting cipher initialized with the stored IV and the ciphertext it may consume.
     * Pass its cipher to BiometricPrompt.CryptoObject; only a successful prompt returns that cipher
     * authorized for one doFinal call.
     */
    static final class PendingDecryption {
        private final Cipher cipher;
        private final byte[] ciphertext;
        private boolean consumed = false;

        private PendingDecryption(Cipher cipher, byte[] ciphertext) {
            this.cipher = cipher;
            this.ciphertext = ciphertext;
        }

        Cipher cipher() { return cipher; }

        private byte[] takeCiphertext() throws VaultException {
            if (consumed) throw new VaultException("AUTH_REQUIRED");
            consumed = true;
            return ciphertext;
        }
    }

    private static final String PREFS = "jdxb_remote_secure_config";
    private static final String PREF_SERVER = ConfigCommitGuard.KEY_SERVER;
    private static final String PREF_CIPHER = ConfigCommitGuard.KEY_CIPHER;
    private static final String PREF_IV = ConfigCommitGuard.KEY_IV;
    // v2 keys are auth-per-use. The v1 alias belonged to the uncommitted time-bound draft and is
    // only removed when the user clears the secret; it is never used to protect new data.
    private static final String KEY_ALIAS = "dsh_jdxb_remote_access_v2";
    private static final String LEGACY_KEY_ALIAS = "dsh_jdxb_remote_access_v1";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final String ANDROID_KEYSTORE = "AndroidKeyStore";
    private static final int GCM_TAG_BITS = 128;
    private static final int GCM_TAG_BYTES = 16;
    private static final int GCM_IV_BYTES = 12;

    private final Context appContext;
    private final SharedPreferences prefs;
    private final ConfigCommitGuard.Store configStore;

    SecretVault(Context context) {
        this.appContext = context.getApplicationContext();
        this.prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        this.configStore = new ConfigCommitGuard.Store() {
            @Override public String read(String key) { return SecretVault.this.prefs.getString(key, null); }

            @Override public boolean commit(String server, String cipher, String iv) {
                SharedPreferences.Editor editor = SecretVault.this.prefs.edit();
                if (server == null) editor.remove(PREF_SERVER); else editor.putString(PREF_SERVER, server);
                if (cipher == null) editor.remove(PREF_CIPHER); else editor.putString(PREF_CIPHER, cipher);
                if (iv == null) editor.remove(PREF_IV); else editor.putString(PREF_IV, iv);
                return editor.commit();
            }
        };
    }

    boolean hasSecret() {
        String cipher = prefs.getString(PREF_CIPHER, null);
        String iv = prefs.getString(PREF_IV, null);
        return cipher != null && !cipher.isEmpty() && iv != null && !iv.isEmpty();
    }

    String loadServerUrl() { return prefs.getString(PREF_SERVER, ServerUrl.DEFAULT); }

    synchronized void saveServerUrl(String normalizedUrl) throws VaultException {
        String canonical;
        try { canonical = ServerUrl.normalize(normalizedUrl); }
        catch (IllegalArgumentException e) { throw new VaultException("INVALID_SERVER_URL"); }
        commitConfig(canonical, prefs.getString(PREF_CIPHER, null), prefs.getString(PREF_IV, null));
    }

    /**
     * Writes the non-plaintext configuration triple through {@link ConfigCommitGuard}. A false or
     * throwing first commit triggers an explicit rollback commit; callers get a failure either
     * way and an unconfirmed rollback is reported separately instead of being treated as kept.
     * SharedPreferences cannot provide a cross-process-crash transaction, so this is the
     * strongest in-process guarantee available without adding storage dependencies.
     */
    private void commitConfig(String server, String cipher, String iv) throws VaultException {
        ConfigCommitGuard.Outcome outcome = ConfigCommitGuard.commitOrRollback(configStore, server, cipher, iv);
        if (outcome == ConfigCommitGuard.Outcome.COMMITTED) return;
        if (outcome == ConfigCommitGuard.Outcome.FAILED_ROLLBACK_UNCONFIRMED) {
            throw new VaultException("PREFS_WRITE_ROLLBACK_UNCONFIRMED");
        }
        throw new VaultException("PREFS_WRITE_FAILED");
    }

    boolean isDeviceSecure() {
        KeyguardManager km = (KeyguardManager) appContext.getSystemService(Context.KEYGUARD_SERVICE);
        return km != null && km.isDeviceSecure();
    }

    /**
     * Creates/loads the auth-per-use AES key and returns a fresh GCM encrypting cipher. Key
     * generation needs no user authentication; the returned cipher can only encrypt after the
     * BiometricPrompt.CryptoObject wrapping it has been authorized.
     */
    synchronized Cipher beginEncryption() throws VaultException {
        try {
            SecretKey key = getOrCreateKey();
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key);
            return cipher;
        } catch (UserNotAuthenticatedException e) {
            throw new VaultException("AUTH_REQUIRED");
        } catch (KeyPermanentlyInvalidatedException e) {
            throw new VaultException("KEY_INVALIDATED");
        } catch (GeneralSecurityException | IOException | RuntimeException e) {
            throw new VaultException("KEYSTORE_UNAVAILABLE");
        }
    }

    /**
     * Encrypts the UTF-8 secret with the CryptoObject-authorized cipher and writes the ciphertext,
     * IV and normalized server URL in one commit through {@link ConfigCommitGuard}. A false or
     * throwing commit triggers an explicit rollback commit of the previous triple; if rollback
     * itself cannot be confirmed the caller receives PREFS_WRITE_ROLLBACK_UNCONFIRMED rather than
     * a success. SharedPreferences offers no cross-process-crash transaction. The caller retains
     * ownership of plaintextUtf8 and must wipe it after the login request; this method does not
     * modify or retain that array.
     */
    synchronized void saveSecret(Cipher authorizedCipher, byte[] plaintextUtf8, String normalizedBaseUrl) throws VaultException {
        if (authorizedCipher == null || plaintextUtf8 == null) throw new VaultException("AUTH_REQUIRED");
        final String canonical;
        try { canonical = ServerUrl.normalize(normalizedBaseUrl); }
        catch (IllegalArgumentException e) { throw new VaultException("INVALID_SERVER_URL"); }
        byte[] ciphertext = null;
        try {
            ciphertext = authorizedCipher.doFinal(plaintextUtf8);
            byte[] iv = authorizedCipher.getIV();
            if (iv == null || iv.length != GCM_IV_BYTES || ciphertext == null || ciphertext.length < GCM_TAG_BYTES) {
                throw new VaultException("CIPHER_FAILED");
            }
            String ct64 = Base64.encodeToString(ciphertext, Base64.NO_WRAP);
            String iv64 = Base64.encodeToString(iv, Base64.NO_WRAP);
            // A failed (or throwing) commit explicitly rolls back the previous URL/ciphertext/IV
            // so a half-written new origin cannot be mistaken for the saved configuration.
            commitConfig(canonical, ct64, iv64);
        } catch (GeneralSecurityException | RuntimeException e) {
            // Keystore may surface an auth error from doFinal even though the checked subtype is
            // not part of Cipher.doFinal's Java signature.
            if (e instanceof UserNotAuthenticatedException) throw new VaultException("AUTH_REQUIRED");
            if (e instanceof KeyPermanentlyInvalidatedException) throw new VaultException("KEY_INVALIDATED");
            throw new VaultException("CIPHER_FAILED");
        } finally {
            if (ciphertext != null) Arrays.fill(ciphertext, (byte) 0);
        }
    }

    /**
     * Loads stored ciphertext and initializes a GCM decrypting cipher. No plaintext exists yet;
     * wrap {@link PendingDecryption#cipher()} in a CryptoObject and call
     * {@link #completeDecryption} with the cipher returned after successful user authentication.
     */
    synchronized PendingDecryption beginDecryption() throws VaultException {
        String ct64 = prefs.getString(PREF_CIPHER, null);
        String iv64 = prefs.getString(PREF_IV, null);
        if (ct64 == null || iv64 == null || ct64.isEmpty() || iv64.isEmpty()) throw new VaultException("NO_SECRET");
        byte[] ciphertext = null;
        byte[] iv = null;
        try {
            ciphertext = Base64.decode(ct64, Base64.NO_WRAP);
            iv = Base64.decode(iv64, Base64.NO_WRAP);
            if (iv.length != GCM_IV_BYTES || ciphertext.length < GCM_TAG_BYTES) throw new VaultException("CIPHERTEXT_CORRUPT");
            KeyStore ks = KeyStore.getInstance(ANDROID_KEYSTORE);
            ks.load(null);
            java.security.Key key = ks.getKey(KEY_ALIAS, null);
            if (!(key instanceof SecretKey)) throw new VaultException("KEY_MISSING");
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, (SecretKey) key, new GCMParameterSpec(GCM_TAG_BITS, iv));
            PendingDecryption pending = new PendingDecryption(cipher, ciphertext);
            ciphertext = null;
            return pending;
        } catch (UserNotAuthenticatedException e) {
            throw new VaultException("AUTH_REQUIRED");
        } catch (KeyPermanentlyInvalidatedException e) {
            throw new VaultException("KEY_INVALIDATED");
        } catch (GeneralSecurityException | IOException e) {
            throw new VaultException("KEYSTORE_UNAVAILABLE");
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw new VaultException("CIPHERTEXT_CORRUPT");
        } catch (RuntimeException e) {
            throw new VaultException("KEYSTORE_UNAVAILABLE");
        } finally {
            if (ciphertext != null) Arrays.fill(ciphertext, (byte) 0);
            if (iv != null) Arrays.fill(iv, (byte) 0);
        }
    }

    /**
     * Decrypts once with the cipher returned by BiometricPrompt after successful authentication.
     * Returns a newly allocated UTF-8 secret; the caller must wipe it after its last use.
     */
    synchronized byte[] completeDecryption(PendingDecryption pending, Cipher authorizedCipher) throws VaultException {
        if (pending == null || authorizedCipher == null || authorizedCipher != pending.cipher) {
            throw new VaultException("AUTH_REQUIRED");
        }
        byte[] ciphertext = null;
        try {
            ciphertext = pending.takeCiphertext();
            return authorizedCipher.doFinal(ciphertext);
        } catch (AEADBadTagException e) {
            throw new VaultException("CIPHERTEXT_CORRUPT");
        } catch (GeneralSecurityException e) {
            // Keystore auth failures can arrive as runtime-thrown checked subclasses of
            // InvalidKeyException; classify them explicitly rather than as generic corruption.
            if (e instanceof UserNotAuthenticatedException) throw new VaultException("AUTH_REQUIRED");
            if (e instanceof KeyPermanentlyInvalidatedException) throw new VaultException("KEY_INVALIDATED");
            throw new VaultException("KEYSTORE_UNAVAILABLE");
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw new VaultException("CIPHERTEXT_CORRUPT");
        } catch (RuntimeException e) {
            throw new VaultException("KEYSTORE_UNAVAILABLE");
        } finally {
            if (ciphertext != null) Arrays.fill(ciphertext, (byte) 0);
        }
    }

    /**
     * Removes ciphertext and IV and deletes the app's Keystore aliases. Returns true only when the
     * preference commit succeeded and every remaining alias was confirmed gone, so the UI can ask
     * the user to retry instead of claiming a partially failed clear succeeded.
     */
    synchronized boolean clearSecret() {
        boolean prefsCleared = prefs.edit().remove(PREF_CIPHER).remove(PREF_IV).commit();
        boolean keysCleared = true;
        try {
            KeyStore ks = KeyStore.getInstance(ANDROID_KEYSTORE);
            ks.load(null);
            for (String alias : new String[]{KEY_ALIAS, LEGACY_KEY_ALIAS}) {
                if (ks.containsAlias(alias)) ks.deleteEntry(alias);
                if (ks.containsAlias(alias)) keysCleared = false;
            }
        } catch (GeneralSecurityException | IOException | RuntimeException e) {
            keysCleared = false;
        }
        return prefsCleared && keysCleared;
    }

    private SecretKey getOrCreateKey() throws GeneralSecurityException, IOException {
        KeyStore ks = KeyStore.getInstance(ANDROID_KEYSTORE);
        ks.load(null);
        java.security.Key existing = ks.getKey(KEY_ALIAS, null);
        if (existing instanceof SecretKey) return (SecretKey) existing;
        if (existing != null) throw new KeyStoreException("unexpected non-secret key at vault alias");
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE);
        KeyGenParameterSpec spec = new KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .setUserAuthenticationRequired(true)
                .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG | KeyProperties.AUTH_DEVICE_CREDENTIAL)
                .setInvalidatedByBiometricEnrollment(true)
                .setUnlockedDeviceRequired(true)
                .build();
        generator.init(spec);
        return generator.generateKey();
    }

    /** Encodes a validated secret as strict UTF-8 for transport and for encryption. */
    static byte[] utf8ForTransport(char[] value) {
        if (value == null) throw new IllegalArgumentException("访问秘密不能为空");
        try {
            ByteBuffer buffer = StandardCharsets.UTF_8.newEncoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .encode(CharBuffer.wrap(value));
            byte[] out = new byte[buffer.remaining()];
            buffer.get(out);
            if (buffer.hasArray()) Arrays.fill(buffer.array(), (byte) 0);
            return out;
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException("访问秘密包含无效的 Unicode 字符");
        }
    }
}
