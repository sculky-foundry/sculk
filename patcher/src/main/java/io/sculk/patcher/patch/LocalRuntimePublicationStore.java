package io.sculk.patcher.patch;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.artifact.WorkspaceArtifactPaths;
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

final class LocalRuntimePublicationStore {
    private final WorkspacePathValidator pathValidator;

    LocalRuntimePublicationStore(final WorkspacePathValidator pathValidator) {
        this.pathValidator = pathValidator;
    }

    PublicationPaths paths(
        final Path runtimeRoot,
        final String version,
        final LocalRuntimePublicationRecord.Kind kind,
        final String transactionID
    ) {
        Path checkedRuntimeRoot = runtimeRoot.toAbsolutePath().normalize();
        Path transactionsRoot = this.pathValidator.resolveInside(
            checkedRuntimeRoot,
            Path.of(WorkspaceArtifactPaths.TEMPORARY_DIRECTORY_NAME)
        );
        Path transactionRoot = this.pathValidator.resolveInside(
            transactionsRoot,
            Path.of(transactionID)
        );
        Path targetDirectory = this.pathValidator.resolveInside(
            checkedRuntimeRoot,
            Path.of(kind.targetRelativePath(version))
        );
        Path stagedDirectory = this.pathValidator.resolveInside(
            transactionRoot,
            Path.of(kind == LocalRuntimePublicationRecord.Kind.RUNTIME_SET ? "version" : "client")
        );
        Path previousDirectory = this.pathValidator.resolveInside(
            transactionRoot,
            kind.previousDirectory(transactionRoot)
        );
        Path metadata = this.pathValidator.resolveInside(
            transactionRoot,
            Path.of("transaction-metadata.json")
        );
        Path report = this.pathValidator.resolveInside(
            transactionsRoot,
            Path.of("reports", transactionID + ".json")
        );
        return new PublicationPaths(
            checkedRuntimeRoot,
            transactionID,
            targetDirectory,
            transactionRoot,
            stagedDirectory,
            previousDirectory,
            metadata,
            report
        );
    }

    void copyDirectoryTree(
        final Path boundary,
        final Path source,
        final Path target
    ) throws IOException {
        Path checkedSource = this.pathValidator.resolveInside(boundary, source);
        Path checkedTarget = this.pathValidator.resolveInside(boundary, target);
        try (Stream<Path> paths = Files.walk(checkedSource)) {
            for (Path sourcePath : paths.toList()) {
                if (Files.isSymbolicLink(sourcePath)) {
                    throw new PatcherException(
                        "Sculk runtime publication refuses symbolic links: " + sourcePath
                    );
                }
                Path relative = checkedSource.relativize(sourcePath);
                Path targetPath = this.pathValidator.resolveInside(checkedTarget, relative);
                if (Files.isDirectory(sourcePath)) {
                    Files.createDirectories(targetPath);
                } else {
                    Files.createDirectories(targetPath.getParent());
                    Files.copy(
                        sourcePath,
                        targetPath,
                        StandardCopyOption.COPY_ATTRIBUTES,
                        StandardCopyOption.REPLACE_EXISTING
                    );
                }
            }
        }
    }

    void moveReplacing(
        final Path boundary,
        final Path source,
        final Path target
    ) throws IOException {
        Path checkedSource = this.pathValidator.resolveInside(boundary, source);
        Path checkedTarget = this.pathValidator.resolveInside(boundary, target);
        try {
            Files.move(
                checkedSource,
                checkedTarget,
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            );
        } catch (AtomicMoveNotSupportedException | UnsupportedOperationException exception) {
            Files.move(checkedSource, checkedTarget, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    void moveWithoutReplacement(
        final Path boundary,
        final Path source,
        final Path target
    ) throws IOException {
        Path checkedSource = this.pathValidator.resolveInside(boundary, source);
        Path checkedTarget = this.pathValidator.resolveInside(boundary, target);
        Files.createDirectories(checkedTarget.getParent());
        try {
            Files.move(checkedSource, checkedTarget, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException | UnsupportedOperationException exception) {
            Files.move(checkedSource, checkedTarget);
        }
    }

    void deleteDirectoryTree(final Path boundary, final Path target) throws IOException {
        Path checkedTarget = this.pathValidator.resolveInside(boundary, target);
        if (!Files.exists(checkedTarget)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(checkedTarget)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    void writeMetadata(
        final PublicationPaths paths,
        final LocalRuntimePublicationRecord record
    ) throws IOException {
        this.writeRecord(paths.transactionRoot(), paths.metadata(), record);
    }

    void writeReport(
        final PublicationPaths paths,
        final LocalRuntimePublicationRecord record
    ) throws IOException {
        this.writeRecord(paths.runtimeRoot(), paths.report(), record);
    }

    void writeRecord(
        final Path boundary,
        final Path path,
        final LocalRuntimePublicationRecord record
    ) throws IOException {
        Path checkedPath = this.pathValidator.resolveInside(boundary, path);
        Files.createDirectories(checkedPath.getParent());
        Path temporary = this.pathValidator.resolveInside(
            checkedPath.getParent(),
            Path.of(checkedPath.getFileName() + ".sculk-" + UUID.randomUUID() + ".tmp")
        );
        try {
            Files.writeString(temporary, record.toJSON(), StandardCharsets.UTF_8);
            LocalRuntimePublicationRecord.read(temporary);
            this.moveReplacing(boundary, temporary, checkedPath);
            LocalRuntimePublicationRecord.read(checkedPath);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    record PublicationPaths(
        Path runtimeRoot,
        String transactionID,
        Path targetDirectory,
        Path transactionRoot,
        Path stagedDirectory,
        Path previousDirectory,
        Path metadata,
        Path report
    ) {
    }
}
