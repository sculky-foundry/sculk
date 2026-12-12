package io.sculk.patcher.patch;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.PatcherException;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class ArchiveInfrastructureJUnitTest {
    private static final ArchiveLimits GENEROUS_LIMITS =
        new ArchiveLimits(100, 128L * 1024L * 1024L, 128L * 1024L * 1024L, 64L * 1024L * 1024L);

    @TempDir
    Path tempRoot;

    @Test
    void indexesAndStreamsALargeRootAndNestedArchiveWithoutEntryByteArrays() throws Exception {
        Path nested = this.tempRoot.resolve("large-nested.jar");
        writeRepeatedEntryJar(nested, "nested/payload.bin", 16L * 1024L * 1024L, 0x39);
        Path root = this.tempRoot.resolve("large-root.jar");
        try (ZipOutputStream output = new ZipOutputStream(Files.newOutputStream(root))) {
            putRepeated(output, "root/payload.bin", 24L * 1024L * 1024L, 0x5A);
            putFile(output, "libraries/large-nested.jar", nested);
        }

        Path repacked = this.tempRoot.resolve("repacked.jar");
        try (ArchiveWorkspace workspace = ArchiveWorkspace.create(this.tempRoot)) {
            ArchiveIndex rootIndex = workspace.openIndex(root, GENEROUS_LIMITS);
            assertEquals(2, rootIndex.statistics().entryCount());
            assertEquals(
                24L * 1024L * 1024L + Files.size(nested),
                rootIndex.statistics().expandedBytes()
            );

            ArchiveEntryContent nestedEntry = rootIndex.entries().get("libraries/large-nested.jar");
            Path stagedNested = workspace.stage(nestedEntry.source(), ".nested.jar", 32L * 1024L * 1024L);
            ArchiveIndex nestedIndex = workspace.openIndex(stagedNested, GENEROUS_LIMITS);
            assertEquals(16L * 1024L * 1024L, nestedIndex.statistics().expandedBytes());

            new DeterministicPackager().write(repacked, rootIndex.entries());
        }

        try (ArchiveIndex repackedIndex = ArchiveIndex.open(repacked, GENEROUS_LIMITS)) {
            assertEquals(2, repackedIndex.statistics().entryCount());
        }
        assertNoArchiveWorkspaceResidue();
    }

    @Test
    void acceptsAnEntryAtTheLimitAndRejectsLimitPlusOneBeforeMaterialization() throws Exception {
        Path exact = this.tempRoot.resolve("exact-limit.jar");
        writeRepeatedEntryJar(exact, "payload.bin", 1024L, 0x11);
        ArchiveLimits exactLimit = new ArchiveLimits(2, 1L << 20, 1L << 20, 1024L);
        try (ArchiveIndex index = ArchiveIndex.open(exact, exactLimit)) {
            assertEquals(1024L, index.entries().get("payload.bin").source().size());
        }

        Path over = this.tempRoot.resolve("over-limit.jar");
        writeRepeatedEntryJar(over, "payload.bin", 1025L, 0x11);
        PatcherException failure = assertThrows(PatcherException.class, () -> ArchiveIndex.open(over, exactLimit));
        assertTrue(failure.getMessage().contains("per-entry limit"));
        assertTrue(failure.getMessage().contains("size=1025"));
    }

    @Test
    void memoryBudgetRejectsOversizedMaterializationBeforeOpeningTheSource() {
        AtomicBoolean opened = new AtomicBoolean();
        ArchiveEntrySource source = new ArchiveEntrySource() {
            @Override
            public long size() {
                return 1025L;
            }

            @Override
            public String description() {
                return "memory-budget fixture";
            }

            @Override
            public InputStream openStream() {
                opened.set(true);
                return InputStream.nullInputStream();
            }
        };

        PatcherException failure = assertThrows(PatcherException.class, () -> source.readBytes(1024L));

        assertTrue(failure.getMessage().contains("1024-byte memory budget"));
        assertFalse(opened.get());
    }

    @Test
    void rejectsDuplicateEntriesWhileBuildingTheBoundedIndex() throws Exception {
        Path duplicate = this.tempRoot.resolve("duplicate.jar");
        Files.write(duplicate, duplicateStoredZip("same.txt", new byte[] {1}, new byte[] {2}));

        PatcherException failure = assertThrows(
            PatcherException.class,
            () -> ArchiveIndex.open(duplicate, GENEROUS_LIMITS)
        );

        assertTrue(failure.getMessage().contains("Duplicate archive entry"));
        assertTrue(failure.getMessage().contains("same.txt"));
    }

    @Test
    void interruptionDuringStagingPreservesInterruptAndWorkspaceCleanup() throws Exception {
        ArchiveWorkspace workspace = ArchiveWorkspace.create(this.tempRoot);
        Path workspaceRoot = workspace.root();
        ArchiveEntrySource interruptedSource = new ArchiveEntrySource() {
            @Override
            public long size() {
                return 4096L;
            }

            @Override
            public String description() {
                return "interrupted fixture";
            }

            @Override
            public InputStream openStream() {
                return new InputStream() {
                    private boolean delivered;

                    @Override
                    public int read(final byte[] bytes, final int offset, final int length) throws IOException {
                        if (!this.delivered) {
                            this.delivered = true;
                            bytes[offset] = 1;
                            return 1;
                        }
                        throw new InterruptedIOException("fixture interruption");
                    }

                    @Override
                    public int read() throws IOException {
                        throw new InterruptedIOException("fixture interruption");
                    }
                };
            }
        };
        try {
            assertThrows(
                InterruptedIOException.class,
                () -> workspace.stage(interruptedSource, ".bin", 4096L)
            );
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
            workspace.close();
        }
        assertFalse(Files.exists(workspaceRoot));
        assertNoArchiveWorkspaceResidue();
    }

    @Test
    void deterministicPackagerIgnoresInputMapInsertionOrder() throws Exception {
        ArchiveEntryContent first = ArchiveEntryContent.bytes(new byte[] {1, 2, 3}, "a");
        ArchiveEntryContent second = ArchiveEntryContent.bytes(new byte[] {4, 5, 6}, "b");
        Map<String, ArchiveEntryContent> forward = new LinkedHashMap<>();
        forward.put("a.bin", first);
        forward.put("b.bin", second);
        Map<String, ArchiveEntryContent> reverse = new LinkedHashMap<>();
        reverse.put("b.bin", second);
        reverse.put("a.bin", first);
        Path firstJar = this.tempRoot.resolve("first.jar");
        Path secondJar = this.tempRoot.resolve("second.jar");

        DeterministicPackager packager = new DeterministicPackager();
        packager.write(firstJar, forward);
        packager.write(secondJar, reverse);

        assertArrayEquals(Files.readAllBytes(firstJar), Files.readAllBytes(secondJar));
        assertEquals(sha256(firstJar), sha256(secondJar));
    }

    private void assertNoArchiveWorkspaceResidue() throws IOException {
        try (var paths = Files.list(this.tempRoot)) {
            assertFalse(
                paths.anyMatch(path -> path.getFileName().toString().startsWith(".sculk-archive-work-"))
            );
        }
    }

    private static void writeRepeatedEntryJar(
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
            buffer[index] = (byte) (seed + index * 31);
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

    private static String sha256(final Path path) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream input = Files.newInputStream(path)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static byte[] duplicateStoredZip(
        final String entryName,
        final byte[] first,
        final byte[] second
    ) throws IOException {
        byte[] name = entryName.getBytes(StandardCharsets.UTF_8);
        List<CentralEntry> centralEntries = new ArrayList<>();
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (DataOutputStream data = new DataOutputStream(output)) {
            writeStoredLocalEntry(data, output, name, first, centralEntries);
            writeStoredLocalEntry(data, output, name, second, centralEntries);
            int centralOffset = output.size();
            for (CentralEntry centralEntry : centralEntries) {
                writeIntLE(data, 0x02014b50);
                writeShortLE(data, 20);
                writeShortLE(data, 20);
                writeShortLE(data, 0);
                writeShortLE(data, 0);
                writeShortLE(data, 0);
                writeShortLE(data, 0);
                writeIntLE(data, centralEntry.crc());
                writeIntLE(data, centralEntry.size());
                writeIntLE(data, centralEntry.size());
                writeShortLE(data, name.length);
                writeShortLE(data, 0);
                writeShortLE(data, 0);
                writeShortLE(data, 0);
                writeShortLE(data, 0);
                writeIntLE(data, 0);
                writeIntLE(data, centralEntry.localOffset());
                data.write(name);
            }
            int centralSize = output.size() - centralOffset;
            writeIntLE(data, 0x06054b50);
            writeShortLE(data, 0);
            writeShortLE(data, 0);
            writeShortLE(data, centralEntries.size());
            writeShortLE(data, centralEntries.size());
            writeIntLE(data, centralSize);
            writeIntLE(data, centralOffset);
            writeShortLE(data, 0);
        }
        return output.toByteArray();
    }

    private static void writeStoredLocalEntry(
        final DataOutputStream data,
        final ByteArrayOutputStream output,
        final byte[] name,
        final byte[] content,
        final List<CentralEntry> centralEntries
    ) throws IOException {
        int localOffset = output.size();
        CRC32 crc = new CRC32();
        crc.update(content);
        writeIntLE(data, 0x04034b50);
        writeShortLE(data, 20);
        writeShortLE(data, 0);
        writeShortLE(data, 0);
        writeShortLE(data, 0);
        writeShortLE(data, 0);
        writeIntLE(data, crc.getValue());
        writeIntLE(data, content.length);
        writeIntLE(data, content.length);
        writeShortLE(data, name.length);
        writeShortLE(data, 0);
        data.write(name);
        data.write(content);
        centralEntries.add(new CentralEntry(crc.getValue(), content.length, localOffset));
    }

    private static void writeShortLE(final DataOutputStream output, final long value) throws IOException {
        output.writeByte((int) value & 0xFF);
        output.writeByte((int) (value >>> 8) & 0xFF);
    }

    private static void writeIntLE(final DataOutputStream output, final long value) throws IOException {
        output.writeByte((int) value & 0xFF);
        output.writeByte((int) (value >>> 8) & 0xFF);
        output.writeByte((int) (value >>> 16) & 0xFF);
        output.writeByte((int) (value >>> 24) & 0xFF);
    }

    private record CentralEntry(long crc, long size, long localOffset) {
    }
}
