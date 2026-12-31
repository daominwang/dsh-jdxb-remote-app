package dev.dsh.jdxbremote;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.Test;

public class SecretWipeTaskTest {
    @Test public void cancelledBeforeStartStillExplicitlyWipesPlaintext() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            Future<?> blocker = executor.submit((Callable<Void>) () -> {
                started.countDown();
                release.await();
                return null;
            });
            assertTrue(started.await(2, TimeUnit.SECONDS));

            byte[] plaintext = "not-a-real-secret-unit-test-only".getBytes(StandardCharsets.UTF_8);
            byte[] expectedWiped = new byte[plaintext.length];
            AtomicBoolean workRan = new AtomicBoolean(false);
            SecretWipeTask task = new SecretWipeTask(plaintext, () -> {
                workRan.set(true);
                return JdxbClient.Result.of(JdxbClient.Kind.UNEXPECTED, 0);
            });
            executor.execute(task); // queued behind the blocked worker
            assertTrue(task.cancel(true));

            assertTrue(task.isCancelled());
            assertArrayEquals("done() must wipe even though callable never started", expectedWiped, plaintext);
            assertFalse(workRan.get());
            release.countDown();
            blocker.get(2, TimeUnit.SECONDS);
            assertFalse("cancelled task must not run later", workRan.get());
            assertArrayEquals(expectedWiped, plaintext);
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    @Test public void cancelWhileRunningMustNotWipeBeforeWorkExits() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            byte[] plaintext = "running-secret-must-survive-cancel".getBytes(StandardCharsets.UTF_8);
            byte[] expectedWiped = new byte[plaintext.length];
            AtomicBoolean sawPlaintextDuringWork = new AtomicBoolean(false);
            SecretWipeTask task = new SecretWipeTask(plaintext, () -> {
                started.countDown();
                while (true) {
                    try {
                        release.await();
                        break;
                    } catch (InterruptedException ignored) {
                        // Simulate blocking I/O that does not stop on Thread.interrupt().
                    }
                }
                sawPlaintextDuringWork.set(plaintext[0] != 0);
                return JdxbClient.Result.of(JdxbClient.Kind.UNEXPECTED, 0);
            });
            executor.execute(task);
            assertTrue(started.await(2, TimeUnit.SECONDS));
            assertTrue(task.cancel(true));

            assertArrayEquals("cancel must not wipe plaintext still in use",
                    "running-secret-must-survive-cancel".getBytes(StandardCharsets.UTF_8), plaintext);

            release.countDown();
            CountDownLatch workerReachedNextTask = new CountDownLatch(1);
            executor.execute(workerReachedNextTask::countDown);
            assertTrue(workerReachedNextTask.await(2, TimeUnit.SECONDS));
            assertTrue("worker must still see plaintext before exiting", sawPlaintextDuringWork.get());
            assertArrayEquals("plaintext must be wiped when the worker exits", expectedWiped, plaintext);
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    @Test public void normalRunAndSupplierFailureBothWipeAfterWork() throws Exception {
        byte[] plaintext = "another-dummy-value".getBytes(StandardCharsets.UTF_8);
        byte[] expectedWiped = new byte[plaintext.length];
        AtomicBoolean sawPlaintextDuringWork = new AtomicBoolean(false);
        SecretWipeTask task = new SecretWipeTask(plaintext, () -> {
            sawPlaintextDuringWork.set(plaintext[0] != 0);
            return JdxbClient.Result.of(JdxbClient.Kind.UNEXPECTED, 0);
        });
        task.run();
        assertTrue(sawPlaintextDuringWork.get());
        assertArrayEquals(expectedWiped, plaintext);
        assertEquals(JdxbClient.Kind.UNEXPECTED, task.get().kind);

        byte[] failingPlaintext = Arrays.copyOf(plaintext, plaintext.length);
        Arrays.fill(failingPlaintext, (byte) 0x5a);
        SecretWipeTask failing = new SecretWipeTask(failingPlaintext, () -> {
            throw new IllegalStateException("expected test failure");
        });
        failing.run();
        assertThrows(ExecutionException.class, failing::get);
        assertArrayEquals(expectedWiped, failingPlaintext);
    }
}
