package io.sculk.overlay.logicalserver.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

final class SculkAdaptiveParallelPolicyJUnitTest {
    private static final int WORKLOAD = SculkAdaptiveParallelPolicy.MINIMUM_WORKLOAD_BYTES;

    @Test
    void requiresMinimumWorkloadDurationAndSamples() {
        SculkAdaptiveParallelPolicy policy = new SculkAdaptiveParallelPolicy();

        assertFalse(policy.shouldParallelize(WORKLOAD - 1));
        policy.record(false, WORKLOAD - 1, 1_000_000L);
        policy.record(false, WORKLOAD, SculkAdaptiveParallelPolicy.MINIMUM_SAMPLE_NANOS - 1L);

        SculkAdaptiveParallelPolicy.MetricsSnapshot metrics = policy.metrics();
        assertEquals(2L, metrics.ignoredSamples());
        assertEquals(0L, metrics.serialSamples());
        assertEquals(SculkAdaptiveParallelPolicy.PreferredMode.PROBING, metrics.mode());
    }

    @Test
    void entersParallelOnlyForAMaterialMeasuredAdvantage() {
        SculkAdaptiveParallelPolicy policy = measuredPolicy(100.0D, 81.0D);

        assertEquals(SculkAdaptiveParallelPolicy.PreferredMode.PARALLEL, policy.metrics().mode());
        assertTrue(policy.shouldParallelize(WORKLOAD));

        SculkAdaptiveParallelPolicy marginal = measuredPolicy(100.0D, 83.0D);
        assertEquals(SculkAdaptiveParallelPolicy.PreferredMode.SERIAL, marginal.metrics().mode());
        assertFalse(marginal.shouldParallelize(WORKLOAD));
    }

    @Test
    void hysteresisPreventsFlappingButEventuallyLeavesParallelMode() {
        SculkAdaptiveParallelPolicy policy = measuredPolicy(100.0D, 80.0D);
        assertEquals(SculkAdaptiveParallelPolicy.PreferredMode.PARALLEL, policy.metrics().mode());

        for (int sample = 0; sample < 8; sample++) {
            recordNanosPerByte(policy, true, 95.0D);
        }
        assertEquals(SculkAdaptiveParallelPolicy.PreferredMode.PARALLEL, policy.metrics().mode());

        for (int sample = 0; sample < 24; sample++) {
            recordNanosPerByte(policy, true, 130.0D);
        }
        assertEquals(SculkAdaptiveParallelPolicy.PreferredMode.SERIAL, policy.metrics().mode());
    }

    @Test
    void clampsTimingOutliersBeforeUpdatingTheMovingAverage() {
        SculkAdaptiveParallelPolicy policy = new SculkAdaptiveParallelPolicy();
        recordNanosPerByte(policy, false, 100.0D);
        recordNanosPerByte(policy, false, 10_000.0D);

        assertEquals(137.5D, policy.metrics().serialNanosPerByte(), 0.0001D);
        assertEquals(1L, policy.metrics().clampedOutliers());
    }

    @Test
    void publishedMetricsAreImmutableSnapshots() {
        SculkAdaptiveParallelPolicy policy = new SculkAdaptiveParallelPolicy();
        SculkAdaptiveParallelPolicy.MetricsSnapshot before = policy.metrics();
        recordNanosPerByte(policy, false, 100.0D);
        SculkAdaptiveParallelPolicy.MetricsSnapshot after = policy.metrics();

        assertEquals(0L, before.serialAttempts());
        assertEquals(1L, after.serialAttempts());
        assertFalse(before == after);
    }

    private static SculkAdaptiveParallelPolicy measuredPolicy(
        final double serialNanosPerByte,
        final double parallelNanosPerByte
    ) {
        SculkAdaptiveParallelPolicy policy = new SculkAdaptiveParallelPolicy();
        for (int sample = 0; sample < SculkAdaptiveParallelPolicy.MINIMUM_SAMPLES_PER_MODE; sample++) {
            recordNanosPerByte(policy, false, serialNanosPerByte);
            recordNanosPerByte(policy, true, parallelNanosPerByte);
        }
        return policy;
    }

    private static void recordNanosPerByte(
        final SculkAdaptiveParallelPolicy policy,
        final boolean parallel,
        final double nanosPerByte
    ) {
        policy.record(parallel, WORKLOAD, Math.round(WORKLOAD * nanosPerByte));
    }
}
