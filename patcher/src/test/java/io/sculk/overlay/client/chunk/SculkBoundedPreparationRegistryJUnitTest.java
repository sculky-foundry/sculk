package io.sculk.overlay.client.chunk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

final class SculkBoundedPreparationRegistryJUnitTest {
    @Test
    void enforcesEntryAndByteLimitsWithoutReplacingIdentityKeys() {
        Object first = new String("packet");
        Object equalButDistinct = new String("packet");
        try (SculkBoundedPreparationRegistry<Object, String> registry =
                 new SculkBoundedPreparationRegistry<>(2, 10L)) {
            assertNotNull(registry.tryAdmit(first, 4L));
            assertNull(registry.tryAdmit(first, 4L));
            assertNotNull(registry.tryAdmit(equalButDistinct, 4L));
            assertNull(registry.tryAdmit(new Object(), 1L));

            SculkBoundedPreparationRegistry.Snapshot snapshot = registry.snapshot();
            assertEquals(2, snapshot.entries());
            assertEquals(8L, snapshot.reservedBytes());
            assertEquals(1L, snapshot.duplicateAdmissions());
            assertEquals(1L, snapshot.capacityRejections());
        }

        try (SculkBoundedPreparationRegistry<Object, String> registry =
                 new SculkBoundedPreparationRegistry<>(3, 10L)) {
            assertNotNull(registry.tryAdmit(new Object(), 8L));
            assertNull(registry.tryAdmit(new Object(), 3L));
            assertEquals(1L, registry.snapshot().budgetRejections());
        }
    }

    @Test
    void completedClaimRetainsReservationUntilOwnerReleasesIt() {
        Object key = new Object();
        try (SculkBoundedPreparationRegistry<Object, String> registry =
                 new SculkBoundedPreparationRegistry<>(1, 16L)) {
            SculkBoundedPreparationRegistry.Admission<Object, String> admission =
                registry.tryAdmit(key, 8L);
            assertTrue(registry.complete(admission, "decoded"));

            SculkBoundedPreparationRegistry.Claim<String> claim = registry.claim(key);
            assertNotNull(claim);
            assertEquals("decoded", claim.value());
            assertEquals(8L, registry.snapshot().reservedBytes());

            claim.close();
            claim.close();
            assertEquals(0L, registry.snapshot().reservedBytes());
            assertEquals(1L, registry.snapshot().claimed());
        }
    }

    @Test
    void notReadyClaimFallsBackAndLateCompletionCannotLeakReservation() {
        Object key = new Object();
        try (SculkBoundedPreparationRegistry<Object, String> registry =
                 new SculkBoundedPreparationRegistry<>(1, 16L)) {
            SculkBoundedPreparationRegistry.Admission<Object, String> admission =
                registry.tryAdmit(key, 8L);
            assertNull(registry.claim(key));
            assertEquals(8L, registry.snapshot().reservedBytes());
            assertFalse(registry.complete(admission, "too late"));
            assertEquals(0L, registry.snapshot().reservedBytes());
            assertEquals(1L, registry.snapshot().notReadyClaims());
        }
    }

    @Test
    void failureAndCloseAreIdempotentAndLateWorkersRemainHarmless() {
        Object failedKey = new Object();
        Object runningKey = new Object();
        SculkBoundedPreparationRegistry<Object, String> registry =
            new SculkBoundedPreparationRegistry<>(2, 16L);
        SculkBoundedPreparationRegistry.Admission<Object, String> failed =
            registry.tryAdmit(failedKey, 8L);
        SculkBoundedPreparationRegistry.Admission<Object, String> running =
            registry.tryAdmit(runningKey, 8L);

        registry.fail(failed, new IllegalStateException("decode"));
        assertNull(registry.claim(failedKey));
        registry.close();
        registry.close();
        assertEquals(0L, registry.snapshot().reservedBytes());
        assertFalse(registry.complete(running, "late"));
        assertEquals(0L, registry.snapshot().reservedBytes());
        assertTrue(registry.snapshot().closed());
        assertNull(registry.tryAdmit(new Object(), 1L));
    }

    @Test
    @Timeout(10)
    void concurrentCompletionAndFallbackReleaseEveryReservation() throws Exception {
        int taskCount = 200;
        SculkBoundedPreparationRegistry<Object, Integer> registry =
            new SculkBoundedPreparationRegistry<>(taskCount, taskCount);
        List<Object> keys = new ArrayList<>();
        List<SculkBoundedPreparationRegistry.Admission<Object, Integer>> admissions =
            new ArrayList<>();
        for (int index = 0; index < taskCount; index++) {
            Object key = new Object();
            keys.add(key);
            admissions.add(registry.tryAdmit(key, 1L));
        }

        CountDownLatch start = new CountDownLatch(1);
        ExecutorService workers = Executors.newFixedThreadPool(8);
        try {
            for (int index = 0; index < taskCount; index++) {
                int taskIndex = index;
                workers.execute(() -> {
                    await(start);
                    registry.complete(admissions.get(taskIndex), taskIndex);
                });
            }
            start.countDown();
            workers.shutdown();
            assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));

            for (Object key : keys) {
                SculkBoundedPreparationRegistry.Claim<Integer> claim = registry.claim(key);
                assertNotNull(claim);
                claim.close();
            }
            assertEquals(0L, registry.snapshot().reservedBytes());
            assertEquals(taskCount, registry.snapshot().claimed());
        } finally {
            workers.shutdownNow();
            registry.close();
        }
    }

    @Test
    void rejectsForeignAdmissions() {
        try (SculkBoundedPreparationRegistry<Object, String> first =
                 new SculkBoundedPreparationRegistry<>(1, 8L);
             SculkBoundedPreparationRegistry<Object, String> second =
                 new SculkBoundedPreparationRegistry<>(1, 8L)) {
            SculkBoundedPreparationRegistry.Admission<Object, String> admission =
                first.tryAdmit(new Object(), 1L);
            assertThrows(IllegalArgumentException.class, () -> second.complete(admission, "wrong"));
        }
    }

    @Test
    void policyScalesConservativelyWithHeapAndProcessors() {
        assertEquals(1, SculkClientChunkDecodePolicy.workerCount(1));
        assertEquals(2, SculkClientChunkDecodePolicy.workerCount(8));
        assertEquals(4, SculkClientChunkDecodePolicy.workerCount(32));
        assertEquals(16L * 1024L * 1024L,
            SculkClientChunkDecodePolicy.memoryBudgetBytes(2L * 1024L * 1024L * 1024L));
        assertEquals(64L * 1024L * 1024L,
            SculkClientChunkDecodePolicy.memoryBudgetBytes(8L * 1024L * 1024L * 1024L));
        assertEquals(256L * 1024L, SculkClientChunkDecodePolicy.reservationBytes(1024));
        assertEquals(16L * 1024L * 1024L,
            SculkClientChunkDecodePolicy.reservationBytes(2 * 1024 * 1024));
        long twoGiB = 2L * 1024L * 1024L * 1024L;
        assertEquals(256L * 1024L * 1024L,
            SculkClientChunkDecodePolicy.minimumHeapHeadroomBytes(twoGiB));
        assertTrue(SculkClientChunkDecodePolicy.hasHeapHeadroom(
            twoGiB,
            twoGiB,
            300L * 1024L * 1024L,
            16L * 1024L * 1024L
        ));
        assertFalse(SculkClientChunkDecodePolicy.hasHeapHeadroom(
            twoGiB,
            twoGiB,
            250L * 1024L * 1024L,
            16L * 1024L * 1024L
        ));
        assertThrows(IllegalArgumentException.class,
            () -> SculkClientChunkDecodePolicy.reservationBytes(-1));
        assertThrows(IllegalArgumentException.class,
            () -> SculkClientChunkDecodePolicy.hasHeapHeadroom(twoGiB, twoGiB, -1L, 1L));
    }

    private static void await(final CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError(exception);
        }
    }
}
