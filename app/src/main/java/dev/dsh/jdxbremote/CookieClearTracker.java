package dev.dsh.jdxbremote;

/**
 * Pure state for asynchronous CookieManager.removeAllCookies calls. A clear is outstanding until
 * the matching callback (or timeout) confirms both removal and persistence; failures stay
 * retryable, and stale/duplicate callbacks can never overwrite a newer result.
 */
final class CookieClearTracker {
    /** ORIGIN_CHANGE confirms the old WebView cookie jar is empty before switching server origin. */
    enum Purpose { LOGOUT, CLEAR_SECRET, ORIGIN_CHANGE }
    enum Result { STALE, SUCCESS, FAILED }

    private int nextRequestId = 0;
    private int inFlightId = 0;
    private Purpose inFlightPurpose = null;
    private Purpose lastPurpose = null;
    private boolean retryRequired = false;

    /** Starts one clear, or returns 0 if another clear is already in flight. */
    int begin(Purpose purpose) {
        if (purpose == null) throw new IllegalArgumentException("purpose");
        if (inFlightId != 0) return 0;
        nextRequestId++;
        if (nextRequestId == 0) nextRequestId = 1;
        inFlightId = nextRequestId;
        inFlightPurpose = purpose;
        return inFlightId;
    }

    /**
     * Confirms a callback/timeout. cookieRemovedAndFlushed must be true only after the callback
     * reported Boolean.TRUE and flush() completed without throwing. Returns STALE for unknown,
     * timed-out, or already-completed requests without touching state.
     */
    Result complete(int requestId, boolean cookieRemovedAndFlushed) {
        if (requestId == 0 || requestId != inFlightId) return Result.STALE;
        lastPurpose = inFlightPurpose;
        inFlightId = 0;
        inFlightPurpose = null;
        retryRequired = !cookieRemovedAndFlushed;
        return cookieRemovedAndFlushed ? Result.SUCCESS : Result.FAILED;
    }

    /**
     * Restores an unconfirmed clear from persistent safety state after process recreation.
     * The next completed clear (success or failure) replaces this retry state as usual.
     */
    void restoreRetry(Purpose purpose) {
        if (purpose == null) throw new IllegalArgumentException("purpose");
        if (inFlightId != 0) throw new IllegalStateException("clear already in flight");
        lastPurpose = purpose;
        retryRequired = true;
    }

    boolean isInFlight() { return inFlightId != 0; }

    /** True until a clear of cookies is actually confirmed successful. */
    boolean needsRetry() { return retryRequired; }

    /** Purpose of the most recently completed (callback or timeout) request. */
    Purpose lastPurpose() { return lastPurpose; }
}
