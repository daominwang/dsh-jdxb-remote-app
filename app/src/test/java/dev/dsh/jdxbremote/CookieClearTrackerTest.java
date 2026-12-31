package dev.dsh.jdxbremote;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class CookieClearTrackerTest {
    @Test public void failureOrTimeoutRequiresRetryAndIgnoresStaleSuccess() {
        CookieClearTracker tracker = new CookieClearTracker();
        int first = tracker.begin(CookieClearTracker.Purpose.LOGOUT);
        assertTrue(first > 0);
        assertTrue(tracker.isInFlight());
        assertEquals("no concurrent request id", 0, tracker.begin(CookieClearTracker.Purpose.CLEAR_SECRET));

        // Covers removed=false, a thrown CookieManager exception, or the Activity timeout.
        assertEquals(CookieClearTracker.Result.FAILED, tracker.complete(first, false));
        assertFalse(tracker.isInFlight());
        assertTrue(tracker.needsRetry());
        assertEquals(CookieClearTracker.Purpose.LOGOUT, tracker.lastPurpose());

        int retry = tracker.begin(CookieClearTracker.Purpose.LOGOUT);
        assertTrue(retry > 0);
        assertNotEquals(first, retry);
        assertTrue(tracker.isInFlight());
        assertEquals("timed-out callback is stale", CookieClearTracker.Result.STALE, tracker.complete(first, true));
        assertTrue("stale callback cannot clear in-flight retry", tracker.isInFlight());
        assertTrue(tracker.needsRetry());

        assertEquals(CookieClearTracker.Result.SUCCESS, tracker.complete(retry, true));
        assertFalse(tracker.isInFlight());
        assertFalse(tracker.needsRetry());
        assertEquals("duplicate callback is stale", CookieClearTracker.Result.STALE, tracker.complete(retry, false));
        assertFalse("stale failure cannot resurrect retry", tracker.needsRetry());
    }

    @Test public void missingRemovalStaysRetryableEvenAfterSecretWasCleared() {
        CookieClearTracker tracker = new CookieClearTracker();
        int request = tracker.begin(CookieClearTracker.Purpose.CLEAR_SECRET);
        assertFalse(tracker.needsRetry());
        assertEquals(CookieClearTracker.Result.FAILED, tracker.complete(request, false));
        assertTrue(tracker.needsRetry());
        assertEquals(CookieClearTracker.Purpose.CLEAR_SECRET, tracker.lastPurpose());

        int retry = tracker.begin(CookieClearTracker.Purpose.CLEAR_SECRET);
        assertTrue(retry > 0);
        assertEquals(CookieClearTracker.Result.STALE, tracker.complete(0, true));
        assertEquals(CookieClearTracker.Result.STALE, tracker.complete(retry + 99, true));
        assertEquals(CookieClearTracker.Result.SUCCESS, tracker.complete(retry, true));
        assertFalse(tracker.needsRetry());
    }

    @Test public void restoredPendingRetryBlocksAutoLoginPathUntilConfirmedClear() {
        CookieClearTracker tracker = new CookieClearTracker();
        tracker.restoreRetry(CookieClearTracker.Purpose.ORIGIN_CHANGE);
        assertTrue(tracker.needsRetry());
        assertEquals(CookieClearTracker.Purpose.ORIGIN_CHANGE, tracker.lastPurpose());
        assertFalse(tracker.isInFlight());

        int request = tracker.begin(CookieClearTracker.Purpose.ORIGIN_CHANGE);
        assertTrue(request > 0);
        assertEquals(CookieClearTracker.Result.FAILED, tracker.complete(request, false));
        assertTrue(tracker.needsRetry());

        int retry = tracker.begin(CookieClearTracker.Purpose.ORIGIN_CHANGE);
        assertTrue(retry > 0);
        assertEquals(CookieClearTracker.Result.SUCCESS, tracker.complete(retry, true));
        assertFalse(tracker.needsRetry());
    }

    @Test public void originChangeSharesTheSameConfirmedClearProtocol() {
        CookieClearTracker tracker = new CookieClearTracker();
        int request = tracker.begin(CookieClearTracker.Purpose.ORIGIN_CHANGE);
        assertTrue(request > 0);
        assertTrue(tracker.isInFlight());
        assertEquals("only one cookie clear at a time", 0, tracker.begin(CookieClearTracker.Purpose.LOGOUT));
        assertEquals(CookieClearTracker.Result.FAILED, tracker.complete(request, false));
        assertTrue(tracker.needsRetry());
        assertEquals(CookieClearTracker.Purpose.ORIGIN_CHANGE, tracker.lastPurpose());
        int retry = tracker.begin(CookieClearTracker.Purpose.ORIGIN_CHANGE);
        assertTrue(retry > 0);
        assertNotEquals(request, retry);
        assertEquals("timed-out or duplicate callback is stale", CookieClearTracker.Result.STALE, tracker.complete(request, true));
        assertTrue(tracker.isInFlight());
        assertEquals(CookieClearTracker.Result.SUCCESS, tracker.complete(retry, true));
        assertFalse(tracker.isInFlight());
        assertFalse(tracker.needsRetry());
        assertEquals(CookieClearTracker.Result.STALE, tracker.complete(retry, false));
        assertFalse("duplicate failure cannot resurrect retry", tracker.needsRetry());
    }
}
