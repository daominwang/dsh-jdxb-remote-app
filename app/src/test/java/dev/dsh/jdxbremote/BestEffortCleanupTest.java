package dev.dsh.jdxbremote;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.Test;

public class BestEffortCleanupTest {
    @Test public void requestsAllFourBestEffortStepsAndReportsNoFailureWhenTheyReturn() {
        BestEffortCleanup cleanup = new BestEffortCleanup();
        List<String> ran = new ArrayList<>();
        cleanup.attempt(BestEffortCleanup.Step.WEB_STORAGE, () -> ran.add("webstorage"));
        cleanup.attempt(BestEffortCleanup.Step.WEB_CACHE, () -> ran.add("cache"));
        cleanup.attempt(BestEffortCleanup.Step.HISTORY, () -> ran.add("history"));
        cleanup.attempt(BestEffortCleanup.Step.FORM_DATA, () -> ran.add("form"));
        assertEquals(Arrays.asList("webstorage", "cache", "history", "form"), ran);
        assertEquals(4, cleanup.attemptedCount());
        assertEquals(0, cleanup.failureCount());
        assertFalse(cleanup.hadFailure());
        assertNull(cleanup.lastFailedStep());
    }

    @Test public void thrownStepIsRecordedAndRemainingRequestsStillRun() {
        BestEffortCleanup cleanup = new BestEffortCleanup();
        List<String> ran = new ArrayList<>();
        cleanup.attempt(BestEffortCleanup.Step.WEB_STORAGE, () -> {
            ran.add("webstorage");
            throw new IllegalStateException("deleteAllData threw (test)");
        });
        cleanup.attempt(BestEffortCleanup.Step.WEB_CACHE, () -> ran.add("cache"));
        cleanup.attempt(BestEffortCleanup.Step.HISTORY, () -> {
            ran.add("history");
            throw new SecurityException("clearHistory threw (test)");
        });
        cleanup.attempt(BestEffortCleanup.Step.FORM_DATA, () -> ran.add("form"));
        assertEquals(Arrays.asList("webstorage", "cache", "history", "form"), ran);
        assertEquals(4, cleanup.attemptedCount());
        assertEquals(2, cleanup.failureCount());
        assertTrue(cleanup.hadFailure());
        assertEquals(BestEffortCleanup.Step.HISTORY, cleanup.lastFailedStep());

        cleanup.reset();
        assertEquals(0, cleanup.attemptedCount());
        assertEquals(0, cleanup.failureCount());
        assertFalse(cleanup.hadFailure());
        assertNull(cleanup.lastFailedStep());
    }
}
