package dev.dsh.jdxbremote;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class OriginSwitchCoordinatorTest {
    private static final String LEGACY = "http://100.64.1.2:18443";
    private static final String CUSTOM = "http://100.64.1.2:18444";

    @Test public void sameCanonicalOriginKeepsExistingUnlockFlowWithoutConfirmation() {
        OriginSwitchCoordinator c = new OriginSwitchCoordinator(LEGACY);
        assertEquals(LEGACY, c.activeOrigin());
        assertEquals(OriginSwitchCoordinator.State.IDLE, c.state());
        assertEquals(OriginSwitchCoordinator.BeginResult.SAME_ORIGIN, c.begin(LEGACY));
        assertEquals(OriginSwitchCoordinator.BeginResult.SAME_ORIGIN, c.begin("  HTTP://100.64.1.2:18443/  "));
        assertEquals(OriginSwitchCoordinator.State.IDLE, c.state());
        assertNull(c.pendingOrigin());
        assertEquals(0L, c.clearOperation());
        assertFalse(c.isBusy());
        assertFalse(c.isAwaitingAuthFor(LEGACY));
    }

    @Test public void anyHostOrPortChangeRequiresExplicitConfirmationAndCancelChangesNothing() {
        String[] targets = {
                "http://100.64.1.2:18444", "http://100.64.1.2:18614", "http://100.64.1.2:1",
                "http://100.64.1.2:65535", "http://100.64.1.2:443", "http://100.64.1.3:18443",
                "http://100.127.255.255:18443"
        };
        for (String target : targets) {
            OriginSwitchCoordinator c = new OriginSwitchCoordinator(LEGACY);
            assertEquals("confirmation required for " + target,
                    OriginSwitchCoordinator.BeginResult.CONFIRMATION_REQUIRED, c.begin(target));
            assertEquals(OriginSwitchCoordinator.State.AWAITING_CONFIRMATION, c.state());
            assertEquals(target, c.pendingOrigin());
            assertEquals("active origin must not move before confirmation", LEGACY, c.activeOrigin());
            assertTrue(c.isBusy());
            assertEquals(OriginSwitchCoordinator.BeginResult.BUSY, c.begin("http://100.64.1.2:18445"));
            assertEquals(target, c.pendingOrigin());
            assertTrue(c.cancelConfirmation());
            assertEquals(OriginSwitchCoordinator.State.IDLE, c.state());
            assertNull(c.pendingOrigin());
            assertEquals(LEGACY, c.activeOrigin());
            assertEquals(0L, c.clearOperation());
            assertFalse(c.cancelConfirmation());
            assertEquals(0L, c.retryClear());
            assertEquals(0L, c.beginCommit(target));
            assertEquals(OriginSwitchCoordinator.State.IDLE, c.state());
        }
        // Reverting a custom-port active origin to the historical default is also a port change.
        OriginSwitchCoordinator c = new OriginSwitchCoordinator("http://100.64.1.2:18614");
        assertEquals(OriginSwitchCoordinator.BeginResult.CONFIRMATION_REQUIRED, c.begin(LEGACY));
        assertEquals("http://100.64.1.2:18614", c.activeOrigin());
        assertTrue(c.cancelConfirmation());
        assertEquals("http://100.64.1.2:18614", c.activeOrigin());
    }

    @Test public void confirmationMessageContainsFullCanonicalTargetAndSendingWarning() {
        String template = "从 %1$s 更改为 %2$s。将向此地址发送访问密钥：%2$s。取消不会更改任何设置。";
        String message = OriginSwitchCoordinator.confirmationMessage(template, LEGACY, "  HTTP://100.64.1.2:18614/ ");
        assertTrue(message.contains(LEGACY));
        assertTrue(message.contains("http://100.64.1.2:18614"));
        assertTrue(message.contains("将向此地址发送访问密钥：http://100.64.1.2:18614"));
        assertTrue(message.contains("取消不会更改任何设置"));
        assertFalse(message.contains("http://100.64.1.2:18614/。"));
        assertThrows(IllegalArgumentException.class, () -> OriginSwitchCoordinator.confirmationMessage(null, LEGACY, CUSTOM));
        assertThrows(IllegalArgumentException.class, () -> OriginSwitchCoordinator.confirmationMessage(template, LEGACY, "http://100.64.1.2:08444"));
    }

    @Test public void cookieClearFailureBlocksSwitchUntilExplicitRetryAndStaleCallbacksAreIgnored() {
        OriginSwitchCoordinator c = new OriginSwitchCoordinator(LEGACY);
        assertEquals(OriginSwitchCoordinator.BeginResult.CONFIRMATION_REQUIRED, c.begin(CUSTOM));
        long op = c.confirm();
        assertTrue(op > 0);
        assertEquals(OriginSwitchCoordinator.State.CLEARING, c.state());
        assertEquals(op, c.clearOperation());
        // Neither a save nor a login may start while the old cookie jar is still being cleared.
        assertEquals(0L, c.beginCommit(CUSTOM));
        assertEquals(OriginSwitchCoordinator.State.CLEARING, c.state());
        assertEquals(OriginSwitchCoordinator.ClearResult.STALE, c.onClearResult(op + 1, true));
        assertEquals(OriginSwitchCoordinator.State.CLEARING, c.state());
        assertEquals(OriginSwitchCoordinator.ClearResult.STALE, c.onClearResult(0L, true));
        // Unconfirmed removal: explicit failure, old active origin retained and still not committable.
        assertEquals(OriginSwitchCoordinator.ClearResult.FAILED, c.onClearResult(op, false));
        assertEquals(OriginSwitchCoordinator.State.CLEAR_FAILED, c.state());
        assertEquals(LEGACY, c.activeOrigin());
        assertEquals(CUSTOM, c.pendingOrigin());
        assertEquals(0L, c.beginCommit(CUSTOM));
        assertEquals(OriginSwitchCoordinator.State.CLEAR_FAILED, c.state());
        assertEquals(OriginSwitchCoordinator.ClearResult.STALE, c.onClearResult(op, true));
        assertEquals(OriginSwitchCoordinator.State.CLEAR_FAILED, c.state());
        long retry = c.retryClear();
        assertTrue(retry > 0);
        assertNotEquals(op, retry);
        assertEquals(OriginSwitchCoordinator.State.CLEARING, c.state());
        assertEquals(retry, c.clearOperation());
        assertEquals("late success from the failed operation must be stale", OriginSwitchCoordinator.ClearResult.STALE, c.onClearResult(op, true));
        assertEquals(OriginSwitchCoordinator.State.CLEARING, c.state());
        assertEquals(OriginSwitchCoordinator.ClearResult.CLEARED, c.onClearResult(retry, true));
        assertEquals(OriginSwitchCoordinator.State.AWAITING_AUTH, c.state());
        assertEquals("duplicate callback is stale", OriginSwitchCoordinator.ClearResult.STALE, c.onClearResult(retry, true));
        assertEquals(OriginSwitchCoordinator.State.AWAITING_AUTH, c.state());
        assertEquals("still old until save succeeds", LEGACY, c.activeOrigin());
    }

    @Test public void freshAuthorizationForExactPendingTargetIsRequiredAndCommitTokenIsOneUse() {
        OriginSwitchCoordinator c = new OriginSwitchCoordinator(LEGACY);
        assertEquals(OriginSwitchCoordinator.BeginResult.CONFIRMATION_REQUIRED, c.begin("http://100.64.1.2:18614"));
        long op = c.confirm();
        // Old-address authorization arriving before clear completes cannot commit anything.
        assertEquals(0L, c.beginCommit(LEGACY));
        assertEquals(0L, c.beginCommit("http://100.64.1.2:18614"));
        assertEquals(OriginSwitchCoordinator.ClearResult.CLEARED, c.onClearResult(op, true));
        assertEquals(OriginSwitchCoordinator.State.AWAITING_AUTH, c.state());
        assertTrue(c.isAwaitingAuthFor("http://100.64.1.2:18614"));
        assertFalse(c.isAwaitingAuthFor(LEGACY));
        assertFalse(c.isAwaitingAuthFor("http://100.64.1.2:18615"));
        assertFalse(c.isAwaitingAuthFor("http://100.64.1.3:18614"));
        assertEquals("old address cannot be committed", 0L, c.beginCommit(LEGACY));
        assertEquals("another port cannot be committed", 0L, c.beginCommit("http://100.64.1.2:18445"));
        assertEquals("another host cannot be committed", 0L, c.beginCommit("http://100.64.1.3:18614"));
        assertEquals(0L, c.beginCommit(null));
        assertEquals(OriginSwitchCoordinator.State.AWAITING_AUTH, c.state());
        assertEquals(LEGACY, c.activeOrigin());
        long token = c.beginCommit("  HTTP://100.64.1.2:18614/ ");
        assertTrue(token > 0);
        assertEquals(OriginSwitchCoordinator.State.COMMITTING, c.state());
        assertFalse(c.isAwaitingAuthFor("http://100.64.1.2:18614"));
        assertEquals("one commit at a time", 0L, c.beginCommit("http://100.64.1.2:18614"));
        assertFalse(c.commitSucceeded(token + 99));
        assertFalse(c.commitSucceeded(0L));
        assertEquals(OriginSwitchCoordinator.State.COMMITTING, c.state());
        assertEquals(LEGACY, c.activeOrigin());
        assertTrue(c.commitSucceeded(token));
        assertEquals("http://100.64.1.2:18614", c.activeOrigin());
        assertEquals(OriginSwitchCoordinator.State.IDLE, c.state());
        assertNull(c.pendingOrigin());
        assertEquals(0L, c.clearOperation());
        assertFalse("token cannot be replayed", c.commitSucceeded(token));
        assertEquals(OriginSwitchCoordinator.BeginResult.SAME_ORIGIN, c.begin("http://100.64.1.2:18614"));
    }

    @Test public void saveFailureKeepsOldOriginAndRequiresANewlyAuthorizedCommit() {
        OriginSwitchCoordinator c = new OriginSwitchCoordinator(LEGACY);
        assertEquals(OriginSwitchCoordinator.BeginResult.CONFIRMATION_REQUIRED, c.begin(CUSTOM));
        long op = c.confirm();
        assertEquals(OriginSwitchCoordinator.ClearResult.CLEARED, c.onClearResult(op, true));
        long firstToken = c.beginCommit(CUSTOM);
        assertTrue(firstToken > 0);
        assertEquals(OriginSwitchCoordinator.State.COMMITTING, c.state());
        c.commitFailed(firstToken + 7);
        assertEquals("mismatched failure token is ignored", OriginSwitchCoordinator.State.COMMITTING, c.state());
        c.commitFailed(firstToken);
        assertEquals(OriginSwitchCoordinator.State.AWAITING_AUTH, c.state());
        assertEquals("failed save never activates the new origin", LEGACY, c.activeOrigin());
        assertEquals(CUSTOM, c.pendingOrigin());
        assertTrue(c.isAwaitingAuthFor(CUSTOM));
        assertFalse("failed save cannot be completed with the consumed token", c.commitSucceeded(firstToken));
        long secondToken = c.beginCommit(CUSTOM);
        assertTrue(secondToken > 0);
        assertNotEquals("retry needs a fresh authorization token", firstToken, secondToken);
        assertEquals(OriginSwitchCoordinator.State.COMMITTING, c.state());
        assertFalse(c.commitSucceeded(firstToken));
        assertEquals(OriginSwitchCoordinator.State.COMMITTING, c.state());
        assertEquals(LEGACY, c.activeOrigin());
        assertTrue(c.commitSucceeded(secondToken));
        assertEquals(CUSTOM, c.activeOrigin());
        assertEquals(OriginSwitchCoordinator.State.IDLE, c.state());
    }

    @Test public void abandonDropsUncommittedSwitchButNeverBypassesClearOrSave() {
        OriginSwitchCoordinator c = new OriginSwitchCoordinator(LEGACY);
        assertEquals(OriginSwitchCoordinator.BeginResult.CONFIRMATION_REQUIRED, c.begin(CUSTOM));
        assertTrue(c.abandon());
        assertEquals(OriginSwitchCoordinator.State.IDLE, c.state());
        assertNull(c.pendingOrigin());
        assertFalse(c.cancelConfirmation());

        assertEquals(OriginSwitchCoordinator.BeginResult.CONFIRMATION_REQUIRED, c.begin(CUSTOM));
        long op = c.confirm();
        assertFalse("cannot abandon mid-clear", c.abandon());
        assertEquals(OriginSwitchCoordinator.State.CLEARING, c.state());
        assertEquals(OriginSwitchCoordinator.ClearResult.FAILED, c.onClearResult(op, false));
        assertEquals(OriginSwitchCoordinator.State.CLEAR_FAILED, c.state());
        assertTrue(c.abandon());
        assertEquals(OriginSwitchCoordinator.State.IDLE, c.state());
        assertNull(c.pendingOrigin());
        assertEquals(LEGACY, c.activeOrigin());

        assertEquals(OriginSwitchCoordinator.BeginResult.CONFIRMATION_REQUIRED, c.begin(CUSTOM));
        op = c.confirm();
        assertEquals(OriginSwitchCoordinator.ClearResult.CLEARED, c.onClearResult(op, true));
        assertTrue(c.abandon());
        assertEquals(OriginSwitchCoordinator.State.IDLE, c.state());
        assertEquals("abandoned switch never activates target", LEGACY, c.activeOrigin());
        assertEquals(0L, c.beginCommit(CUSTOM));

        assertEquals(OriginSwitchCoordinator.BeginResult.CONFIRMATION_REQUIRED, c.begin(CUSTOM));
        op = c.confirm();
        assertEquals(OriginSwitchCoordinator.ClearResult.CLEARED, c.onClearResult(op, true));
        long token = c.beginCommit(CUSTOM);
        assertFalse("cannot abandon during save commit", c.abandon());
        assertEquals(OriginSwitchCoordinator.State.COMMITTING, c.state());
        c.commitFailed(token);
        assertTrue(c.abandon());
        assertEquals(OriginSwitchCoordinator.State.IDLE, c.state());
        assertEquals(LEGACY, c.activeOrigin());
    }

    @Test public void invalidInputsAreRejectedWithoutChangingState() {
        assertThrows(IllegalArgumentException.class, () -> new OriginSwitchCoordinator("http://100.64.1.2:0"));
        OriginSwitchCoordinator c = new OriginSwitchCoordinator(LEGACY);
        assertThrows(IllegalArgumentException.class, () -> c.begin("http://100.64.1.2:18443x"));
        assertEquals(OriginSwitchCoordinator.State.IDLE, c.state());
        assertNull(c.pendingOrigin());
        assertThrows(IllegalArgumentException.class, () -> c.begin("https://100.64.1.2:18443"));
        assertEquals(OriginSwitchCoordinator.State.IDLE, c.state());
        assertEquals(LEGACY, c.activeOrigin());
    }
}
