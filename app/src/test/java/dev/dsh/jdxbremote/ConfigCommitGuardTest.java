package dev.dsh.jdxbremote;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

public class ConfigCommitGuardTest {
    private static final String OLD_SERVER = "http://100.64.1.2:18443";
    private static final String OLD_CIPHER = "dummy-old-ciphertext";
    private static final String OLD_IV = "dummy-old-iv";
    private static final String NEW_SERVER = "http://100.64.1.2:18614";
    private static final String NEW_CIPHER = "dummy-new-ciphertext";
    private static final String NEW_IV = "dummy-new-iv";

    /** Simulates SharedPreferences applying memory before an eventual false/throwing commit. */
    private static final class FakeStore implements ConfigCommitGuard.Store {
        final Map<String, String> data = new HashMap<>();
        final List<String> writes = new ArrayList<>();
        final List<Boolean> results = new ArrayList<>();
        final List<Boolean> throwsOnCall = new ArrayList<>();
        boolean readThrows = false;

        FakeStore() {
            data.put(ConfigCommitGuard.KEY_SERVER, OLD_SERVER);
            data.put(ConfigCommitGuard.KEY_CIPHER, OLD_CIPHER);
            data.put(ConfigCommitGuard.KEY_IV, OLD_IV);
        }

        FakeStore plan(boolean[] resultPlan, boolean[] throwPlan) {
            for (boolean r : resultPlan) results.add(r);
            for (boolean t : throwPlan) throwsOnCall.add(t);
            return this;
        }

        @Override public String read(String key) {
            if (readThrows) throw new IllegalStateException("read failed (test)");
            return data.get(key);
        }

        @Override public boolean commit(String server, String cipher, String iv) {
            int call = writes.size();
            writes.add(String.valueOf(server) + "|" + String.valueOf(cipher) + "|" + String.valueOf(iv));
            if (call < throwsOnCall.size() && throwsOnCall.get(call)) {
                throw new IllegalStateException("commit threw (test)");
            }
            putOrRemove(ConfigCommitGuard.KEY_SERVER, server);
            putOrRemove(ConfigCommitGuard.KEY_CIPHER, cipher);
            putOrRemove(ConfigCommitGuard.KEY_IV, iv);
            return call < results.size() && results.get(call);
        }

        private void putOrRemove(String key, String value) {
            if (value == null) data.remove(key); else data.put(key, value);
        }

        boolean hasOldConfig() {
            return OLD_SERVER.equals(data.get(ConfigCommitGuard.KEY_SERVER))
                    && OLD_CIPHER.equals(data.get(ConfigCommitGuard.KEY_CIPHER))
                    && OLD_IV.equals(data.get(ConfigCommitGuard.KEY_IV));
        }

        boolean hasNewConfig() {
            return NEW_SERVER.equals(data.get(ConfigCommitGuard.KEY_SERVER))
                    && NEW_CIPHER.equals(data.get(ConfigCommitGuard.KEY_CIPHER))
                    && NEW_IV.equals(data.get(ConfigCommitGuard.KEY_IV));
        }
    }

    @Test public void successfulCommitNeedsNoRollback() {
        FakeStore store = new FakeStore().plan(new boolean[]{true}, new boolean[]{false});
        assertEquals(ConfigCommitGuard.Outcome.COMMITTED,
                ConfigCommitGuard.commitOrRollback(store, NEW_SERVER, NEW_CIPHER, NEW_IV));
        assertEquals(1, store.writes.size());
        assertTrue(store.hasNewConfig());
    }

    @Test public void falseCommitExplicitlyRollsBackOldTriple() {
        FakeStore store = new FakeStore().plan(new boolean[]{false, true}, new boolean[]{false, false});
        assertEquals(ConfigCommitGuard.Outcome.FAILED_ROLLED_BACK,
                ConfigCommitGuard.commitOrRollback(store, NEW_SERVER, NEW_CIPHER, NEW_IV));
        assertEquals(2, store.writes.size());
        assertTrue("first call wrote new values", store.writes.get(0).startsWith(NEW_SERVER));
        assertEquals("rollback restores the complete old triple",
                OLD_SERVER + "|" + OLD_CIPHER + "|" + OLD_IV, store.writes.get(1));
        assertTrue(store.hasOldConfig());
    }

    @Test public void throwingCommitIsCaughtAndAlsoTriggersRollback() {
        FakeStore store = new FakeStore().plan(new boolean[]{false, true}, new boolean[]{true, false});
        assertEquals(ConfigCommitGuard.Outcome.FAILED_ROLLED_BACK,
                ConfigCommitGuard.commitOrRollback(store, NEW_SERVER, NEW_CIPHER, NEW_IV));
        assertEquals(2, store.writes.size());
        assertTrue(store.hasOldConfig());
    }

    @Test public void failedOrThrowingRollbackIsReportedAsUnconfirmedNotSilentlyIgnored() {
        FakeStore falseRollback = new FakeStore().plan(new boolean[]{false, false}, new boolean[]{false, false});
        assertEquals(ConfigCommitGuard.Outcome.FAILED_ROLLBACK_UNCONFIRMED,
                ConfigCommitGuard.commitOrRollback(falseRollback, NEW_SERVER, NEW_CIPHER, NEW_IV));
        assertEquals(2, falseRollback.writes.size());
        assertEquals(OLD_SERVER, falseRollback.data.get(ConfigCommitGuard.KEY_SERVER));
        assertEquals("unconfirmed rollback is not reported as rolled back", ConfigCommitGuard.Outcome.FAILED_ROLLBACK_UNCONFIRMED,
                ConfigCommitGuard.commitOrRollback(falseRollback, NEW_SERVER, NEW_CIPHER, NEW_IV));

        FakeStore throwingRollback = new FakeStore().plan(new boolean[]{false}, new boolean[]{false, true});
        assertEquals(ConfigCommitGuard.Outcome.FAILED_ROLLBACK_UNCONFIRMED,
                ConfigCommitGuard.commitOrRollback(throwingRollback, NEW_SERVER, NEW_CIPHER, NEW_IV));
        assertEquals(2, throwingRollback.writes.size());
        assertTrue("first failed write had already changed memory; unconfirmed rollback leaves uncertainty explicit",
                throwingRollback.hasNewConfig());
    }

    @Test public void snapshotFailureDoesNotAttemptAnyWrite() {
        FakeStore store = new FakeStore();
        store.readThrows = true;
        assertEquals(ConfigCommitGuard.Outcome.SNAPSHOT_FAILED,
                ConfigCommitGuard.commitOrRollback(store, NEW_SERVER, NEW_CIPHER, NEW_IV));
        assertTrue(store.writes.isEmpty());
        assertTrue(store.hasOldConfig());
        assertEquals(ConfigCommitGuard.Outcome.SNAPSHOT_FAILED,
                ConfigCommitGuard.commitOrRollback(null, NEW_SERVER, NEW_CIPHER, NEW_IV));
    }

    @Test public void keysMatchTheExistingVaultStorageContract() {
        assertEquals("server_url", ConfigCommitGuard.KEY_SERVER);
        assertEquals("secret_ciphertext_b64", ConfigCommitGuard.KEY_CIPHER);
        assertEquals("secret_iv_b64", ConfigCommitGuard.KEY_IV);
        // Null previous values represent a first-time save; rollback removes all three keys.
        Map<String, String> empty = new HashMap<>();
        final List<String> writes = new ArrayList<>();
        ConfigCommitGuard.Store firstSave = new ConfigCommitGuard.Store() {
            @Override public String read(String key) { return empty.get(key); }
            @Override public boolean commit(String server, String cipher, String iv) {
                writes.add(String.valueOf(server) + "|" + String.valueOf(cipher) + "|" + String.valueOf(iv));
                if (server == null) empty.remove(ConfigCommitGuard.KEY_SERVER); else empty.put(ConfigCommitGuard.KEY_SERVER, server);
                if (cipher == null) empty.remove(ConfigCommitGuard.KEY_CIPHER); else empty.put(ConfigCommitGuard.KEY_CIPHER, cipher);
                if (iv == null) empty.remove(ConfigCommitGuard.KEY_IV); else empty.put(ConfigCommitGuard.KEY_IV, iv);
                return writes.size() != 1;
            }
        };
        assertEquals(ConfigCommitGuard.Outcome.FAILED_ROLLED_BACK,
                ConfigCommitGuard.commitOrRollback(firstSave, NEW_SERVER, NEW_CIPHER, NEW_IV));
        assertEquals(Arrays.asList(NEW_SERVER + "|" + NEW_CIPHER + "|" + NEW_IV, "null|null|null"), writes);
        assertTrue(empty.isEmpty());
    }
}
