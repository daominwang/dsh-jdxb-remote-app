package dev.dsh.jdxbremote;

import java.util.Locale;

/**
 * Pure state machine coordinating a change of the saved server origin (host and/or port).
 *
 * <p>The active origin never changes until the complete safety sequence succeeds:</p>
 * <ol>
 *   <li>submitting any canonical origin different from the active one only enters
 *       AWAITING_CONFIRMATION; cancelling restores IDLE without changing the active origin;</li>
 *   <li>confirmation enters CLEARING and issues an operation id; a failed/unconfirmed cookie
 *       clear moves to CLEAR_FAILED where only an explicit safe retry (new operation id) may
 *       continue, and stale callbacks are ignored;</li>
 *   <li>a confirmed clear enters AWAITING_AUTH: only a fresh authorization for the pending
 *       target may begin a COMMITTING save with a one-use commit token;</li>
 *   <li>a failed save returns to AWAITING_AUTH with the old origin still active; only a
 *       successful save commits the pending origin and returns to IDLE.</li>
 * </ol>
 *
 * <p>No Android types are referenced so failure and race ordering are covered by JVM tests.</p>
 */
final class OriginSwitchCoordinator {
    enum State { IDLE, AWAITING_CONFIRMATION, CLEARING, AWAITING_AUTH, COMMITTING, CLEAR_FAILED }
    enum BeginResult { SAME_ORIGIN, CONFIRMATION_REQUIRED, BUSY }
    enum ClearResult { STALE, CLEARED, FAILED }

    private String active;
    private State state = State.IDLE;
    private String pendingOrigin = null;
    private long nextOperation = 0L;
    private long clearOperation = 0L;
    private long nextCommit = 0L;
    private long commitToken = 0L;

    OriginSwitchCoordinator(String activeOrigin) {
        this.active = ServerUrl.normalize(activeOrigin);
    }

    /** Canonical origin that is currently saved/effective. */
    String activeOrigin() { return active; }

    State state() { return state; }

    /** Confirmed or still-pending target; null when IDLE. */
    String pendingOrigin() { return pendingOrigin; }

    long clearOperation() { return clearOperation; }

    boolean isBusy() { return state != State.IDLE; }

    /**
     * Registers a submitted canonical origin. A canonical equivalent of the active origin
     * returns SAME_ORIGIN and leaves state untouched (existing unlock/save behaviour). Any
     * different host, port or both requires explicit confirmation before anything is saved or
     * any access secret is sent. A second submission while busy is rejected.
     */
    BeginResult begin(String submittedOrigin) {
        String canonical = ServerUrl.normalize(submittedOrigin);
        if (state != State.IDLE) return BeginResult.BUSY;
        if (canonical.equals(active)) return BeginResult.SAME_ORIGIN;
        pendingOrigin = canonical;
        clearOperation = 0L;
        commitToken = 0L;
        state = State.AWAITING_CONFIRMATION;
        return BeginResult.CONFIRMATION_REQUIRED;
    }

    /** Cancelling confirmation changes nothing: active origin stays and pending target is dropped. */
    boolean cancelConfirmation() {
        if (state != State.AWAITING_CONFIRMATION) return false;
        pendingOrigin = null;
        clearOperation = 0L;
        commitToken = 0L;
        state = State.IDLE;
        return true;
    }

    /** Positive confirmation starts the old-session clear and returns its non-zero operation id. */
    long confirm() {
        if (state != State.AWAITING_CONFIRMATION || pendingOrigin == null) return 0L;
        clearOperation = nextNonZero(++nextOperation);
        state = State.CLEARING;
        return clearOperation;
    }

    /** Explicit retry after a failed cookie clear; issues a fresh operation id for stale detection. */
    long retryClear() {
        if (state != State.CLEAR_FAILED || pendingOrigin == null) return 0L;
        clearOperation = nextNonZero(++nextOperation);
        state = State.CLEARING;
        return clearOperation;
    }

    /** Result of the asynchronous clear; only the current CLEARING operation may complete it. */
    ClearResult onClearResult(long operation, boolean confirmed) {
        if (state != State.CLEARING || operation == 0L || operation != clearOperation) return ClearResult.STALE;
        if (confirmed) {
            state = State.AWAITING_AUTH;
            return ClearResult.CLEARED;
        }
        state = State.CLEAR_FAILED;
        return ClearResult.FAILED;
    }

    /** True only while the old session is confirmed cleared and the fresh prompt targets this origin. */
    boolean isAwaitingAuthFor(String canonicalTarget) {
        return state == State.AWAITING_AUTH && pendingOrigin != null && pendingOrigin.equals(canonicalTarget);
    }

    /**
     * Called only after this attempt's BiometricPrompt CryptoObject authorization succeeded and
     * the target was freshly validated. Returns a one-use non-zero commit token, or 0 for any
     * stale/mismatched/not-yet-cleared request. The old active origin remains in force until
     * {@link #commitSucceeded(long)}.
     */
    long beginCommit(String targetOrigin) {
        if (state != State.AWAITING_AUTH || pendingOrigin == null) return 0L;
        final String canonical;
        try { canonical = ServerUrl.normalize(targetOrigin); }
        catch (IllegalArgumentException e) { return 0L; }
        if (!pendingOrigin.equals(canonical)) return 0L;
        commitToken = nextNonZero(++nextCommit);
        state = State.COMMITTING;
        return commitToken;
    }

    /** Save failure: the old origin stays active and a fresh authorization is required again. */
    void commitFailed(long token) {
        if (state != State.COMMITTING || token == 0L || token != commitToken) return;
        commitToken = 0L;
        state = State.AWAITING_AUTH;
    }

    /** Save success: only now does the active origin become the confirmed pending origin. */
    boolean commitSucceeded(long token) {
        if (state != State.COMMITTING || token == 0L || token != commitToken || pendingOrigin == null) return false;
        active = pendingOrigin;
        pendingOrigin = null;
        commitToken = 0L;
        clearOperation = 0L;
        state = State.IDLE;
        return true;
    }

    /** Drops an uncommitted switch (for example auth cancelled or user chose another action). */
    boolean abandon() {
        if (state == State.CLEARING || state == State.COMMITTING) return false;
        pendingOrigin = null;
        clearOperation = 0L;
        commitToken = 0L;
        state = State.IDLE;
        return true;
    }

    private static long nextNonZero(long value) {
        return value == 0L ? 1L : value;
    }

    /**
     * Formats the confirmation template with the canonical old origin (%1$s) and final
     * canonical target origin (%2$s). The production template lives in strings.xml.
     */
    static String confirmationMessage(String template, String currentOrigin, String targetOrigin) {
        if (template == null) throw new IllegalArgumentException("template");
        String current = ServerUrl.normalize(currentOrigin);
        String target = ServerUrl.normalize(targetOrigin);
        return String.format(Locale.ROOT, template, current, target);
    }
}
