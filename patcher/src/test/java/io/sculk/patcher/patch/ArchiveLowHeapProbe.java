package io.sculk.patcher.patch;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public final class ArchiveLowHeapProbe {
    private ArchiveLowHeapProbe() {
    }

    public static void main(final String[] arguments) throws Exception {
        if (arguments.length != 1) {
            throw new IllegalArgumentException("Archive low-heap probe requires one temporary parent path");
        }
        long maximumHeap = Runtime.getRuntime().maxMemory();
        if (maximumHeap > 560L * 1024L * 1024L) {
            throw new AssertionError("Low-heap probe was not capped at approximately 512 MiB: " + maximumHeap);
        }

        Path parent = Path.of(arguments[0]).toAbsolutePath().normalize();
        Files.createDirectories(parent);
        Path workspace = Files.createTempDirectory(parent, "archive-low-heap-");
        Throwable failure = null;
        try {
            runProbe(workspace);
        } catch (Throwable caught) {
            failure = caught;
        }
        try {
            deleteTree(workspace);
        } catch (Throwable cleanupFailure) {
            if (failure == null) {
                failure = cleanupFailure;
            } else {
                failure.addSuppressed(cleanupFailure);
            }
        }
        if (failure instanceof Error error) {
            throw error;
        }
        if (failure instanceof Exception exception) {
            throw exception;
        }
    }

    private static void runProbe(final Path root) throws Exception {
        Path nestedJar = root.resolve("nested.jar");
        writeLargeJar(nestedJar, "nested/payload.bin", 160L * 1024L * 1024L, 0x17);
        Path inputJar = root.resolve("input.jar");
        try (ZipOutputStream output = new ZipOutputStream(Files.newOutputStream(inputJar))) {
            putRepeated(output, "payload/first.bin", 192L * 1024L * 1024L, 0x31);
            putRepeated(output, "payload/second.bin", 192L * 1024L * 1024L, 0x63);
            putFile(output, "libraries/nested.jar", nestedJar);
        }

        ArchiveLimits limits = new ArchiveLimits(
            100,
            1024L * 1024L * 1024L,
            1024L * 1024L * 1024L,
            256L * 1024L * 1024L
        );
        Path outputJar = root.resolve("output.jar");
        try (ArchiveWorkspace archiveWorkspace = ArchiveWorkspace.create(root)) {
            ArchiveIndex input = archiveWorkspace.openIndex(inputJar, limits);
            if (input.statistics().expandedBytes() < 384L * 1024L * 1024L) {
                throw new AssertionError("Large root workload was not created");
            }
            ArchiveEntryContent nested = input.entries().get("libraries/nested.jar");
            Path stagedNested = archiveWorkspace.stage(
                nested.source(),
                ".nested.jar",
                256L * 1024L * 1024L
            );
            ArchiveIndex nestedIndex = archiveWorkspace.openIndex(stagedNested, limits);
            if (nestedIndex.statistics().expandedBytes() != 160L * 1024L * 1024L) {
                throw new AssertionError("Large nested workload was not indexed exactly");
            }
            new DeterministicPackager().write(outputJar, new LinkedHashMap<>(input.entries()));
        }
        try (ArchiveIndex output = ArchiveIndex.open(outputJar, limits)) {
            if (output.statistics().entryCount() != 3) {
                throw new AssertionError("Low-heap output lost archive entries");
            }
        }
    }

    private static void writeLargeJar(
        final Path target,
        final String entryName,
        final long size,
        final int seed
    ) throws IOException {
        try (ZipOutputStream output = new ZipOutputStream(Files.newOutputStream(target))) {
            putRepeated(output, entryName, size, seed);
        }
    }

    private static void putRepeated(
        final ZipOutputStream output,
        final String entryName,
        final long size,
        final int seed
    ) throws IOException {
        ZipEntry entry = new ZipEntry(entryName);
        entry.setTime(0L);
        output.putNextEntry(entry);
        byte[] buffer = new byte[64 * 1024];
        for (int index = 0; index < buffer.length; index++) {
            buffer[index] = (byte) (seed + index * 13);
        }
        long remaining = size;
        while (remaining > 0L) {
            int written = (int) Math.min(buffer.length, remaining);
            output.write(buffer, 0, written);
            remaining -= written;
        }
        output.closeEntry();
    }

    private static void putFile(
        final ZipOutputStream output,
        final String entryName,
        final Path source
    ) throws IOException {
        ZipEntry entry = new ZipEntry(entryName);
        entry.setTime(0L);
        output.putNextEntry(entry);
        Files.copy(source, output);
        output.closeEntry();
    }

    private static void deleteTree(final Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }
}
