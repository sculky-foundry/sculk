package io.sculk.overlay.client.chunk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

final class SculkClientChunkDecodeSessionManagerJUnitTest {
    @Test
    void startReuseReplaceAndCloseHaveMonotonicGenerations() {
        SculkClientChunkDecodeSessionManager<String, FakeSession> manager =
            new SculkClientChunkDecodeSessionManager<>();
        FakeSession first = manager.acquire("first", generation -> new FakeSession("first", generation));

        assertEquals(1L, first.generation());
        assertSame(first, manager.acquire("first", generation -> new FakeSession("first", generation)));

        FakeSession second = manager.acquire("second", generation -> new FakeSession("second", generation));
        assertEquals(2L, second.generation());
        assertTrue(first.stopped);
        assertSame(second, manager.current());

        manager.stopCurrent();
        assertTrue(second.stopped);
        assertNull(manager.current());
    }

    @Test
    void staleSessionCannotCommitAfterReplacement() {
        SculkClientChunkDecodeSessionManager<String, FakeSession> manager =
            new SculkClientChunkDecodeSessionManager<>();
        FakeSession first = manager.acquire("first", generation -> new FakeSession("first", generation));
        manager.acquire("second", generation -> new FakeSession("second", generation));
        AtomicBoolean committed = new AtomicBoolean();

        assertFalse(manager.commitIfCurrent(first, () -> committed.set(true)));
        assertFalse(committed.get());
        assertEquals("stale", manager.withCurrent(first, () -> "committed", "stale"));
    }

    @Test
    void replacementIsSerializedAfterAnInProgressCommit() throws Exception {
        SculkClientChunkDecodeSessionManager<String, FakeSession> manager =
            new SculkClientChunkDecodeSessionManager<>();
        FakeSession first = manager.acquire("first", generation -> new FakeSession("first", generation));
        CountDownLatch commitStarted = new CountDownLatch(1);
        CountDownLatch releaseCommit = new CountDownLatch(1);
        AtomicBoolean replacementFinished = new AtomicBoolean();

        try (var executor = Executors.newFixedThreadPool(2)) {
            var commit = executor.submit(() -> manager.commitIfCurrent(first, () -> {
                commitStarted.countDown();
                await(releaseCommit);
            }));
            assertTrue(commitStarted.await(1, TimeUnit.SECONDS));
            var replacement = executor.submit(() -> {
                manager.acquire("second", generation -> new FakeSession("second", generation));
                replacementFinished.set(true);
            });

            Thread.sleep(25L);
            assertFalse(replacementFinished.get());
            releaseCommit.countDown();
            assertTrue(commit.get(1, TimeUnit.SECONDS));
            replacement.get(1, TimeUnit.SECONDS);
        }
        assertTrue(first.stopped);
        assertEquals(2L, manager.current().generation());
    }

    @Test
    void stopFailureIsBoundedByTheSessionAndLeavesNoPublishedSession() {
        SculkClientChunkDecodeSessionManager<String, FakeSession> manager =
            new SculkClientChunkDecodeSessionManager<>();
        manager.acquire("first", generation -> {
            FakeSession session = new FakeSession("first", generation);
            session.stopFailure = new IllegalStateException("bounded stop failed");
            return session;
        });

        IllegalStateException failure = assertThrows(
            IllegalStateException.class,
            () -> org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(
                Duration.ofSeconds(1),
                () -> manager.acquire("second", generation -> new FakeSession("second", generation))
            )
        );
        assertEquals("bounded stop failed", failure.getMessage());
        assertNull(manager.current());
    }

    @Test
    void failedReplacementCannotStartAnotherSessionWithUnjoinedWorkers() {
        var manager = new SculkClientChunkDecodeSessionManager<String, FakeSession>();
        FakeSession first = manager.acquire("first", generation -> new FakeSession("first", generation));
        first.stopFailure = new IllegalStateException("workers did not terminate");
        assertThrows(IllegalStateException.class,
            () -> manager.acquire("second", generation -> new FakeSession("second", generation)));
        AtomicBoolean factoryCalled = new AtomicBoolean();

        assertThrows(IllegalStateException.class, () -> manager.acquire("second", generation -> {
            factoryCalled.set(true);
            return new FakeSession("second", generation);
        }));

        assertFalse(factoryCalled.get());
        assertNull(manager.current());
    }

    @Test
    void failedDisconnectRemainsVisibleAndPreventsRestart() {
        var manager = new SculkClientChunkDecodeSessionManager<String, FakeSession>();
        FakeSession first = manager.acquire("first", generation -> new FakeSession("first", generation));
        first.stopFailure = new IllegalStateException("workers did not terminate");
        assertSame(first.stopFailure, assertThrows(IllegalStateException.class, manager::stopCurrent));

        assertThrows(IllegalStateException.class, manager::stopCurrent);
        assertThrows(IllegalStateException.class,
            () -> manager.acquire("next", generation -> new FakeSession("next", generation)));
        assertNull(manager.current());
    }

    @Test
    void rollingCircuitBreakerUsesRecentSamplesAndStaysOpen() {
        SculkRollingFailureCircuitBreaker breaker = new SculkRollingFailureCircuitBreaker(4, 3);

        assertFalse(breaker.recordFailure());
        assertFalse(breaker.recordSuccess());
        assertFalse(breaker.recordFailure());
        assertTrue(breaker.recordFailure());
        assertTrue(breaker.recordSuccess());
        assertTrue(breaker.snapshot().open());
        assertEquals(3, breaker.snapshot().failureCount());
    }

    @Test
    void policyUsesNamedRollingFailureLimits() {
        assertEquals(32, SculkClientChunkDecodePolicy.failureWindowAttempts());
        assertEquals(3, SculkClientChunkDecodePolicy.failureThreshold());
    }

    private static void await(final CountDownLatch latch) {
        try {
            if (!latch.await(1, TimeUnit.SECONDS)) {
                throw new AssertionError("Timed out waiting for test latch");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Test interrupted", exception);
        }
    }

    private static final class FakeSession
        implements SculkClientChunkDecodeSessionManager.ManagedSession<String> {
        private final String owner;
        private final long generation;
        private boolean stopped;
        private RuntimeException stopFailure;

        private FakeSession(final String owner, final long generation) {
            this.owner = owner;
            this.generation = generation;
        }

        @Override
        public long generation() {
            return this.generation;
        }

        @Override
        public boolean belongsTo(final String candidate) {
            return this.owner.equals(candidate);
        }

        @Override
        public boolean accepting() {
            return !this.stopped;
        }

        @Override
        public void stop() {
            this.stopped = true;
            if (this.stopFailure != null) {
                throw this.stopFailure;
            }
        }
    }
}
