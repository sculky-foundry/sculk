package io.sculk.overlay.logicalserver.runtime;

import java.util.concurrent.atomic.AtomicReference;

public final class SculkAdaptiveParallelPolicy {
    static final int MINIMUM_WORKLOAD_BYTES = 64 * 1024;
    static final long MINIMUM_SAMPLE_NANOS = 50_000L;
    static final int MINIMUM_SAMPLES_PER_MODE = 6;
    static final long PROBE_INTERVAL_DECISIONS = 128L;
    // Detached copying and the owner-thread barrier require a material win before entering parallel mode.
    static final double ENTER_PARALLEL_RATIO = 0.82D;
    // Once selected, a wider exit boundary prevents mode flapping from ordinary timing noise.
    static final double STAY_PARALLEL_RATIO = 0.97D;
    static final double OUTLIER_LIMIT_FACTOR = 4.0D;
    static final double PREVIOUS_SAMPLE_WEIGHT = 0.875D;

    private final AtomicReference<MetricsSnapshot> published =
        new AtomicReference<>(MetricsSnapshot.empty());

    public synchronized boolean shouldParallelize(final int workloadBytes) {
        if (workloadBytes < 0) {
            throw new IllegalArgumentException("Adaptive parallel workload must not be negative");
        }
        MetricsSnapshot current = this.published.get();
        long decisions = Math.incrementExact(current.decisions());
        boolean parallel;
        if (workloadBytes < MINIMUM_WORKLOAD_BYTES) {
            parallel = false;
        } else if (current.serialSamples() < MINIMUM_SAMPLES_PER_MODE
            || current.parallelSamples() < MINIMUM_SAMPLES_PER_MODE) {
            parallel = current.serialAttempts() > current.parallelAttempts();
        } else {
            parallel = current.mode() == PreferredMode.PARALLEL;
            if (decisions % PROBE_INTERVAL_DECISIONS == 0L) {
                parallel = !parallel;
            }
        }
        this.published.set(current.withDecisions(decisions));
        return parallel;
    }

    public synchronized void record(
        final boolean parallel,
        final long workloadBytes,
        final long elapsedNanos
    ) {
        if (workloadBytes < 1L || elapsedNanos < 0L) {
            throw new IllegalArgumentException(
                "Adaptive parallel metrics require a positive workload and non-negative duration"
            );
        }

        MetricsSnapshot current = this.published.get();
        long serialAttempts = current.serialAttempts() + (parallel ? 0L : 1L);
        long parallelAttempts = current.parallelAttempts() + (parallel ? 1L : 0L);
        long serialBytes = Math.addExact(current.serialBytes(), parallel ? 0L : workloadBytes);
        long parallelBytes = Math.addExact(current.parallelBytes(), parallel ? workloadBytes : 0L);
        long serialNanos = Math.addExact(current.serialNanos(), parallel ? 0L : elapsedNanos);
        long parallelNanos = Math.addExact(current.parallelNanos(), parallel ? elapsedNanos : 0L);
        if (workloadBytes < MINIMUM_WORKLOAD_BYTES || elapsedNanos < MINIMUM_SAMPLE_NANOS) {
            this.published.set(new MetricsSnapshot(
                current.decisions(),
                serialAttempts,
                parallelAttempts,
                current.serialSamples(),
                current.parallelSamples(),
                serialBytes,
                parallelBytes,
                serialNanos,
                parallelNanos,
                current.serialNanosPerByte(),
                current.parallelNanosPerByte(),
                Math.incrementExact(current.ignoredSamples()),
                current.clampedOutliers(),
                current.mode()
            ));
            return;
        }

        double rawSample = elapsedNanos / (double) workloadBytes;
        double previous = parallel ? current.parallelNanosPerByte() : current.serialNanosPerByte();
        double sample = clampOutlier(previous, rawSample);
        boolean clamped = Double.compare(sample, rawSample) != 0;
        double movingAverage = updateMovingAverage(previous, sample);
        long serialSamples = current.serialSamples() + (parallel ? 0L : 1L);
        long parallelSamples = current.parallelSamples() + (parallel ? 1L : 0L);
        double serialNanosPerByte = parallel ? current.serialNanosPerByte() : movingAverage;
        double parallelNanosPerByte = parallel ? movingAverage : current.parallelNanosPerByte();
        PreferredMode mode = selectMode(
            current.mode(),
            serialSamples,
            parallelSamples,
            serialNanosPerByte,
            parallelNanosPerByte
        );
        this.published.set(new MetricsSnapshot(
            current.decisions(),
            serialAttempts,
            parallelAttempts,
            serialSamples,
            parallelSamples,
            serialBytes,
            parallelBytes,
            serialNanos,
            parallelNanos,
            serialNanosPerByte,
            parallelNanosPerByte,
            current.ignoredSamples(),
            current.clampedOutliers() + (clamped ? 1L : 0L),
            mode
        ));
    }

    public MetricsSnapshot metrics() {
        return this.published.get();
    }

    private static PreferredMode selectMode(
        final PreferredMode currentMode,
        final long serialSamples,
        final long parallelSamples,
        final double serialNanosPerByte,
        final double parallelNanosPerByte
    ) {
        if (serialSamples < MINIMUM_SAMPLES_PER_MODE || parallelSamples < MINIMUM_SAMPLES_PER_MODE) {
            return PreferredMode.PROBING;
        }
        double requiredRatio = currentMode == PreferredMode.PARALLEL
            ? STAY_PARALLEL_RATIO
            : ENTER_PARALLEL_RATIO;
        return parallelNanosPerByte <= serialNanosPerByte * requiredRatio
            ? PreferredMode.PARALLEL
            : PreferredMode.SERIAL;
    }

    private static double clampOutlier(final double current, final double sample) {
        if (Double.isNaN(current)) {
            return sample;
        }
        return Math.max(
            current / OUTLIER_LIMIT_FACTOR,
            Math.min(current * OUTLIER_LIMIT_FACTOR, sample)
        );
    }

    private static double updateMovingAverage(final double current, final double sample) {
        return Double.isNaN(current)
            ? sample
            : current * PREVIOUS_SAMPLE_WEIGHT + sample * (1.0D - PREVIOUS_SAMPLE_WEIGHT);
    }

    public enum PreferredMode {
        PROBING,
        SERIAL,
        PARALLEL
    }

    public record MetricsSnapshot(
        long decisions,
        long serialAttempts,
        long parallelAttempts,
        long serialSamples,
        long parallelSamples,
        long serialBytes,
        long parallelBytes,
        long serialNanos,
        long parallelNanos,
        double serialNanosPerByte,
        double parallelNanosPerByte,
        long ignoredSamples,
        long clampedOutliers,
        PreferredMode mode
    ) {
        private static MetricsSnapshot empty() {
            return new MetricsSnapshot(
                0L,
                0L,
                0L,
                0L,
                0L,
                0L,
                0L,
                0L,
                0L,
                Double.NaN,
                Double.NaN,
                0L,
                0L,
                PreferredMode.PROBING
            );
        }

        private MetricsSnapshot withDecisions(final long updatedDecisions) {
            return new MetricsSnapshot(
                updatedDecisions,
                this.serialAttempts,
                this.parallelAttempts,
                this.serialSamples,
                this.parallelSamples,
                this.serialBytes,
                this.parallelBytes,
                this.serialNanos,
                this.parallelNanos,
                this.serialNanosPerByte,
                this.parallelNanosPerByte,
                this.ignoredSamples,
                this.clampedOutliers,
                this.mode
            );
        }
    }
}
