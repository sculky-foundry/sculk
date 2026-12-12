package io.sculk.patcher.patch;

import io.sculk.patcher.PatcherException;

final class ArchiveExpansionBudget {
    private final int maximumEntries;
    private final long maximumExpandedBytes;
    private final String description;
    private int entries;
    private long expandedBytes;

    ArchiveExpansionBudget(
        final int maximumEntries,
        final long maximumExpandedBytes,
        final String description
    ) {
        this.maximumEntries = maximumEntries;
        this.maximumExpandedBytes = maximumExpandedBytes;
        this.description = description;
    }

    void recordArchive(final ArchiveStatistics statistics, final String archiveName) {
        try {
            this.entries = Math.addExact(this.entries, statistics.entryCount());
            this.expandedBytes = Math.addExact(this.expandedBytes, statistics.expandedBytes());
        } catch (ArithmeticException exception) {
            throw new PatcherException(
                this.description + " archive counters overflowed at " + archiveName,
                exception
            );
        }
        if (this.entries > this.maximumEntries) {
            throw new PatcherException(
                this.description
                    + " exceeds the Sculk entry-count limit at "
                    + archiveName
            );
        }
        if (this.expandedBytes > this.maximumExpandedBytes) {
            throw new PatcherException(
                this.description
                    + " exceeds the Sculk expanded-size limit at "
                    + archiveName
            );
        }
    }
}
