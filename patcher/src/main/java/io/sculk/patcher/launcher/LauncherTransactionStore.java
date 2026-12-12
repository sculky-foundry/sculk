package io.sculk.patcher.launcher;

import io.sculk.patcher.io.WorkspacePathValidator;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.UUID;
import java.util.stream.Stream;

final class LauncherTransactionStore {
    private final WorkspacePathValidator pathValidator;

    LauncherTransactionStore(final WorkspacePathValidator pathValidator) {
        this.pathValidator = pathValidator;
    }

    TransactionPaths transactionPaths(
        final LauncherProfilePlan plan,
        final String transactionId
    ) {
        Path transactionsRoot = this.pathValidator.resolveInside(
            plan.minecraftDirectory(),
            Path.of(".sculk", "launcher-transactions")
        );
        Path activeRoot = this.pathValidator.resolveInside(
            transactionsRoot,
            Path.of("active", transactionId)
        );
        Path report = this.pathValidator.resolveInside(
            transactionsRoot,
            Path.of("reports", transactionId + ".json")
        );
        return new TransactionPaths(
            activeRoot,
            this.pathValidator.resolveInside(activeRoot, Path.of("version.jar")),
            this.pathValidator.resolveInside(activeRoot, Path.of("version.json")),
            this.pathValidator.resolveInside(
                activeRoot,
                Path.of("launcher_profiles.updated.json")
            ),
            this.pathValidator.resolveInside(
                activeRoot,
                Path.of("source-launcher_profiles.json")
            ),
            this.pathValidator.resolveInside(activeRoot, Path.of("transaction-metadata.json")),
            this.pathValidator.resolveInside(activeRoot, Path.of("version-directory")),
            this.pathValidator.resolveInside(activeRoot, Path.of("previous-version-directory")),
            report
        );
    }

    Path backupPath(final Path launcherProfiles, final String sourceProfileSHA256) {
        return this.pathValidator.resolveInside(
            launcherProfiles.getParent(),
            Path.of(
                launcherProfiles.getFileName()
                    + ".sculk-backup-"
                    + sourceProfileSHA256
                    + ".json"
            )
        );
    }

    void prepareDirectories(
        final LauncherProfilePlan plan,
        final TransactionPaths paths
    ) throws IOException {
        Files.createDirectories(plan.minecraftDirectory());
        Files.createDirectories(plan.versionDirectory().getParent());
        Files.createDirectories(paths.activeRoot());
        Files.createDirectories(paths.report().getParent());
    }

    void writeMetadata(
        final TransactionPaths paths,
        final LauncherInstallTransactionRecord record
    ) throws IOException {
        this.writeRecord(paths.metadata(), record);
    }

    void writeReport(
        final TransactionPaths paths,
        final LauncherInstallTransactionRecord record
    ) throws IOException {
        this.writeRecord(paths.report(), record);
    }

    void writeRecord(
        final Path path,
        final LauncherInstallTransactionRecord record
    ) throws IOException {
        Files.createDirectories(path.getParent());
        Path temporary = this.temporarySibling(path, UUID.randomUUID().toString());
        try {
            Files.writeString(temporary, record.toJSON(), StandardCharsets.UTF_8);
            LauncherInstallTransactionRecord.read(temporary);
            this.moveWithFallback(path.getParent(), temporary, path, true);
            LauncherInstallTransactionRecord.read(path);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    boolean moveWithFallback(
        final Path boundary,
        final Path source,
        final Path target,
        final boolean replaceExisting
    ) throws IOException {
        Path checkedSource = this.pathValidator.resolveInside(boundary, source);
        Path checkedTarget = this.pathValidator.resolveInside(boundary, target);
        Files.createDirectories(checkedTarget.getParent());
        try {
            if (replaceExisting) {
                Files.move(
                    checkedSource,
                    checkedTarget,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                );
            } else {
                Files.move(checkedSource, checkedTarget, StandardCopyOption.ATOMIC_MOVE);
            }
            return true;
        } catch (AtomicMoveNotSupportedException | UnsupportedOperationException exception) {
            if (replaceExisting) {
                Files.move(checkedSource, checkedTarget, StandardCopyOption.REPLACE_EXISTING);
            } else {
                Files.move(checkedSource, checkedTarget);
            }
            return false;
        }
    }

    Path temporarySibling(final Path target, final String suffix) {
        return this.pathValidator.resolveInside(
            target.getParent(),
            Path.of(target.getFileName() + ".sculk-" + suffix + ".tmp")
        );
    }

    void deleteOwnedTree(final Path boundary, final Path target) throws IOException {
        Path checked = this.pathValidator.resolveInside(boundary, target);
        if (!Files.exists(checked)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(checked)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    record TransactionPaths(
        Path activeRoot,
        Path stagedJar,
        Path stagedVersionJson,
        Path stagedProfiles,
        Path sourceProfiles,
        Path metadata,
        Path stagedVersionDirectory,
        Path previousVersionDirectory,
        Path report
    ) {
    }
}
