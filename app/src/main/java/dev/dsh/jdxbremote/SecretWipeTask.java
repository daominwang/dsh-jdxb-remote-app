package dev.dsh.jdxbremote;

import java.util.Arrays;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.function.Supplier;

/**
 * Login task that owns a mutable plaintext byte array and explicitly wipes it.
 *
 * <p>FutureTask.cancel(true) invokes done() synchronously even while the callable is still
 * running. Wiping there would race with JdxbClient still encoding the plaintext, so a started
 * task is wiped only when run()/the callable exits; done() wipes only a task that never started.
 * The lock closes the handoff between run() starting and a cancel-time done() check.</p>
 */
final class SecretWipeTask extends FutureTask<JdxbClient.Result> {
    private final byte[] secretUtf8;
    private final Object wipeLock = new Object();
    private boolean started = false;
    private boolean wiped = false;

    SecretWipeTask(byte[] secretUtf8, Supplier<JdxbClient.Result> work) {
        super(wipeOnFinish(secretUtf8, work));
        this.secretUtf8 = secretUtf8;
    }

    private static Callable<JdxbClient.Result> wipeOnFinish(byte[] secretUtf8, Supplier<JdxbClient.Result> work) {
        if (secretUtf8 == null) throw new IllegalArgumentException("secretUtf8");
        if (work == null) throw new IllegalArgumentException("work");
        return () -> {
            try {
                return work.get();
            } finally {
                Arrays.fill(secretUtf8, (byte) 0);
            }
        };
    }

    @Override
    public void run() {
        synchronized (wipeLock) {
            started = true;
        }
        try {
            super.run();
        } finally {
            wipe();
        }
    }

    @Override
    protected void done() {
        synchronized (wipeLock) {
            if (!started) wipeLocked();
        }
    }

    private void wipe() {
        synchronized (wipeLock) {
            wipeLocked();
        }
    }

    private void wipeLocked() {
        if (wiped) return;
        Arrays.fill(secretUtf8, (byte) 0);
        wiped = true;
    }
}
