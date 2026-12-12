package io.sculk.patcher.patch;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.artifact.WorkspaceArtifactPaths;
import io.sculk.patcher.io.DirectoryTreeSHA256Hasher;
import io.sculk.patcher.io.WorkspacePathValidator;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Set;
import java.util.stream.Stream;

public final class LocalRuntimePublicationRecovery {
    private static final Set<String> NON_DESTRUCTIVE_STATES = Set.of("STAGED");
    private static final Set<String> DESTRUCTIVE_STATES = Set.of(
        "TARGET_MOVE_PENDING",
        "PREVIOUS_MOVED",
        "PUBLICATION_PENDING",
        "PUBLISHED",
        "COMMIT_PENDING"
    );

    private final WorkspacePathValidator pathValidator;
    private final DirectoryTreeSHA256Hasher treeHasher = new DirectoryTreeSHA256Hasher();
    private final LocalRuntimePublicationStore publicationStore;

    public LocalRuntimePublicationRecovery(final WorkspacePathValidator pathValidator) {
        this.pathValidator = pathValidator;
        this.publicationStore = new LocalRuntimePublicationStore(pathValidator);
    }

    public void recover(final Path runtimeRoot) {
        Path root = runtimeRoot.toAbsolutePath().normalize();
        Path transactionsRoot = this.pathValidator.resolveInside(
            root,
            Path.of(WorkspaceArtifactPaths.TEMPORARY_DIRECTORY_NAME)
        );
        if (!Files.exists(transactionsRoot)) {
            return;
        }
        if (!Files.isDirectory(transactionsRoot)) {
            throw new PatcherException("Sculk runtime transaction path is not a directory");
        }

        try (Stream<Path> paths = Files.list(transactionsRoot)) {
            for (Path transactionRoot : paths.sorted().toList()) {
                if ("reports".equals(transactionRoot.getFileName().toString())) {
                    if (!Files.isDirectory(transactionRoot)) {
                        throw new PatcherException("Sculk runtime transaction reports path is invalid");
                    }
                    continue;
                }
                this.recoverOne(root, transactionsRoot, transactionRoot);
            }
        } catch (IOException exception) {
            throw new PatcherException("Failed to inspect stale Sculk runtime transactions", exception);
        }
    }

    private void recoverOne(
        final Path runtimeRoot,
        final Path transactionsRoot,
        final Path transactionRoot
    ) throws IOException {
        if (!Files.isDirectory(transactionRoot)) {
            throw new PatcherException(
                "Unexpected file in Sculk runtime transaction directory: " + transactionRoot
            );
        }
        Path metadata = this.pathValidator.resolveInside(
            transactionRoot,
            Path.of("transaction-metadata.json")
        );
        if (!Files.isRegularFile(metadata)) {
            if (Files.exists(transactionRoot.resolve("previous-version"))
                || Files.exists(transactionRoot.resolve("previous-client"))) {
                throw new PatcherException(
                    "Stale Sculk runtime publication has previous state but no journal: "
                        + transactionRoot
                );
            }
            this.deleteDirectoryTree(transactionRoot, transactionRoot);
            return;
        }

        LocalRuntimePublicationRecord record = LocalRuntimePublicationRecord.read(metadata);
        if (!transactionRoot.getFileName().toString().equals(record.transactionID())) {
            throw new PatcherException("Runtime transaction directory does not match its journal");
        }
        Path target = this.pathValidator.resolveInside(
            runtimeRoot,
            Path.of(record.targetRelativePath())
        );
        Path previous = this.pathValidator.resolveInside(
            transactionRoot,
            record.kind().previousDirectory(transactionRoot)
        );
        Path report = this.pathValidator.resolveInside(
            transactionsRoot,
            Path.of("reports", record.transactionID() + ".json")
        );

        if ("COMMIT_PENDING".equals(record.status())
            && this.hasMatchingCommittedReport(report, record)
            && this.targetMatches(target, record)) {
            this.publicationStore.writeRecord(
                runtimeRoot,
                report,
                record.outcome("COMMITTED", Instant.now(), "")
            );
            this.deleteDirectoryTree(transactionRoot, transactionRoot);
            return;
        }

        if (NON_DESTRUCTIVE_STATES.contains(record.status())) {
            if (Files.exists(previous)) {
                throw new PatcherException(
                    "Non-destructive runtime transaction unexpectedly contains previous state"
                );
            }
            this.publicationStore.writeRecord(
                runtimeRoot,
                report,
                record.outcome("ROLLED_BACK", Instant.now(), "")
            );
            this.deleteDirectoryTree(transactionRoot, transactionRoot);
            return;
        }
        if (!DESTRUCTIVE_STATES.contains(record.status())) {
            throw new PatcherException(
                "Unsupported active Sculk runtime transaction state: " + record.status()
            );
        }

        this.restoreTarget(runtimeRoot, target, previous, record);
        this.publicationStore.writeRecord(
            runtimeRoot,
            report,
            record.outcome("ROLLED_BACK", Instant.now(), "")
        );
        this.deleteDirectoryTree(transactionRoot, transactionRoot);
    }

    private boolean hasMatchingCommittedReport(
        final Path report,
        final LocalRuntimePublicationRecord expected
    ) {
        if (!Files.isRegularFile(report)) {
            return false;
        }
        LocalRuntimePublicationRecord actual = LocalRuntimePublicationRecord.read(report);
        return "COMMITTED".equals(actual.status())
            && actual.transactionID().equals(expected.transactionID())
            && actual.kind() == expected.kind()
            && actual.targetRelativePath().equals(expected.targetRelativePath())
            && actual.stagedTreeSHA256().equals(expected.stagedTreeSHA256());
    }

    private boolean targetMatches(
        final Path target,
        final LocalRuntimePublicationRecord record
    ) {
        return Files.isDirectory(target)
            && record.stagedTreeSHA256().isPresent()
            && record.stagedTreeSHA256().get().equals(this.treeHasher.sha256(target));
    }

    private void restoreTarget(
        final Path runtimeRoot,
        final Path target,
        final Path previous,
        final LocalRuntimePublicationRecord record
    ) {
        String expectedTree = record.stagedTreeSHA256().orElseThrow(() ->
            new PatcherException("Destructive runtime transaction has no staged tree hash")
        );
        boolean previousExists = Files.isDirectory(previous);
        boolean targetExists = Files.exists(target);

        if (previousExists) {
            if (!record.originalTargetExists()) {
                throw new PatcherException("Unexpected previous target in runtime transaction");
            }
            if (targetExists) {
                this.requireOwnedPublishedTree(target, expectedTree);
                this.deleteDirectoryTree(target.getParent(), target);
            }
            this.moveWithoutReplacement(runtimeRoot, previous, target);
            return;
        }

        if (record.originalTargetExists()) {
            if (!Files.isDirectory(target)) {
                throw new PatcherException(
                    "Cannot recover previous runtime because its transaction copy is missing"
                );
            }
            if (expectedTree.equals(this.treeHasher.sha256(target))) {
                throw new PatcherException(
                    "Cannot remove published runtime because its previous version is missing"
                );
            }
            return;
        }

        if (targetExists) {
            this.requireOwnedPublishedTree(target, expectedTree);
            this.deleteDirectoryTree(target.getParent(), target);
        }
    }

    private void requireOwnedPublishedTree(final Path target, final String expectedTree) {
        if (!Files.isDirectory(target) || !expectedTree.equals(this.treeHasher.sha256(target))) {
            throw new PatcherException(
                "Refusing to remove an unrecognised generated runtime during recovery"
            );
        }
    }

    private void deleteDirectoryTree(final Path boundary, final Path target) {
        try {
            this.publicationStore.deleteDirectoryTree(boundary, target);
        } catch (IOException exception) {
            throw new PatcherException(
                "Failed to clean runtime transaction path: "
                    + this.pathValidator.resolveInside(boundary, target),
                exception
            );
        }
    }

    private void moveWithoutReplacement(
        final Path boundary,
        final Path source,
        final Path target
    ) {
        try {
            this.publicationStore.moveWithoutReplacement(boundary, source, target);
        } catch (IOException exception) {
            throw new PatcherException("Failed to restore previous generated runtime", exception);
        }
    }
}
