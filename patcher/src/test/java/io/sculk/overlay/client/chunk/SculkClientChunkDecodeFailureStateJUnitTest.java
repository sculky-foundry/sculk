package io.sculk.overlay.client.chunk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(value = 10, unit = TimeUnit.SECONDS)
final class SculkClientChunkDecodeFailureStateJUnitTest {
    @Test
    void fatalThenNonfatalCannotDowngradeFailedStopOrRetainReservations() throws Exception {
        assertFatalDominates(true);
    }

    @Test
    void nonfatalThenFatalUpgradesCircuitOpenAndPropagatesFatal() throws Exception {
        assertFatalDominates(false);
    }

    private static void assertFatalDominates(final boolean fatalFirst) throws Exception {
        SculkClientChunkDecodeFailureState failureState = new SculkClientChunkDecodeFailureState();
        SculkBoundedPreparationRegistry<Object, String> registry =
            new SculkBoundedPreparationRegistry<>(2, 2L);
        Object fatalKey = new Object();
        Object nonfatalKey = new Object();
        SculkBoundedPreparationRegistry.Admission<Object, String> fatalAdmission =
            registry.tryAdmit(fatalKey, 1L);
        SculkBoundedPreparationRegistry.Admission<Object, String> nonfatalAdmission =
            registry.tryAdmit(nonfatalKey, 1L);
        FatalDecodeError fatal = new FatalDecodeError("fatal decode");
        IllegalStateException nonfatal = new IllegalStateException("nonfatal decode");
        CountDownLatch workersReady = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch fatalRecorded = new CountDownLatch(1);
        CountDownLatch nonfatalRecorded = new CountDownLatch(1);
        AtomicInteger terminalOwners = new AtomicInteger();
        ExecutorService workers = Executors.newFixedThreadPool(2);

        Future<?> fatalWorker = workers.submit(() -> {
            workersReady.countDown();
            await(start);
            if (!fatalFirst) {
                await(nonfatalRecorded);
            }
            registry.fail(fatalAdmission, fatal);
            if (failureState.record(fatal, true)) {
                terminalOwners.incrementAndGet();
            }
            fatalRecorded.countDown();
        });
        Future<?> nonfatalWorker = workers.submit(() -> {
            workersReady.countDown();
            await(start);
            if (fatalFirst) {
                await(fatalRecorded);
            }
            registry.fail(nonfatalAdmission, nonfatal);
            if (failureState.record(nonfatal, true)) {
                terminalOwners.incrementAndGet();
            }
            nonfatalRecorded.countDown();
        });

        assertTrue(workersReady.await(1, TimeUnit.SECONDS), "Decode workers did not reach the race barrier");
        start.countDown();
        fatalWorker.get(1, TimeUnit.SECONDS);
        nonfatalWorker.get(1, TimeUnit.SECONDS);

        assertEquals(SculkClientChunkDecodeFailureState.State.FAILED, failureState.state());
        assertSame(fatal, failureState.fatalFailure());
        assertSame(fatalFirst ? fatal : nonfatal, failureState.firstFailure());
        assertEquals(1, terminalOwners.get(), "Only the first terminal transition may own worker shutdown");

        assertTrue(failureState.beginStop());
        registry.close();
        workers.shutdownNow();
        assertTrue(workers.awaitTermination(1, TimeUnit.SECONDS), "Decode workers did not terminate");
        failureState.completeStop(null);

        assertEquals(SculkClientChunkDecodeFailureState.State.FAILED, failureState.state(),
            "Stop must not downgrade a fatal worker failure");
        assertEquals(0L, registry.snapshot().reservedBytes(),
            "Every failed decode reservation must be released exactly once");
        assertEquals(0, registry.snapshot().entries(), "Stopped sessions must retain no stale work");
        FatalDecodeError propagated = assertThrows(FatalDecodeError.class, () -> propagateFatal(failureState));
        assertSame(fatal, propagated, "The owner must observe the original fatal Error instance");
    }

    private static void propagateFatal(final SculkClientChunkDecodeFailureState failureState) {
        Error fatal = failureState.fatalFailure();
        if (fatal != null) {
            throw fatal;
        }
    }

    private static void await(final CountDownLatch latch) {
        try {
            if (!latch.await(1, TimeUnit.SECONDS)) {
                throw new AssertionError("Timed out waiting for deterministic race latch");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Race worker was interrupted", exception);
        }
    }

    private static final class FatalDecodeError extends Error {
        private FatalDecodeError(final String message) {
            super(message);
        }
    }
}
