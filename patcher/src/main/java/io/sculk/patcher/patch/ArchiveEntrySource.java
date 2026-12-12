package io.sculk.patcher.patch;

import io.sculk.patcher.PatcherException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

public interface ArchiveEntrySource {
    long size();

    String description();

    InputStream openStream() throws IOException;

    default byte[] readBytes(final long maximumBytes) throws IOException {
        long expectedSize = this.size();
        if (maximumBytes < 0L || expectedSize < 0L || expectedSize > maximumBytes || expectedSize > Integer.MAX_VALUE) {
            throw new PatcherException(
                "Archive entry cannot be materialized within the " + maximumBytes + "-byte memory budget: "
                    + this.description() + " size=" + expectedSize
            );
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream((int) expectedSize);
        try (InputStream input = this.openStream()) {
            this.copyExactly(input, output, expectedSize);
        }
        return output.toByteArray();
    }

    default void copyTo(final OutputStream output) throws IOException {
        Objects.requireNonNull(output, "output");
        try (InputStream input = this.openStream()) {
            this.copyExactly(input, output, this.size());
        }
    }

    private void copyExactly(
        final InputStream input,
        final OutputStream output,
        final long expectedSize
    ) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        long copied = 0L;
        int read;
        while ((read = input.read(buffer)) != -1) {
            if (read == 0) {
                int single = input.read();
                if (single == -1) {
                    break;
                }
                output.write(single);
                copied++;
            } else {
                output.write(buffer, 0, read);
                copied += read;
            }
            if (copied > expectedSize) {
                throw new PatcherException(
                    "Archive entry grew while being read: " + this.description()
                        + " expected=" + expectedSize + " observed-more-than=" + copied
                );
            }
        }
        if (copied != expectedSize) {
            throw new PatcherException(
                "Archive entry size changed while being read: " + this.description()
                    + " expected=" + expectedSize + " observed=" + copied
            );
        }
    }

    static ArchiveEntrySource ownedBytes(final byte[] bytes, final String description) {
        Objects.requireNonNull(bytes, "bytes");
        String sourceDescription = requireDescription(description);
        return new ArchiveEntrySource() {
            @Override
            public long size() {
                return bytes.length;
            }

            @Override
            public String description() {
                return sourceDescription;
            }

            @Override
            public InputStream openStream() {
                return new ByteArrayInputStream(bytes);
            }

            @Override
            public byte[] readBytes(final long maximumBytes) {
                if (bytes.length > maximumBytes) {
                    throw new PatcherException(
                        "Archive entry cannot be materialized within the " + maximumBytes + "-byte memory budget: "
                            + sourceDescription + " size=" + bytes.length
                    );
                }
                return bytes;
            }
        };
    }

    static ArchiveEntrySource file(final Path path, final String description) throws IOException {
        Path source = Objects.requireNonNull(path, "path").toAbsolutePath().normalize();
        String sourceDescription = requireDescription(description);
        long expectedSize = Files.size(source);
        if (!Files.isRegularFile(source) || expectedSize < 0L) {
            throw new PatcherException("Archive entry source is not a regular file: " + source);
        }
        return new ArchiveEntrySource() {
            @Override
            public long size() {
                return expectedSize;
            }

            @Override
            public String description() {
                return sourceDescription;
            }

            @Override
            public InputStream openStream() throws IOException {
                long currentSize = Files.size(source);
                if (!Files.isRegularFile(source) || currentSize != expectedSize) {
                    throw new PatcherException(
                        "Archive entry source changed before read: " + sourceDescription
                            + " expected-size=" + expectedSize + " current-size=" + currentSize
                    );
                }
                return Files.newInputStream(source);
            }
        };
    }

    private static String requireDescription(final String description) {
        if (description == null || description.isBlank()) {
            throw new IllegalArgumentException("Archive entry source description must not be blank");
        }
        return description;
    }
}
