package io.sculk.patcher.patch;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.SculkFailurePolicy;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

public final class ArchiveWorkspace implements AutoCloseable {
    private final Path root;
    private final List<ArchiveIndex> indexes = new ArrayList<>();
    private final List<Path> temporaryFiles = new ArrayList<>();
    private final AtomicLong sequence = new AtomicLong();
    private boolean closed;

    private ArchiveWorkspace(final Path root) {
        this.root = root;
    }

    public static ArchiveWorkspace create(final Path parent) throws IOException {
        Path normalizedParent = Objects.requireNonNull(parent, "parent").toAbsolutePath().normalize();
        Files.createDirectories(normalizedParent);
        return new ArchiveWorkspace(Files.createTempDirectory(normalizedParent, ".sculk-archive-work-"));
    }

    public ArchiveIndex openIndex(final Path archive, final ArchiveLimits limits) throws IOException {
        this.requireOpen();
        ArchiveIndex index = ArchiveIndex.open(archive, limits);
        this.indexes.add(index);
        return index;
    }

    public Path stage(
        final ArchiveEntrySource source,
        final String suffix,
        final long maximumBytes
    ) throws IOException {
        this.requireOpen();
        Objects.requireNonNull(source, "source");
        if (source.size() < 0L || source.size() > maximumBytes) {
            throw new PatcherException(
                "Archive staging source exceeds its limit: " + source.description()
                    + " size=" + source.size() + " maximum=" + maximumBytes
            );
        }
        Path target = this.newTemporaryFile(suffix);
        try {
            try (OutputStream output = Files.newOutputStream(target, StandardOpenOption.TRUNCATE_EXISTING)) {
                source.copyTo(output);
            }
        } catch (InterruptedIOException exception) {
            Thread.currentThread().interrupt();
            throw exception;
        }
        return target;
    }

    public Path stageBytes(
        final byte[] bytes,
        final String suffix,
        final long maximumBytes
    ) throws IOException {
        this.requireOpen();
        Objects.requireNonNull(bytes, "bytes");
        if (bytes.length > maximumBytes) {
            throw new PatcherException(
                "Generated archive content exceeds its memory budget: size="
                    + bytes.length + " maximum=" + maximumBytes
            );
        }
        Path target = this.newTemporaryFile(suffix);
        Files.write(
            target,
            bytes,
            StandardOpenOption.WRITE,
            StandardOpenOption.TRUNCATE_EXISTING
        );
        return target;
    }

    public Path newTemporaryFile(final String suffix) throws IOException {
        this.requireOpen();
        String safeSuffix = suffix == null || suffix.isBlank() ? ".tmp" : suffix;
        Path target = Files.createTempFile(
            this.root,
            "entry-" + this.sequence.incrementAndGet() + "-",
            safeSuffix
        );
        this.temporaryFiles.add(target);
        return target;
    }

    Path root() {
        return this.root;
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }
        this.closed = true;
        Throwable failure = null;
        for (int index = this.indexes.size() - 1; index >= 0; index--) {
            try {
                this.indexes.get(index).close();
            } catch (Throwable cleanupFailure) {
                failure = SculkFailurePolicy.attach(failure, cleanupFailure);
            }
        }
        for (int index = this.temporaryFiles.size() - 1; index >= 0; index--) {
            try {
                Files.deleteIfExists(this.temporaryFiles.get(index));
            } catch (Throwable cleanupFailure) {
                failure = SculkFailurePolicy.attach(failure, cleanupFailure);
            }
        }
        try {
            Files.deleteIfExists(this.root);
        } catch (Throwable cleanupFailure) {
            failure = SculkFailurePolicy.attach(failure, cleanupFailure);
        }
        if (failure != null) {
            throw SculkFailurePolicy.propagate(failure, "Failed to close archive workspace " + this.root);
        }
    }

    private void requireOpen() {
        if (this.closed) {
            throw new IllegalStateException("Archive workspace is closed");
        }
    }
}
