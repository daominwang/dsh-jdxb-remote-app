package dev.dsh.jdxbremote;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

/**
 * Couples the pure orchestration components exactly along the changed-origin path so
 * regressions between their contracts are caught without a device. This is not an Android
 * instrumentation test of MainActivity's UI callbacks; that remains documented residual risk.
 */
public class OriginSwitchFlowTest {
    private static final String OLD_ORIGIN = "http://100.64.1.2:18443";
    private static final String NEW_ORIGIN = "http://100.64.1.2:18614";

    private static final class MemoryStore implements ConfigCommitGuard.Store {
        final Map<String, String> data = new HashMap<>();
        final List<Boolean> results = new ArrayList<>();
        int calls = 0;

        MemoryStore() {
            data.put(ConfigCommitGuard.KEY_SERVER, OLD_ORIGIN);
            data.put(ConfigCommitGuard.KEY_CIPHER, "old-dummy-ciphertext");
            data.put(ConfigCommitGuard.KEY_IV, "old-dummy-iv");
        }

        @Override public String read(String key) { return data.get(key); }

        @Override public boolean commit(String server, String cipher, String iv) {
            calls++;
            put(ConfigCommitGuard.KEY_SERVER, server);
            put(ConfigCommitGuard.KEY_CIPHER, cipher);
            put(ConfigCommitGuard.KEY_IV, iv);
            int index = calls - 1;
            return index < results.size() && results.get(index);
        }

        private void put(String key, String value) {
            if (value == null) data.remove(key); else data.put(key, value);
        }
    }

    @Test public void canceledConfirmationKeepsOldAuthorizationButConfirmedSwitchNeedsEverythingFresh() {
        AuthLifecycleGuard auth = new AuthLifecycleGuard();
        auth.enterForeground();
        int oldAddressPrompt = auth.beginPrompt();
        assertTrue(oldAddressPrompt > 0);
        OriginSwitchCoordinator coordinator = new OriginSwitchCoordinator(OLD_ORIGIN);

        // Cancel: no invalidation, no cookie clear, old origin and prompt remain untouched.
        assertEquals(OriginSwitchCoordinator.BeginResult.CONFIRMATION_REQUIRED, coordinator.begin(NEW_ORIGIN));
        assertTrue(coordinator.cancelConfirmation());
        assertEquals(OLD_ORIGIN, coordinator.activeOrigin());
        assertTrue(auth.isActiveAttempt(oldAddressPrompt));
        assertEquals(OriginSwitchCoordinator.State.IDLE, coordinator.state());

        // Confirm: old authentication attempt is invalidated before any cookie work.
        assertEquals(OriginSwitchCoordinator.BeginResult.CONFIRMATION_REQUIRED, coordinator.begin(NEW_ORIGIN));
        long clearOp = coordinator.confirm();
        assertTrue(clearOp > 0);
        auth.invalidateActiveAttempt();
        assertFalse("late old-address authorization must be ignored", auth.acceptSuccess(oldAddressPrompt));

        CookieClearTracker cookies = new CookieClearTracker();
        int failedRequest = cookies.begin(CookieClearTracker.Purpose.ORIGIN_CHANGE);
        assertTrue(failedRequest > 0);
        assertEquals("cannot commit before cookie clear completes", 0L, coordinator.beginCommit(NEW_ORIGIN));
        assertEquals(CookieClearTracker.Result.FAILED, cookies.complete(failedRequest, false));
        assertEquals(OriginSwitchCoordinator.ClearResult.FAILED, coordinator.onClearResult(clearOp, false));
        assertEquals(OriginSwitchCoordinator.State.CLEAR_FAILED, coordinator.state());
        assertEquals("failed clear cannot commit or change active origin", OLD_ORIGIN, coordinator.activeOrigin());
        assertEquals(0L, coordinator.beginCommit(NEW_ORIGIN));

        // Explicit retry issues new ids for both tracker and coordinator; stale callbacks die.
        int retryRequest = cookies.begin(CookieClearTracker.Purpose.ORIGIN_CHANGE);
        long retryOp = coordinator.retryClear();
        assertTrue(retryRequest > 0 && retryOp > 0 && retryOp != clearOp);
        assertEquals(CookieClearTracker.Result.STALE, cookies.complete(failedRequest, true));
        assertEquals(OriginSwitchCoordinator.ClearResult.STALE, coordinator.onClearResult(clearOp, true));
        assertEquals(CookieClearTracker.Result.SUCCESS, cookies.complete(retryRequest, true));
        assertEquals(OriginSwitchCoordinator.ClearResult.CLEARED, coordinator.onClearResult(retryOp, true));
        assertEquals(OriginSwitchCoordinator.State.AWAITING_AUTH, coordinator.state());

        // Fresh authorization for this pending target only; old attempt still unusable.
        int freshPrompt = auth.beginPrompt();
        assertTrue(freshPrompt > 0);
        assertNotEquals(oldAddressPrompt, freshPrompt);
        assertFalse(auth.acceptSuccess(oldAddressPrompt));
        assertTrue(auth.acceptSuccess(freshPrompt));
        long firstCommit = coordinator.beginCommit(NEW_ORIGIN);
        assertTrue(firstCommit > 0);

        // Vault commit fails -> rollback old config, coordinator keeps old active and needs fresh auth.
        MemoryStore store = new MemoryStore();
        store.results.add(false);
        store.results.add(true);
        assertEquals(ConfigCommitGuard.Outcome.FAILED_ROLLED_BACK,
                ConfigCommitGuard.commitOrRollback(store, NEW_ORIGIN, "new-dummy-ciphertext", "new-dummy-iv"));
        coordinator.commitFailed(firstCommit);
        assertEquals(OriginSwitchCoordinator.State.AWAITING_AUTH, coordinator.state());
        assertEquals(OLD_ORIGIN, coordinator.activeOrigin());
        assertEquals(OLD_ORIGIN, store.data.get(ConfigCommitGuard.KEY_SERVER));
        assertEquals("old dummy ciphertext restored", "old-dummy-ciphertext", store.data.get(ConfigCommitGuard.KEY_CIPHER));

        // Save retry requires another fresh prompt and new token, then commits only after success.
        int retryPrompt = auth.beginPrompt();
        assertTrue(retryPrompt > 0 && retryPrompt != freshPrompt);
        assertTrue(auth.acceptSuccess(retryPrompt));
        long secondCommit = coordinator.beginCommit(NEW_ORIGIN);
        assertTrue(secondCommit > 0 && secondCommit != firstCommit);
        assertFalse("first token cannot be replayed", coordinator.commitSucceeded(firstCommit));
        store.calls = 0;
        store.results.clear();
        store.results.add(true);
        assertEquals(ConfigCommitGuard.Outcome.COMMITTED,
                ConfigCommitGuard.commitOrRollback(store, NEW_ORIGIN, "new-dummy-ciphertext", "new-dummy-iv"));
        assertTrue(coordinator.commitSucceeded(secondCommit));
        assertEquals(NEW_ORIGIN, coordinator.activeOrigin());
        assertEquals(NEW_ORIGIN, store.data.get(ConfigCommitGuard.KEY_SERVER));
        assertEquals(OriginSwitchCoordinator.State.IDLE, coordinator.state());
        assertFalse(cookies.isInFlight());
        assertFalse(cookies.needsRetry());
    }
}
