package io.sculk.patcher.launcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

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
final class LauncherTransactionStoreJUnitTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void preservesTheOwnedTransactionLayoutAndDurableRecordPaths() throws Exception {
        Path minecraft = Files.createDirectories(this.temporaryDirectory.resolve(".minecraft"));
        LauncherProfilePlan plan = plan(minecraft);
        LauncherTransactionStore store = new LauncherTransactionStore(
            new WorkspacePathValidator()
        );
        LauncherTransactionStore.TransactionPaths paths = store.transactionPaths(
            plan,
            "transaction-1"
        );
        Path transactionRoot = minecraft.resolve(Path.of(
            ".sculk",
            "launcher-transactions"
        ));

        assertEquals(
            transactionRoot.resolve(Path.of("active", "transaction-1")),
            paths.activeRoot()
        );
        assertEquals(paths.activeRoot().resolve("version.jar"), paths.stagedJar());
        assertEquals(paths.activeRoot().resolve("version.json"), paths.stagedVersionJson());
        assertEquals(
            paths.activeRoot().resolve("launcher_profiles.updated.json"),
            paths.stagedProfiles()
        );
        assertEquals(
            paths.activeRoot().resolve("source-launcher_profiles.json"),
            paths.sourceProfiles()
        );
        assertEquals(
            paths.activeRoot().resolve("transaction-metadata.json"),
            paths.metadata()
        );
        assertEquals(
            paths.activeRoot().resolve("version-directory"),
            paths.stagedVersionDirectory()
        );
        assertEquals(
            paths.activeRoot().resolve("previous-version-directory"),
            paths.previousVersionDirectory()
        );
        assertEquals(
            transactionRoot.resolve(Path.of("reports", "transaction-1.json")),
            paths.report()
        );

        store.prepareDirectories(plan, paths);
        LauncherInstallTransactionRecord record = record();
        store.writeMetadata(paths, record);
        store.writeReport(paths, record);

        assertEquals(record, LauncherInstallTransactionRecord.read(paths.metadata()));
        assertEquals(record, LauncherInstallTransactionRecord.read(paths.report()));
        try (Stream<Path> children = Files.list(paths.activeRoot())) {
            assertFalse(children.anyMatch(path -> path.getFileName().toString().endsWith(".tmp")));
        }
    }

    @Test
    void refusesMovesAndCleanupOutsideItsOwnedBoundary() throws Exception {
        Path boundary = Files.createDirectories(this.temporaryDirectory.resolve("owned"));
        Path outside = Files.writeString(this.temporaryDirectory.resolve("outside.txt"), "keep");
        Path ownedTarget = boundary.resolve("moved.txt");
        LauncherTransactionStore store = new LauncherTransactionStore(
            new WorkspacePathValidator()
        );

        assertThrows(
            PatcherException.class,
            () -> store.moveWithFallback(boundary, outside, ownedTarget, false)
        );
        assertThrows(
            PatcherException.class,
            () -> store.deleteOwnedTree(boundary, outside)
        );
        assertEquals("keep", Files.readString(outside));
        assertFalse(Files.exists(ownedTarget));
    }

    private static LauncherProfilePlan plan(final Path minecraft) {
        Path versionDirectory = minecraft.resolve(Path.of("versions", "sculk-26.1"));
        return new LauncherProfilePlan(
            "26.1",
            minecraft,
            versionDirectory,
            versionDirectory.resolve("sculk-26.1.jar"),
            versionDirectory.resolve("sculk-26.1.json"),
            minecraft.resolve("launcher_profiles.json"),
            Optional.empty(),
            "Sculk 26.1",
            false,
            false,
            LauncherProfilePlan.Decision.INSTALL
        );
    }

    private static LauncherInstallTransactionRecord record() {
        return new LauncherInstallTransactionRecord(
            "transaction-1",
            "PREPARING",
            "26.1",
            "26.1",
            "sculk-26.1",
            false,
            "absent",
            0L,
            Optional.empty(),
            "0".repeat(64),
            Optional.empty(),
            Optional.empty(),
            false,
            Instant.parse("2026-08-13T12:00:00Z"),
            Optional.empty(),
            List.of(),
            Optional.empty()
        );
    }
}
