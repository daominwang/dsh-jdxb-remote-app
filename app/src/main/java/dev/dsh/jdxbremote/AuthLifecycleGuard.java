package dev.dsh.jdxbremote;

/**
 * Small pure lifecycle/token guard for BiometricPrompt attempts.
 *
 * <p>A prompt gets a monotonically increasing attempt id while the activity is in the foreground.
 * Leaving the foreground invalidates the active id without reusing it, so a late success or error
 * callback from a prompt that was interrupted by Home/lock/incoming call is ignored. The Activity
 * must call {@link #enterForeground()} in onResume and {@link #leaveForeground()} in onStop, and
 * must not decrypt, save or log in unless {@link #acceptSuccess(int)} returned true.</p>
 */
final class AuthLifecycleGuard {
    private int nextAttempt = 0;
    private int activeAttempt = 0;
    private boolean foreground = false;

    void enterForeground() {
        foreground = true;
    }

    /** Invalidates any active prompt attempt; returns true if a prompt was interrupted. */
    boolean leaveForeground() {
        foreground = false;
        boolean interrupted = activeAttempt != 0;
        activeAttempt = 0;
        return interrupted;
    }

    boolean isForeground() { return foreground; }

    boolean isPromptActive() { return activeAttempt != 0; }

    boolean isActiveAttempt(int attempt) {
        return attempt != 0 && attempt == activeAttempt;
    }

    /** Returns the new attempt id, or 0 when backgrounded or another prompt is already active. */
    int beginPrompt() {
        if (!foreground || activeAttempt != 0) return 0;
        nextAttempt++;
        if (nextAttempt == 0) nextAttempt = 1;
        activeAttempt = nextAttempt;
        return activeAttempt;
    }

    /**
     * Invalidates any in-progress prompt while staying in the foreground (used when a confirmed
     * origin change starts). Late success/error callbacks for the old attempt are ignored.
     */
    void invalidateActiveAttempt() {
        activeAttempt = 0;
    }

    /**
     * Consumes the single success callback for the current foreground attempt. Returns false for
     * stale, duplicated, unknown or backgrounded attempts; callers must do nothing on false.
     */
    boolean acceptSuccess(int attempt) {
        if (attempt == 0 || attempt != activeAttempt || !foreground) return false;
        activeAttempt = 0;
        return true;
    }

    /** Consumes a cancellation/error callback only if it belongs to the current attempt. */
    boolean acceptError(int attempt) {
        if (attempt == 0 || attempt != activeAttempt) return false;
        activeAttempt = 0;
        return true;
    }
}
