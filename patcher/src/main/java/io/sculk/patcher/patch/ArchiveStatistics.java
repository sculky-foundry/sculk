package io.sculk.patcher.patch;

public record ArchiveStatistics(int entryCount, long compressedBytes, long expandedBytes) {
    public ArchiveStatistics {
        if (entryCount < 0 || compressedBytes < 0L || expandedBytes < 0L) {
            throw new IllegalArgumentException("Archive statistics must not be negative");
        }
    }
}
