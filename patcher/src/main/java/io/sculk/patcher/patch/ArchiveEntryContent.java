package io.sculk.patcher.patch;

import io.sculk.patcher.PatcherException;
import java.io.IOException;
import java.util.Objects;

public record ArchiveEntryContent(ArchiveEntrySource source, boolean directory) {
    public ArchiveEntryContent {
        Objects.requireNonNull(source, "source");
        if (directory && source.size() != 0L) {
            throw new IllegalArgumentException("Directory archive entries must have empty content");
        }
    }

    public static ArchiveEntryContent bytes(final byte[] bytes, final String description) {
        return new ArchiveEntryContent(ArchiveEntrySource.ownedBytes(bytes, description), false);
    }

    public byte[] readBytes(final long maximumBytes) {
        try {
            return this.source.readBytes(maximumBytes);
        } catch (IOException exception) {
            throw new PatcherException("Failed to materialize archive entry " + this.source.description(), exception);
        }
    }
}
