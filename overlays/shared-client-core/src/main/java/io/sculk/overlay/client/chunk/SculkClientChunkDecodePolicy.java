package io.sculk.overlay.client.chunk;

public final class SculkClientChunkDecodePolicy {
    static final long MEBIBYTE = 1024L * 1024L;
    static final long MINIMUM_BUDGET_BYTES = 8L * MEBIBYTE;
    static final long MAXIMUM_BUDGET_BYTES = 64L * MEBIBYTE;
    static final long MINIMUM_PACKET_RESERVATION_BYTES = 256L * 1024L;
    static final long MINIMUM_HEAP_HEADROOM_BYTES = 64L * MEBIBYTE;
    static final long MAXIMUM_HEAP_HEADROOM_BYTES = 512L * MEBIBYTE;
    static final int MAXIMUM_WORKERS = 4;
    static final int MAXIMUM_SECTION_COUNT = 1024;
    static final int FAILURE_WINDOW_ATTEMPTS = 32;
    static final int FAILURE_THRESHOLD = 3;

    private SculkClientChunkDecodePolicy() {
    }

    public static int workerCount(final int availableProcessors) {
        int processors = Math.max(1, availableProcessors);
        return Math.max(1, Math.min(MAXIMUM_WORKERS, processors / 4));
    }

    public static int maximumInFlight(final int workerCount) {
        return Math.max(8, Math.max(1, workerCount) * 8);
    }

    public static int executorQueueCapacity(final int workerCount) {
        return Math.max(4, Math.max(1, workerCount) * 4);
    }

    public static long memoryBudgetBytes(final long maximumHeapBytes) {
        long proportional = Math.max(0L, maximumHeapBytes) / 128L;
        return Math.max(MINIMUM_BUDGET_BYTES, Math.min(MAXIMUM_BUDGET_BYTES, proportional));
    }

    public static long reservationBytes(final int packetPayloadBytes) {
        if (packetPayloadBytes < 0) {
            throw new IllegalArgumentException("Packet payload size must not be negative");
        }
        long expandedEstimate = Math.multiplyExact((long) packetPayloadBytes, 8L);
        return Math.max(MINIMUM_PACKET_RESERVATION_BYTES, expandedEstimate);
    }

    public static long minimumHeapHeadroomBytes(final long maximumHeapBytes) {
        long proportional = Math.max(0L, maximumHeapBytes) / 8L;
        return Math.max(
            MINIMUM_HEAP_HEADROOM_BYTES,
            Math.min(MAXIMUM_HEAP_HEADROOM_BYTES, proportional)
        );
    }

    public static boolean hasHeapHeadroom(
        final long maximumHeapBytes,
        final long committedHeapBytes,
        final long freeCommittedHeapBytes,
        final long reservationBytes
    ) {
        if (maximumHeapBytes < 0L
            || committedHeapBytes < 0L
            || freeCommittedHeapBytes < 0L
            || reservationBytes < 0L) {
            throw new IllegalArgumentException("Heap and reservation values must not be negative");
        }
        long usedHeapBytes = Math.max(0L, committedHeapBytes - freeCommittedHeapBytes);
        long availableHeapBytes = Math.max(0L, maximumHeapBytes - usedHeapBytes);
        return reservationBytes <= availableHeapBytes
            && availableHeapBytes - reservationBytes >= minimumHeapHeadroomBytes(maximumHeapBytes);
    }

    public static int maximumSectionCount() {
        return MAXIMUM_SECTION_COUNT;
    }

    public static int failureWindowAttempts() {
        return FAILURE_WINDOW_ATTEMPTS;
    }

    public static int failureThreshold() {
        return FAILURE_THRESHOLD;
    }
}
