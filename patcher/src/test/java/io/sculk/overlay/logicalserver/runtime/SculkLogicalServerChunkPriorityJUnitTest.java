package io.sculk.overlay.logicalserver.runtime;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Tag("unit")
@Timeout(value = 10, unit = TimeUnit.SECONDS)
final class SculkLogicalServerChunkPriorityJUnitTest {
    @Test
    void serialSelectionPreservesVanillaDistanceAndEncounterOrdering() {
        long[] positions = {
            pack(3, 0),
            pack(1, 0),
            pack(0, 1),
            pack(-1, 0),
            pack(0, -1),
            pack(2, 0)
        };

        assertArrayEquals(
            new long[] {pack(1, 0), pack(0, 1), pack(-1, 0), pack(0, -1)},
            SculkLogicalServerChunkPriority.selectNearestSerial(positions, 0, 0, 4)
        );
    }

    @Test
    void boundedSelectionDoesNotMutateItsDetachedInput() {
        long[] positions = {pack(4, 0), pack(1, 0), pack(3, 0), pack(2, 0)};
        long[] original = positions.clone();

        assertArrayEquals(
            new long[] {pack(1, 0), pack(2, 0)},
            SculkLogicalServerChunkPriority.selectNearestSerial(positions, 0, 0, 2)
        );
        assertArrayEquals(original, positions);
    }

    @Test
    void selectedIndicesAddressTheFilteredOwnerSnapshot() {
        long[] loadedPositions = {
            pack(12, 4),
            pack(2, 0),
            pack(-1, 0),
            pack(7, 7)
        };

        assertArrayEquals(
            new int[] {2, 1},
            SculkLogicalServerChunkPriority.selectNearestSerialIndices(
                loadedPositions,
                0,
                0,
                2
            )
        );
    }

    @Test
    void narrowQuotaUsesPrimitiveOwnerPathWithoutWorkerOverhead() {
        long[] positions = new long[65_536];
        for (int index = 0; index < positions.length; index++) {
            positions[index] = pack(index % 256 - 128, index / 256 - 128);
        }
        long[] expected = SculkLogicalServerChunkPriority.selectNearestSerial(positions, 0, 0, 64);
        SculkLogicalServerParallelRuntime runtime = runtime("chunk-priority-narrow", 4, 16);
        try {
            assertArrayEquals(
                expected,
                SculkLogicalServerChunkPriority.selectNearest(positions, 0, 0, 64, runtime)
            );
            assertEquals(0L, runtime.detachedBatchCount());
        } finally {
            runtime.close();
        }
    }

    private static long pack(final int x, final int z) {
        return (x & 0xFFFFFFFFL) | ((z & 0xFFFFFFFFL) << 32);
    }

    private static SculkLogicalServerParallelRuntime runtime(
        final String component,
        final int workers,
        final int queueCapacity
    ) {
        return new SculkLogicalServerParallelRuntime(
            component,
            "26.2",
            Thread.currentThread(),
            workers,
            queueCapacity,
            Duration.ofSeconds(1).toNanos()
        );
    }
}
