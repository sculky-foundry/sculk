package io.sculk.patcher.launcher;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.io.DirectoryTreeSHA256Hasher;
import io.sculk.patcher.io.SHA256Hasher;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.json.JSONParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

final class LauncherInstallTransactionRecovery {
    private static final String ABSENT_PROFILE_HASH = "absent";
    private static final Set<String> NON_DESTRUCTIVE_STATES = Set.of(
        "PREPARING",
        "STAGED",
        "BACKUP_CREATED"
    );
    private static final Set<String> DESTRUCTIVE_STATES = Set.of(
        "PREVIOUS_VERSION_MOVE_PENDING",
        "PREVIOUS_VERSION_MOVED",
        "VERSION_PUBLICATION_PENDING",
        "VERSION_PUBLISHED",
        "PROFILE_PUBLICATION_PENDING",
        "PROFILE_PUBLISHED",
        "RESOURCE_PACK_PUBLISHED",
        "COMMIT_PENDING"
    );

    private final WorkspacePathValidator pathValidator;
    private final SHA256Hasher fileHasher = new SHA256Hasher();
    private final DirectoryTreeSHA256Hasher treeHasher = new DirectoryTreeSHA256Hasher();
    private final LauncherTransactionStore transactionStore;

    LauncherInstallTransactionRecovery(final WorkspacePathValidator pathValidator) {
        this.pathValidator = pathValidator;
        this.transactionStore = new LauncherTransactionStore(pathValidator);
    }

    void recover(final Path minecraftDirectory) {
        Path minecraftRoot = minecraftDirectory.toAbsolutePath().normalize();
        Path transactionsRoot = this.pathValidator.resolveInside(
            minecraftRoot,
            Path.of(".sculk", "launcher-transactions")
        );
        Path activeRoot = this.pathValidator.resolveInside(transactionsRoot, Path.of("active"));
        if (!Files.exists(activeRoot)) {
            return;
        }
        if (!Files.isDirectory(activeRoot)) {
            throw new PatcherException("Sculk launcher transaction active path is not a directory");
        }

        try (Stream<Path> paths = Files.list(activeRoot)) {
            for (Path transactionRoot : paths.sorted().toList()) {
                this.recoverOne(minecraftRoot, transactionsRoot, transactionRoot);
            }
        } catch (IOException exception) {
            throw new PatcherException("Failed to inspect stale Sculk launcher transactions", exception);
        }
    }

    private void recoverOne(
        final Path minecraftRoot,
        final Path transactionsRoot,
        final Path transactionRoot
    ) throws IOException {
        if (!Files.isDirectory(transactionRoot)) {
            throw new PatcherException(
                "Unexpected file in Sculk launcher transaction directory: " + transactionRoot
            );
        }
        Path metadata = this.pathValidator.resolveInside(
            transactionRoot,
            Path.of("transaction-metadata.json")
        );
        Path previousVersion = this.pathValidator.resolveInside(
            transactionRoot,
            Path.of("previous-version-directory")
        );
        if (!Files.isRegularFile(metadata)) {
            if (Files.exists(previousVersion)) {
                throw new PatcherException(
                    "Stale Sculk launcher transaction has publication state but no journal: "
                        + transactionRoot
                );
            }
            this.deleteRecursively(transactionRoot, transactionRoot);
            return;
        }

        LauncherInstallTransactionRecord record = LauncherInstallTransactionRecord.read(metadata);
        if (!transactionRoot.getFileName().toString().equals(record.transactionID())) {
            throw new PatcherException("Launcher transaction directory does not match its journal");
        }
        Path report = this.pathValidator.resolveInside(
            transactionsRoot,
            Path.of("reports", record.transactionID() + ".json")
        );
        Path targetVersion = this.pathValidator.resolveInside(
            minecraftRoot,
            Path.of("versions", record.versionID())
        );
        Path launcherProfiles = this.pathValidator.resolveInside(
            minecraftRoot,
            Path.of("launcher_profiles.json")
        );

        if ("COMMIT_PENDING".equals(record.status())
            && this.hasMatchingCommittedReport(report, record)
            && this.finalPublicationMatches(targetVersion, launcherProfiles, record)) {
            LauncherResourcePackTransaction.recover(
                this.pathValidator,
                minecraftRoot,
                transactionRoot,
                true
            );
            this.transactionStore.writeRecord(
                report,
                record.outcome("COMMITTED", Instant.now(), "")
            );
            this.deleteRecursively(transactionRoot, transactionRoot);
            return;
        }

        if (NON_DESTRUCTIVE_STATES.contains(record.status())) {
            if (Files.exists(previousVersion)) {
                throw new PatcherException(
                    "Non-destructive launcher transaction unexpectedly contains a previous version"
                );
            }
            LauncherResourcePackTransaction.recover(
                this.pathValidator,
                minecraftRoot,
                transactionRoot,
                false
            );
            this.transactionStore.writeRecord(
                report,
                record.outcome("ROLLED_BACK", Instant.now(), "")
            );
            this.deleteRecursively(transactionRoot, transactionRoot);
            return;
        }
        if (!DESTRUCTIVE_STATES.contains(record.status())) {
            throw new PatcherException(
                "Unsupported active Sculk launcher transaction state: " + record.status()
            );
        }

        LauncherResourcePackTransaction.recover(
            this.pathValidator,
            minecraftRoot,
            transactionRoot,
            false
        );
        this.restoreProfileIfNeeded(transactionRoot, launcherProfiles, record);
        this.restoreVersionIfNeeded(transactionRoot, targetVersion, record);
        this.transactionStore.writeRecord(
            report,
            record.outcome("ROLLED_BACK", Instant.now(), "")
        );
        this.deleteRecursively(transactionRoot, transactionRoot);
    }

    private boolean hasMatchingCommittedReport(
        final Path report,
        final LauncherInstallTransactionRecord expected
    ) {
        if (!Files.isRegularFile(report)) {
            return false;
        }
        LauncherInstallTransactionRecord actual = LauncherInstallTransactionRecord.read(report);
        return actual.transactionID().equals(expected.transactionID())
            && "COMMITTED".equals(actual.status())
            && actual.versionID().equals(expected.versionID())
            && actual.stagedVersionTreeSHA256().equals(expected.stagedVersionTreeSHA256())
            && actual.updatedProfileSHA256().equals(expected.updatedProfileSHA256());
    }

    private boolean finalPublicationMatches(
        final Path targetVersion,
        final Path launcherProfiles,
        final LauncherInstallTransactionRecord record
    ) {
        if (!Files.isDirectory(targetVersion)
            || record.stagedVersionTreeSHA256().isEmpty()
            || !record.stagedVersionTreeSHA256().get().equals(this.treeHasher.sha256(targetVersion))) {
            return false;
        }
        return record.updatedProfileSHA256().isPresent()
            && record.updatedProfileSHA256().get().equals(this.profileHash(launcherProfiles));
    }

    private void restoreProfileIfNeeded(
        final Path transactionRoot,
        final Path launcherProfiles,
        final LauncherInstallTransactionRecord record
    ) {
        if (!Set.of(
            "PROFILE_PUBLICATION_PENDING",
            "PROFILE_PUBLISHED",
            "RESOURCE_PACK_PUBLISHED",
            "COMMIT_PENDING"
        )
            .contains(record.status())) {
            return;
        }
        String currentHash = this.profileHash(launcherProfiles);
        if (record.sourceProfileSHA256().equals(currentHash)) {
            return;
        }
        if (record.updatedProfileSHA256().isEmpty()
            || !record.updatedProfileSHA256().get().equals(currentHash)) {
            throw new PatcherException(
                "Refusing to recover launcher_profiles.json because it changed after publication"
            );
        }

        try {
            if (!record.sourceProfileExists()) {
                Files.deleteIfExists(launcherProfiles);
                return;
            }
            Path snapshot = this.pathValidator.resolveInside(
                transactionRoot,
                Path.of("source-launcher_profiles.json")
            );
            if (!Files.isRegularFile(snapshot)
                || Files.size(snapshot) != record.sourceProfileSize()
                || !record.sourceProfileSHA256().equals(this.fileHasher.sha256(snapshot))) {
                throw new PatcherException("Launcher profile recovery snapshot failed validation");
            }
            JSONParser.parse(Files.readString(snapshot, StandardCharsets.UTF_8)).asObject();
            Path temporary = this.pathValidator.resolveInside(
                launcherProfiles.getParent(),
                Path.of(launcherProfiles.getFileName() + ".sculk-recovery-" + UUID.randomUUID() + ".tmp")
            );
            try {
                Files.copy(snapshot, temporary, StandardCopyOption.REPLACE_EXISTING);
                moveReplacing(temporary, launcherProfiles);
            } finally {
                Files.deleteIfExists(temporary);
            }
        } catch (IOException exception) {
            throw new PatcherException("Failed to restore launcher_profiles.json", exception);
        }
    }

    private void restoreVersionIfNeeded(
        final Path transactionRoot,
        final Path targetVersion,
        final LauncherInstallTransactionRecord record
    ) {
        String expectedTree = record.stagedVersionTreeSHA256().orElseThrow(() ->
            new PatcherException("Destructive launcher transaction has no staged tree hash")
        );
        Path previousVersion = this.pathValidator.resolveInside(
            transactionRoot,
            Path.of("previous-version-directory")
        );
        boolean previousExists = Files.isDirectory(previousVersion);
        boolean targetExists = Files.exists(targetVersion);

        if (previousExists) {
            if (!record.originalVersionDirectoryExists()) {
                throw new PatcherException("Unexpected previous version in launcher transaction");
            }
            if (targetExists) {
                this.requireOwnedPublishedTree(targetVersion, expectedTree);
                this.deleteRecursively(targetVersion.getParent(), targetVersion);
            }
            moveWithoutReplacement(previousVersion, targetVersion);
            return;
        }

        if (record.originalVersionDirectoryExists()) {
            if (!Files.isDirectory(targetVersion)) {
                throw new PatcherException(
                    "Cannot recover previous Sculk version because its transaction copy is missing"
                );
            }
            if (expectedTree.equals(this.treeHasher.sha256(targetVersion))) {
                throw new PatcherException(
                    "Cannot remove published Sculk version because its previous version is missing"
                );
            }
            return;
        }

        if (targetExists) {
            this.requireOwnedPublishedTree(targetVersion, expectedTree);
            this.deleteRecursively(targetVersion.getParent(), targetVersion);
        }
    }

    private void requireOwnedPublishedTree(final Path target, final String expectedTree) {
        if (!Files.isDirectory(target) || !expectedTree.equals(this.treeHasher.sha256(target))) {
            throw new PatcherException(
                "Refusing to remove an unrecognised Sculk launcher version during recovery"
            );
        }
    }

    private String profileHash(final Path launcherProfiles) {
        if (!Files.exists(launcherProfiles)) {
            return ABSENT_PROFILE_HASH;
        }
        if (!Files.isRegularFile(launcherProfiles)) {
            throw new PatcherException("launcher_profiles.json is not a regular file");
        }
        return this.fileHasher.sha256(launcherProfiles);
    }

    private void deleteRecursively(final Path boundary, final Path target) {
        Path checked = this.pathValidator.resolveInside(boundary, target);
        if (!Files.exists(checked)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(checked)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        } catch (IOException exception) {
            throw new PatcherException("Failed to clean Sculk launcher transaction path: " + checked, exception);
        }
    }

    private static void moveReplacing(final Path source, final Path target) throws IOException {
        Files.createDirectories(target.getParent());
        try {
            Files.move(
                source,
                target,
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            );
        } catch (AtomicMoveNotSupportedException | UnsupportedOperationException exception) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void moveWithoutReplacement(final Path source, final Path target) {
        try {
            Files.createDirectories(target.getParent());
            try {
                Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException | UnsupportedOperationException exception) {
                Files.move(source, target);
            }
        } catch (IOException exception) {
            throw new PatcherException("Failed to restore previous Sculk launcher version", exception);
        }
    }
}
