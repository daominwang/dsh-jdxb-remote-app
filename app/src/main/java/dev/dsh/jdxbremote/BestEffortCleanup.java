package dev.dsh.jdxbremote;

/**
 * Runs Android WebView cache/history/form and WebStorage cleanup calls while keeping their
 * best-effort outcome observable. Android exposes no per-item completion receipt for these
 * APIs; a normal return only means the request did not throw. Each step is isolated so one
 * thrown RuntimeException neither hides the remaining requests nor gets mistaken for the
 * CookieManager result (which has its own callback + flush confirmation).
 */
final class BestEffortCleanup {
    enum Step { WEB_STORAGE, WEB_CACHE, HISTORY, FORM_DATA }

    private int attempted = 0;
    private int failed = 0;
    private Step lastFailedStep = null;

    void reset() {
        attempted = 0;
        failed = 0;
        lastFailedStep = null;
    }

    /** Requests one best-effort cleanup; a RuntimeException is recorded, never rethrown. */
    void attempt(Step step, Runnable action) {
        if (step == null || action == null) throw new IllegalArgumentException("step/action");
        attempted++;
        try {
            action.run();
        } catch (RuntimeException e) {
            failed++;
            lastFailedStep = step;
        }
    }

    int attemptedCount() { return attempted; }

    int failureCount() { return failed; }

    boolean hadFailure() { return failed > 0; }

    Step lastFailedStep() { return lastFailedStep; }
}
