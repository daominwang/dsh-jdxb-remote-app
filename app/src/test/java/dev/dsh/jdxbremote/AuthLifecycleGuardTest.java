package dev.dsh.jdxbremote;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class AuthLifecycleGuardTest {
    @Test public void leavingForegroundInvalidatesLateSuccessAndErrorCallbacks() {
        AuthLifecycleGuard guard = new AuthLifecycleGuard();
        assertFalse(guard.isForeground());
        assertEquals(0, guard.beginPrompt());
        guard.enterForeground();
        int first = guard.beginPrompt();
        assertTrue(first > 0);
        assertTrue(guard.isPromptActive());
        assertEquals("no concurrent prompt", 0, guard.beginPrompt());

        assertTrue(guard.leaveForeground());
        assertFalse(guard.isForeground());
        assertFalse(guard.isPromptActive());
        assertFalse("late success after onStop must be rejected", guard.acceptSuccess(first));
        assertFalse("late error after onStop must be ignored", guard.acceptError(first));
        assertEquals("background cannot start a prompt", 0, guard.beginPrompt());

        guard.enterForeground();
        int retry = guard.beginPrompt();
        assertTrue(retry > 0);
        assertNotEquals(first, retry);
        assertFalse("old success cannot satisfy a new foreground attempt", guard.acceptSuccess(first));
        assertFalse(guard.acceptError(first));
        assertTrue("new attempt stays active until its own callback", guard.isPromptActive());
        assertTrue(guard.acceptSuccess(retry));
        assertFalse(guard.isPromptActive());
        assertFalse("duplicate success must be ignored", guard.acceptSuccess(retry));
    }

    @Test public void onlyCurrentAttemptCanSucceedOrErrorOnce() {
        AuthLifecycleGuard guard = new AuthLifecycleGuard();
        guard.enterForeground();
        int first = guard.beginPrompt();
        assertFalse(guard.acceptSuccess(first + 1));
        assertFalse(guard.acceptSuccess(0));
        assertTrue(guard.isActiveAttempt(first));
        assertTrue(guard.acceptError(first));
        assertFalse(guard.isPromptActive());
        assertFalse(guard.acceptSuccess(first));
        assertFalse(guard.acceptError(first));

        int second = guard.beginPrompt();
        assertTrue(guard.acceptSuccess(second));
        assertFalse(guard.acceptError(second));
        assertFalse("leaving after a completed attempt is not an interruption", guard.leaveForeground());
        assertFalse(guard.acceptSuccess(second));
    }

    @Test public void invalidatingActiveAttemptKeepsForegroundButRejectsLateCallbacks() {
        AuthLifecycleGuard guard = new AuthLifecycleGuard();
        guard.enterForeground();
        int first = guard.beginPrompt();
        assertTrue(first > 0);
        guard.invalidateActiveAttempt();
        assertTrue("still foreground for a fresh prompt", guard.isForeground());
        assertFalse(guard.isPromptActive());
        assertFalse(guard.acceptSuccess(first));
        assertFalse(guard.acceptError(first));
        assertFalse(guard.isActiveAttempt(first));
        int fresh = guard.beginPrompt();
        assertTrue(fresh > 0);
        assertNotEquals("fresh authorization uses a new attempt", first, fresh);
        assertFalse("old attempt cannot satisfy fresh prompt", guard.acceptSuccess(first));
        assertTrue(guard.isPromptActive());
        assertTrue(guard.acceptSuccess(fresh));
        assertFalse(guard.isPromptActive());
    }
}
