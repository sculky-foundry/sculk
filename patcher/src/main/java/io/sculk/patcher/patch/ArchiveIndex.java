package io.sculk.patcher.patch;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.SculkFailurePolicy;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public final class ArchiveIndex implements AutoCloseable {
    private final Path archive;
    private final ZipFile zipFile;
    private final Map<String, ArchiveEntryContent> entries;
    private final ArchiveStatistics statistics;

    private ArchiveIndex(
        final Path archive,
        final ZipFile zipFile,
        final Map<String, ArchiveEntryContent> entries,
        final ArchiveStatistics statistics
    ) {
        this.archive = archive;
        this.zipFile = zipFile;
        this.entries = entries;
        this.statistics = statistics;
    }

    public static ArchiveIndex open(final Path archivePath, final ArchiveLimits limits) throws IOException {
        Path archive = Objects.requireNonNull(archivePath, "archivePath").toAbsolutePath().normalize();
        Objects.requireNonNull(limits, "limits");
        if (!Files.isRegularFile(archive)) {
            throw new PatcherException("Archive index input is not a regular file: " + archive);
        }
        long archiveBytes = Files.size(archive);
        if (archiveBytes <= 0L || archiveBytes > limits.maximumCompressedBytes()) {
            throw new PatcherException(
                "Archive compressed size is outside the configured limit: " + archive
                    + " size=" + archiveBytes
                    + " maximum=" + limits.maximumCompressedBytes()
            );
        }

        ZipFile zipFile = new ZipFile(archive.toFile());
        Throwable failure = null;
        try {
            LinkedHashMap<String, ArchiveEntryContent> entries = new LinkedHashMap<>();
            long compressedBytes = 0L;
            long expandedBytes = 0L;
            int entryCount = 0;
            Enumeration<? extends ZipEntry> enumeration = zipFile.entries();
            while (enumeration.hasMoreElements()) {
                ZipEntry entry = enumeration.nextElement();
                String entryName = entry.getName();
                validateEntryName(entryName, archive);
                if (entries.containsKey(entryName)) {
                    throw new PatcherException("Duplicate archive entry in " + archive + ": " + entryName);
                }
                entryCount = Math.incrementExact(entryCount);
                if (entryCount > limits.maximumEntries()) {
                    throw new PatcherException(
                        "Archive exceeds the entry-count limit in " + archive + " at " + entryName
                    );
                }

                long expandedSize = entry.getSize();
                long compressedSize = entry.getCompressedSize();
                if (expandedSize < 0L || compressedSize < 0L) {
                    throw new PatcherException("Archive entry has unknown size in " + archive + ": " + entryName);
                }
                if (expandedSize > limits.maximumEntryBytes()) {
                    throw new PatcherException(
                        "Archive entry exceeds the per-entry limit in " + archive + ": "
                            + entryName + " size=" + expandedSize
                    );
                }
                compressedBytes = Math.addExact(compressedBytes, compressedSize);
                expandedBytes = Math.addExact(expandedBytes, expandedSize);
                if (compressedBytes > limits.maximumCompressedBytes()) {
                    throw new PatcherException(
                        "Archive exceeds the compressed-entry-size limit in " + archive + " at " + entryName
                    );
                }
                if (expandedBytes > limits.maximumExpandedBytes()) {
                    throw new PatcherException(
                        "Archive exceeds the expanded-size limit in " + archive + " at " + entryName
                    );
                }

                ArchiveEntrySource source = new ZipArchiveEntrySource(zipFile, entry, archive, expandedSize);
                entries.put(entryName, new ArchiveEntryContent(source, entry.isDirectory()));
            }
            return new ArchiveIndex(
                archive,
                zipFile,
                Collections.unmodifiableMap(entries),
                new ArchiveStatistics(entryCount, compressedBytes, expandedBytes)
            );
        } catch (Throwable caught) {
            failure = caught;
        }
        try {
            zipFile.close();
        } catch (Throwable cleanupFailure) {
            failure = SculkFailurePolicy.attach(failure, cleanupFailure);
        }
        throw SculkFailurePolicy.propagate(failure, "Failed to index archive " + archive);
    }

    public Path archive() {
        return this.archive;
    }

    public Map<String, ArchiveEntryContent> entries() {
        return this.entries;
    }

    public ArchiveStatistics statistics() {
        return this.statistics;
    }

    @Override
    public void close() throws IOException {
        this.zipFile.close();
    }

    private static void validateEntryName(final String entryName, final Path archive) {
        if (entryName == null
                || entryName.isBlank()
                || entryName.startsWith("/")
                || entryName.startsWith("\\")
                || entryName.contains("\\")
                || entryName.indexOf('\0') >= 0) {
            throw new PatcherException("Unsafe archive entry in " + archive + ": " + entryName);
        }
        for (String segment : entryName.split("/", -1)) {
            if (segment.equals(".") || segment.equals("..")) {
                throw new PatcherException("Unsafe archive entry traversal in " + archive + ": " + entryName);
            }
        }
    }

    private static final class ZipArchiveEntrySource implements ArchiveEntrySource {
        private final ZipFile zipFile;
        private final ZipEntry entry;
        private final String description;
        private final long size;

        private ZipArchiveEntrySource(
            final ZipFile zipFile,
            final ZipEntry entry,
            final Path archive,
            final long size
        ) {
            this.zipFile = zipFile;
            this.entry = entry;
            this.description = archive + "!/" + entry.getName();
            this.size = size;
        }

        @Override
        public long size() {
            return this.size;
        }

        @Override
        public String description() {
            return this.description;
        }

        @Override
        public InputStream openStream() throws IOException {
            return this.zipFile.getInputStream(this.entry);
        }
    }
}
