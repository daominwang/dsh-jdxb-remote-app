package dev.dsh.jdxbremote;

/**
 * Rollback-aware writer for the three vault configuration keys. SharedPreferences has no
 * multi-key transaction: each commit writes the in-memory map before persisting, and a false
 * or throwing commit can therefore leave the new values visible in memory. This helper takes a
 * snapshot, attempts the new triple, and on any false return or RuntimeException explicitly
 * commits the old triple back. The outcome distinguishes a confirmed rollback from an
 * unconfirmed one so callers never report success or guaranteed preservation when rollback
 * itself failed. A process crash between the two commits cannot be rolled back in-process;
 * plaintext secrets never pass through this helper (only ciphertext/IV/server URL).
 */
final class ConfigCommitGuard {
    interface Store {
        String read(String key);
        boolean commit(String server, String cipher, String iv);
    }

    enum Outcome { COMMITTED, FAILED_ROLLED_BACK, FAILED_ROLLBACK_UNCONFIRMED, SNAPSHOT_FAILED }

    static final String KEY_SERVER = "server_url";
    static final String KEY_CIPHER = "secret_ciphertext_b64";
    static final String KEY_IV = "secret_iv_b64";

    private ConfigCommitGuard() {}

    static Outcome commitOrRollback(Store store, String server, String cipher, String iv) {
        if (store == null) return Outcome.SNAPSHOT_FAILED;
        final String oldServer;
        final String oldCipher;
        final String oldIv;
        try {
            oldServer = store.read(KEY_SERVER);
            oldCipher = store.read(KEY_CIPHER);
            oldIv = store.read(KEY_IV);
        } catch (RuntimeException e) {
            // No reliable snapshot: do not attempt a write that could not be rolled back.
            return Outcome.SNAPSHOT_FAILED;
        }
        boolean committed;
        try {
            committed = store.commit(server, cipher, iv);
        } catch (RuntimeException e) {
            committed = false;
        }
        if (committed) return Outcome.COMMITTED;
        boolean rolledBack;
        try {
            rolledBack = store.commit(oldServer, oldCipher, oldIv);
        } catch (RuntimeException e) {
            rolledBack = false;
        }
        return rolledBack ? Outcome.FAILED_ROLLED_BACK : Outcome.FAILED_ROLLBACK_UNCONFIRMED;
    }
}
