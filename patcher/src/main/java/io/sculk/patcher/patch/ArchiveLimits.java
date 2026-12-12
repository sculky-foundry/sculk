package io.sculk.patcher.patch;

public record ArchiveLimits(
    int maximumEntries,
    long maximumCompressedBytes,
    long maximumExpandedBytes,
    long maximumEntryBytes
) {
    public ArchiveLimits {
        if (maximumEntries < 1
                || maximumCompressedBytes < 1L
                || maximumExpandedBytes < 1L
                || maximumEntryBytes < 1L) {
            throw new IllegalArgumentException("Archive limits must be positive");
        }
    }
}
