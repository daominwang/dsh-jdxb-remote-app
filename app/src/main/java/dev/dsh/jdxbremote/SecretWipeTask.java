package dev.dsh.jdxbremote;

import java.util.Arrays;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.function.Supplier;

/**
 * Login task that owns a mutable plaintext byte array and explicitly wipes it both when the work
 * finishes and in FutureTask.done(). FutureTask.cancel(true) invokes done() synchronously even if
 * the task never started, so cancelling during onStop/logout/destroy cannot skip the wipe.
 */
final class SecretWipeTask extends FutureTask<JdxbClient.Result> {
    private final byte[] secretUtf8;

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
    protected void done() {
        // Also runs for cancellation before the callable ever started.
        Arrays.fill(secretUtf8, (byte) 0);
    }
}
