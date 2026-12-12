package io.sculk.patcher.patch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.io.WorkspacePathValidator;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Tag("unit")
@Timeout(value = 10, unit = TimeUnit.SECONDS)
final class LocalRuntimePublicationStoreJUnitTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void preservesRuntimeSetAndClientLayoutsAndDurableRecordPaths() throws Exception {
        Path runtimeRoot = Files.createDirectories(
            this.temporaryDirectory.resolve("runtime")
        );
        LocalRuntimePublicationStore store = new LocalRuntimePublicationStore(
            new WorkspacePathValidator()
        );
        LocalRuntimePublicationStore.PublicationPaths runtimeSet = store.paths(
            runtimeRoot,
            "26.2",
            LocalRuntimePublicationRecord.Kind.RUNTIME_SET,
            "runtime-transaction"
        );
        LocalRuntimePublicationStore.PublicationPaths client = store.paths(
            runtimeRoot,
            "26.2",
            LocalRuntimePublicationRecord.Kind.CLIENT,
            "client-transaction"
        );
        Path transactionsRoot = runtimeRoot.resolve("_");

        assertEquals(runtimeRoot.resolve("26.2"), runtimeSet.targetDirectory());
        assertEquals(
            transactionsRoot.resolve("runtime-transaction"),
            runtimeSet.transactionRoot()
        );
        assertEquals(runtimeSet.transactionRoot().resolve("version"), runtimeSet.stagedDirectory());
        assertEquals(
            runtimeSet.transactionRoot().resolve("previous-version"),
            runtimeSet.previousDirectory()
        );
        assertEquals(
            runtimeSet.transactionRoot().resolve("transaction-metadata.json"),
            runtimeSet.metadata()
        );
        assertEquals(
            transactionsRoot.resolve(Path.of("reports", "runtime-transaction.json")),
            runtimeSet.report()
        );
        assertEquals(runtimeRoot.resolve(Path.of("26.2", "client")), client.targetDirectory());
        assertEquals(client.transactionRoot().resolve("client"), client.stagedDirectory());
        assertEquals(
            client.transactionRoot().resolve("previous-client"),
            client.previousDirectory()
        );

        LocalRuntimePublicationRecord record = record();
        store.writeMetadata(runtimeSet, record);
        store.writeReport(runtimeSet, record);

        assertEquals(record, LocalRuntimePublicationRecord.read(runtimeSet.metadata()));
        assertEquals(record, LocalRuntimePublicationRecord.read(runtimeSet.report()));
        assertNoTemporarySiblings(runtimeSet.metadata().getParent());
        assertNoTemporarySiblings(runtimeSet.report().getParent());
    }

    @Test
    void copiesMovesAndDeletesOnlyWithinTheOwnedBoundary() throws Exception {
        Path runtimeRoot = Files.createDirectories(
            this.temporaryDirectory.resolve("runtime-operations")
        );
        Path source = Files.createDirectories(runtimeRoot.resolve(Path.of("source", "nested")))
            .getParent();
        Files.writeString(source.resolve(Path.of("nested", "runtime.txt")), "runtime");
        Path copied = runtimeRoot.resolve("copied");
        Path moved = runtimeRoot.resolve("moved");
        Path outside = Files.writeString(this.temporaryDirectory.resolve("outside.txt"), "keep");
        LocalRuntimePublicationStore store = new LocalRuntimePublicationStore(
            new WorkspacePathValidator()
        );

        store.copyDirectoryTree(runtimeRoot, source, copied);
        assertEquals("runtime", Files.readString(copied.resolve(Path.of("nested", "runtime.txt"))));

        store.moveWithoutReplacement(runtimeRoot, copied, moved);
        assertFalse(Files.exists(copied));
        assertTrue(Files.isRegularFile(moved.resolve(Path.of("nested", "runtime.txt"))));

        store.deleteDirectoryTree(runtimeRoot, moved);
        assertFalse(Files.exists(moved));

        assertThrows(
            PatcherException.class,
            () -> store.moveWithoutReplacement(runtimeRoot, outside, runtimeRoot.resolve("escaped"))
        );
        assertThrows(
            PatcherException.class,
            () -> store.deleteDirectoryTree(runtimeRoot, outside)
        );
        assertThrows(
            PatcherException.class,
            () -> store.paths(
                runtimeRoot,
                "26.2",
                LocalRuntimePublicationRecord.Kind.CLIENT,
                "../escaped-transaction"
            )
        );
        assertEquals("keep", Files.readString(outside));
    }

    private static LocalRuntimePublicationRecord record() {
        return new LocalRuntimePublicationRecord(
            "runtime-transaction",
            LocalRuntimePublicationRecord.Kind.RUNTIME_SET,
            "STAGED",
            "26.2",
            "26.2",
            false,
            Optional.of("0".repeat(64)),
            Instant.parse("2026-08-13T12:00:00Z"),
            Optional.empty(),
            List.of("STAGING_VALIDATED"),
            Optional.empty()
        );
    }

    private static void assertNoTemporarySiblings(final Path directory) throws Exception {
        try (Stream<Path> children = Files.list(directory)) {
            assertFalse(children.anyMatch(path -> path.getFileName().toString().endsWith(".tmp")));
        }
    }
}
