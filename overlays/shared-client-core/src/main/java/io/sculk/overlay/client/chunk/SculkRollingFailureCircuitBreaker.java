package io.sculk.overlay.client.chunk;

public final class SculkRollingFailureCircuitBreaker {
    private final boolean[] failureWindow;
    private final int failureThreshold;

    private int nextIndex;
    private int sampleCount;
    private int failureCount;
    private boolean open;

    public SculkRollingFailureCircuitBreaker(
        final int windowSize,
        final int failureThreshold
    ) {
        if (windowSize <= 0) {
            throw new IllegalArgumentException("Failure window size must be positive");
        }
        if (failureThreshold <= 0 || failureThreshold > windowSize) {
            throw new IllegalArgumentException("Failure threshold must be within the rolling window");
        }
        this.failureWindow = new boolean[windowSize];
        this.failureThreshold = failureThreshold;
    }

    public synchronized boolean recordSuccess() {
        return this.record(false);
    }

    public synchronized boolean recordFailure() {
        return this.record(true);
    }

    public synchronized boolean tripImmediately() {
        this.open = true;
        return true;
    }

    public synchronized Snapshot snapshot() {
        return new Snapshot(
            this.open,
            this.sampleCount,
            this.failureCount,
            this.failureWindow.length,
            this.failureThreshold
        );
    }

    private boolean record(final boolean failure) {
        if (this.open) {
            return true;
        }
        if (this.sampleCount == this.failureWindow.length && this.failureWindow[this.nextIndex]) {
            this.failureCount--;
        }
        this.failureWindow[this.nextIndex] = failure;
        if (failure) {
            this.failureCount++;
        }
        this.nextIndex = (this.nextIndex + 1) % this.failureWindow.length;
        this.sampleCount = Math.min(this.sampleCount + 1, this.failureWindow.length);
        if (this.failureCount >= this.failureThreshold) {
            this.open = true;
        }
        return this.open;
    }

    public record Snapshot(
        boolean open,
        int sampleCount,
        int failureCount,
        int windowSize,
        int failureThreshold
    ) {
    }
}
