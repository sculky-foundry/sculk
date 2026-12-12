package io.sculk.patcher.patch;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.SculkFailurePolicy;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

public final class RuntimeClassFileVersionVerifier {
    public static final int MINECRAFT_RUNTIME_JAVA_RELEASE = 25;
    public static final int MAXIMUM_CLASS_FILE_MAJOR_VERSION = MINECRAFT_RUNTIME_JAVA_RELEASE + 44;

    private static final String DIAGNOSTIC_CODE = "SCULK-CLASSFILE-001";
    private static final int BUFFER_SIZE = 64 * 1024;
    private static final int MAXIMUM_ARCHIVE_DEPTH = 8;
    private static final long MAXIMUM_ENTRY_BYTES = 512L * 1024L * 1024L;
    private static final long MAXIMUM_EXPANDED_BYTES = 4L * 1024L * 1024L * 1024L;
    private static final long MAXIMUM_ENTRIES = 250_000L;

    public RuntimeClassFileVersionVerificationResult verify(final Path runtimeJar) {
        if (runtimeJar == null) {
            throw new IllegalArgumentException("Runtime jar is required for class-file verification");
        }
        Path archive = runtimeJar.toAbsolutePath().normalize();
        if (!Files.isRegularFile(archive)) {
            throw new PatcherException(DIAGNOSTIC_CODE + " Runtime jar does not exist: " + archive);
        }

        List<Path> temporaryArchives = new ArrayList<>();
        VerificationBudget budget = new VerificationBudget();
        Throwable failure = null;
        try {
            this.verifyArchive(archive, archive.getFileName().toString(), 0, budget, temporaryArchives);
        } catch (Throwable caught) {
            failure = caught;
        }
        for (int index = temporaryArchives.size() - 1; index >= 0; index--) {
            try {
                Files.deleteIfExists(temporaryArchives.get(index));
            } catch (Throwable cleanupFailure) {
                failure = SculkFailurePolicy.attach(failure, cleanupFailure);
            }
        }
        if (failure != null) {
            throw SculkFailurePolicy.propagate(
                failure,
                DIAGNOSTIC_CODE + " Failed to verify runtime class-file versions in " + archive
            );
        }
        return budget.result();
    }

    private void verifyArchive(
        final Path archive,
        final String scope,
        final int depth,
        final VerificationBudget budget,
        final List<Path> temporaryArchives
    ) throws IOException {
        if (depth > MAXIMUM_ARCHIVE_DEPTH) {
            throw new PatcherException(
                DIAGNOSTIC_CODE + " Nested archive depth exceeds " + MAXIMUM_ARCHIVE_DEPTH + " at " + scope
            );
        }
        budget.recordArchive();
        Set<String> entryNames = new HashSet<>();
        try (
            InputStream fileInput = Files.newInputStream(archive);
            ZipInputStream archiveInput = new ZipInputStream(fileInput)
        ) {
            ZipEntry entry;
            while ((entry = archiveInput.getNextEntry()) != null) {
                String entryName = entry.getName();
                if (!entryNames.add(entryName)) {
                    throw new PatcherException(DIAGNOSTIC_CODE + " Duplicate archive entry: " + scope + "!/" + entryName);
                }
                budget.recordEntry(scope, entryName);
                if (entry.isDirectory()) {
                    archiveInput.closeEntry();
                    continue;
                }
                String entryScope = scope + "!/" + entryName;
                if (entryName.endsWith(".class")) {
                    this.verifyClassEntry(archiveInput, entryScope, budget);
                } else if (entryName.toLowerCase(Locale.ROOT).endsWith(".jar")) {
                    Path nestedArchive = Files.createTempFile(
                        archive.getParent(),
                        ".sculk-classfile-gate-",
                        ".jar"
                    );
                    temporaryArchives.add(nestedArchive);
                    this.copyEntry(archiveInput, nestedArchive, entryScope, budget);
                    this.verifyArchive(nestedArchive, entryScope, depth + 1, budget, temporaryArchives);
                } else {
                    this.drainEntry(archiveInput, entryScope, budget, 0L);
                }
                archiveInput.closeEntry();
            }
        }
    }

    private void verifyClassEntry(
        final InputStream input,
        final String scope,
        final VerificationBudget budget
    ) throws IOException {
        byte[] header = new byte[8];
        int offset = 0;
        while (offset < header.length) {
            int read = input.read(header, offset, header.length - offset);
            if (read == -1) {
                throw new PatcherException(DIAGNOSTIC_CODE + " Truncated class-file header: " + scope);
            }
            if (read == 0) {
                int single = input.read();
                if (single == -1) {
                    throw new PatcherException(DIAGNOSTIC_CODE + " Truncated class-file header: " + scope);
                }
                header[offset++] = (byte) single;
                budget.recordExpandedBytes(1L, scope);
            } else {
                offset += read;
                budget.recordExpandedBytes(read, scope);
            }
        }
        if (header[0] != (byte) 0xCA
                || header[1] != (byte) 0xFE
                || header[2] != (byte) 0xBA
                || header[3] != (byte) 0xBE) {
            throw new PatcherException(DIAGNOSTIC_CODE + " Invalid class-file magic: " + scope);
        }

        int majorVersion = Byte.toUnsignedInt(header[6]) << 8 | Byte.toUnsignedInt(header[7]);
        budget.recordClass(majorVersion);
        if (majorVersion > MAXIMUM_CLASS_FILE_MAJOR_VERSION) {
            throw new PatcherException(
                DIAGNOSTIC_CODE + " Runtime class exceeds Java " + MINECRAFT_RUNTIME_JAVA_RELEASE
                    + " bytecode: " + scope
                    + " major=" + majorVersion
                    + " maximum=" + MAXIMUM_CLASS_FILE_MAJOR_VERSION
            );
        }
        this.drainEntry(input, scope, budget, header.length);
    }

    private void copyEntry(
        final InputStream input,
        final Path target,
        final String scope,
        final VerificationBudget budget
    ) throws IOException {
        try (OutputStream output = Files.newOutputStream(target, StandardOpenOption.TRUNCATE_EXISTING)) {
            byte[] buffer = new byte[BUFFER_SIZE];
            long entryBytes = 0L;
            int read;
            while ((read = input.read(buffer)) != -1) {
                if (read == 0) {
                    int single = input.read();
                    if (single == -1) {
                        break;
                    }
                    output.write(single);
                    entryBytes++;
                    budget.recordExpandedBytes(1L, scope);
                } else {
                    output.write(buffer, 0, read);
                    entryBytes += read;
                    budget.recordExpandedBytes(read, scope);
                }
                requireEntryWithinLimit(entryBytes, scope);
            }
        }
    }

    private void drainEntry(
        final InputStream input,
        final String scope,
        final VerificationBudget budget,
        final long initialBytes
    ) throws IOException {
        byte[] buffer = new byte[BUFFER_SIZE];
        long entryBytes = initialBytes;
        int read;
        while ((read = input.read(buffer)) != -1) {
            if (read == 0) {
                int single = input.read();
                if (single == -1) {
                    break;
                }
                entryBytes++;
                budget.recordExpandedBytes(1L, scope);
            } else {
                entryBytes += read;
                budget.recordExpandedBytes(read, scope);
            }
            requireEntryWithinLimit(entryBytes, scope);
        }
    }

    private static void requireEntryWithinLimit(final long entryBytes, final String scope) {
        if (entryBytes > MAXIMUM_ENTRY_BYTES) {
            throw new PatcherException(
                DIAGNOSTIC_CODE + " Archive entry exceeds " + MAXIMUM_ENTRY_BYTES + " expanded bytes: " + scope
            );
        }
    }

    private static final class VerificationBudget {
        private int archiveCount;
        private long entryCount;
        private long classCount;
        private long expandedBytes;
        private int maximumMajorVersion;

        private void recordArchive() {
            this.archiveCount++;
        }

        private void recordEntry(final String scope, final String entryName) {
            this.entryCount++;
            if (this.entryCount > MAXIMUM_ENTRIES) {
                throw new PatcherException(
                    DIAGNOSTIC_CODE + " Runtime exceeds " + MAXIMUM_ENTRIES
                        + " archive entries while scanning " + scope + "!/" + entryName
                );
            }
        }

        private void recordExpandedBytes(final long bytes, final String scope) {
            try {
                this.expandedBytes = Math.addExact(this.expandedBytes, bytes);
            } catch (ArithmeticException exception) {
                throw new PatcherException(DIAGNOSTIC_CODE + " Expanded-byte counter overflow at " + scope, exception);
            }
            if (this.expandedBytes > MAXIMUM_EXPANDED_BYTES) {
                throw new PatcherException(
                    DIAGNOSTIC_CODE + " Runtime exceeds " + MAXIMUM_EXPANDED_BYTES
                        + " recursively expanded bytes at " + scope
                );
            }
        }

        private void recordClass(final int majorVersion) {
            this.classCount++;
            this.maximumMajorVersion = Math.max(this.maximumMajorVersion, majorVersion);
        }

        private RuntimeClassFileVersionVerificationResult result() {
            return new RuntimeClassFileVersionVerificationResult(
                this.archiveCount,
                this.entryCount,
                this.classCount,
                this.maximumMajorVersion
            );
        }
    }
}
