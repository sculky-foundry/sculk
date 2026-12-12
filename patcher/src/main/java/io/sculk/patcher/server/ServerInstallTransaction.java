package io.sculk.patcher.server;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.SculkFailurePolicy;
import io.sculk.patcher.io.SHA256Hasher;
import io.sculk.patcher.io.WorkspacePathValidator;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.stream.Stream;

public final class ServerInstallTransaction {
    private static final String TRANSACTION_SUFFIX = ".sculk-install-transaction";
    private static final String JOURNAL_NAME = "transaction.json";

    private final ServerInstallDestinationValidator destinationValidator;
    private final ServerDistributionBuilder distributionBuilder;
    private final ServerDistributionVerifier distributionVerifier;
    private final SHA256Hasher sha256Hasher;
    private final ServerFileMover fileMover;
    private final ServerInstallTransactionObserver observer;

    public ServerInstallTransaction(final WorkspacePathValidator workspacePathValidator) {
        this(
            new ServerInstallDestinationValidator(),
            new SHA256Hasher(),
            workspacePathValidator,
            Clock.systemUTC(),
            ServerFileMover.DEFAULT,
            ServerInstallTransactionObserver.NONE
        );
    }

    ServerInstallTransaction(
        final ServerInstallDestinationValidator destinationValidator,
        final SHA256Hasher sha256Hasher,
        final WorkspacePathValidator workspacePathValidator,
        final Clock clock,
        final ServerFileMover fileMover,
        final ServerInstallTransactionObserver observer
    ) {
        this.destinationValidator = destinationValidator;
        this.sha256Hasher = sha256Hasher;
        this.distributionBuilder = new ServerDistributionBuilder(
            workspacePathValidator,
            sha256Hasher,
            clock
        );
        this.distributionVerifier = new ServerDistributionVerifier(sha256Hasher);
        this.fileMover = fileMover;
        this.observer = observer;
    }

    public ServerInstallResult install(final ServerInstallRequest request) {
        return this.install(request, OptionalInt.empty());
    }

    public ServerInstallResult installLegacyExport(final ServerInstallRequest request, final int maximumMemoryGb) {
        if (maximumMemoryGb < 1 || request.platform() != ServerLauncherPlatform.WINDOWS) {
            throw new IllegalArgumentException("Legacy server export requires Windows and a positive memory limit");
        }
        return this.install(request, OptionalInt.of(maximumMemoryGb));
    }

    private ServerInstallResult install(final ServerInstallRequest request, final OptionalInt legacyMemoryGb) {
        this.destinationValidator.validate(request.serverDirectory());
        this.destinationValidator.prepareAndRevalidateForMutation(request.serverDirectory());
        try (ServerInstallLock ignored = ServerInstallLock.acquire(request.serverDirectory())) {
            this.recoverIfPresent(request.serverDirectory());
            ServerInstallDestinationValidator.Validation validation =
                this.destinationValidator.validate(request.serverDirectory());
            validation.existingManifest().ifPresent(manifest ->
                this.distributionVerifier.verify(
                    request.serverDirectory(),
                    manifest.minecraftVersion(),
                    manifest.platform(),
                    manifest.runtimeSHA256(),
                    false
                )
            );
            return this.installLocked(request, validation, legacyMemoryGb);
        }
    }

    private ServerInstallResult installLocked(
        final ServerInstallRequest request,
        final ServerInstallDestinationValidator.Validation validation,
        final OptionalInt legacyMemoryGb
    ) {
        String transactionID = UUID.randomUUID().toString();
        Path destination = validation.destination();
        Path transactionRoot = transactionRoot(destination);
        Path staging = transactionRoot.resolve("staged");
        Path backup = transactionRoot.resolve("backup");
        Path journalPath = transactionRoot.resolve(JOURNAL_NAME);
        boolean originalDirectoryExisted = Files.exists(destination, LinkOption.NOFOLLOW_LINKS);
        boolean existingEula = Files.isRegularFile(
            destination.resolve(ServerManagedFilePolicy.EULA_FILE),
            LinkOption.NOFOLLOW_LINKS
        );
        boolean wholeDirectoryPublication = validation.existingManifest().isEmpty();
        ServerInstallJournal journal = null;
        boolean committed = false;
        boolean atomicPublication = false;
        Throwable primary = null;
        ServerInstallResult result = null;

        try {
            if (Files.exists(transactionRoot, LinkOption.NOFOLLOW_LINKS)) {
                throw new PatcherException(
                    "Unrecovered Sculk server installation transaction: " + transactionRoot
                );
            }
            Files.createDirectories(transactionRoot);
            Map<String, String> previousManaged = validation.existingManifest()
                .map(ServerInstallManifest::managedFiles)
                .orElse(Map.of());
            journal = new ServerInstallJournal(
                1,
                transactionID,
                "PREPARING",
                destination,
                wholeDirectoryPublication,
                originalDirectoryExisted,
                existingEula,
                "pending",
                previousManaged,
                Map.of(),
                List.of()
            );
            journal.write(journalPath);
            ServerDistributionBuilder.Distribution distribution = this.distributionBuilder.build(
                request,
                staging,
                transactionID,
                legacyMemoryGb,
                validation.existingManifest()
                    .filter(manifest -> request.platform() == ServerLauncherPlatform.WINDOWS
                        && request.minecraftVersion().equals(manifest.minecraftVersion()))
                    .map(manifest -> manifest.managedFiles().get(
                        ServerManagedFilePolicy.legacyLauncherName(request.minecraftVersion())))
            );
            this.distributionVerifier.verify(
                staging,
                request.minecraftVersion(),
                request.platform(),
                request.runtimeSHA256(),
                true
            );
            this.after(ServerInstallTransactionStage.STAGING_VALIDATED);

            if (!previousManaged.isEmpty()) {
                for (String path : distribution.manifest().managedFiles().keySet()) {
                    if (!previousManaged.containsKey(path)
                        && Files.exists(destination.resolve(path), LinkOption.NOFOLLOW_LINKS)) {
                        throw new PatcherException("Refusing to replace an unmanaged server file: " + path);
                    }
                }
                this.backupManagedFiles(destination, backup, previousManaged);
                this.copyRegularFile(
                    destination.resolve(ServerManagedFilePolicy.INSTALL_MANIFEST),
                    backup.resolve(ServerManagedFilePolicy.INSTALL_MANIFEST)
                );
            }

            journal = new ServerInstallJournal(
                1,
                transactionID,
                "PREPARED",
                destination,
                wholeDirectoryPublication,
                originalDirectoryExisted,
                existingEula,
                this.sha256Hasher.sha256(staging.resolve(ServerManagedFilePolicy.EULA_FILE)),
                previousManaged,
                distribution.manifest().managedFiles(),
                List.of(ServerInstallTransactionStage.STAGING_VALIDATED.name())
            );
            journal = journal.status("PREPARED", ServerInstallTransactionStage.BACKUP_COMPLETE);
            journal.write(journalPath);
            this.after(ServerInstallTransactionStage.BACKUP_COMPLETE);

            if (wholeDirectoryPublication) {
                if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
                    this.requireEmptyDirectory(destination);
                    Files.delete(destination);
                }
                atomicPublication = this.fileMover.move(staging, destination, false);
                journal = journal.status(
                    "DIRECTORY_PUBLISHED",
                    ServerInstallTransactionStage.MANAGED_FILES_PUBLISHED
                );
                journal.write(journalPath);
                this.after(ServerInstallTransactionStage.MANAGED_FILES_PUBLISHED);
                journal = journal.status(
                    "MANIFEST_PUBLISHED",
                    ServerInstallTransactionStage.MANIFEST_PUBLISHED
                );
                journal.write(journalPath);
                this.after(ServerInstallTransactionStage.MANIFEST_PUBLISHED);
            } else {
                this.publishManagedUpdate(destination, staging, journal);
                journal = journal.status(
                    "MANAGED_FILES_PUBLISHED",
                    ServerInstallTransactionStage.MANAGED_FILES_PUBLISHED
                );
                journal.write(journalPath);
                this.after(ServerInstallTransactionStage.MANAGED_FILES_PUBLISHED);
                this.publishFile(
                    staging.resolve(ServerManagedFilePolicy.INSTALL_MANIFEST),
                    destination.resolve(ServerManagedFilePolicy.INSTALL_MANIFEST)
                );
                journal = journal.status(
                    "MANIFEST_PUBLISHED",
                    ServerInstallTransactionStage.MANIFEST_PUBLISHED
                );
                journal.write(journalPath);
                this.after(ServerInstallTransactionStage.MANIFEST_PUBLISHED);
            }

            ServerInstallManifest published = this.distributionVerifier.verify(
                destination,
                request.minecraftVersion(),
                request.platform(),
                request.runtimeSHA256(),
                wholeDirectoryPublication
            );
            journal = journal.status(
                "VERIFIED",
                ServerInstallTransactionStage.PUBLICATION_VALIDATED
            );
            journal.write(journalPath);
            this.after(ServerInstallTransactionStage.PUBLICATION_VALIDATED);
            journal = journal.status("COMMITTED", ServerInstallTransactionStage.COMMIT_RECORDED);
            journal.write(journalPath);
            committed = true;
            this.after(ServerInstallTransactionStage.COMMIT_RECORDED);
            this.deleteOwnedTree(transactionRoot);
            result = new ServerInstallResult(
                request.minecraftVersion(),
                destination,
                destination.resolve(ServerManagedFilePolicy.runtimeJarName(request.minecraftVersion())),
                published.runtimeSHA256(),
                destination.resolve(ServerManagedFilePolicy.INSTALL_MANIFEST),
                transactionID,
                wholeDirectoryPublication && atomicPublication,
                existingEula
            );
        } catch (Throwable failure) {
            primary = failure;
            if (!committed) {
                try {
                    if (journal != null) {
                        this.rollback(journal, transactionRoot);
                    } else if (Files.exists(transactionRoot, LinkOption.NOFOLLOW_LINKS)) {
                        this.deleteOwnedTree(transactionRoot);
                    }
                } catch (Throwable rollbackFailure) {
                    primary = SculkFailurePolicy.attach(primary, rollbackFailure);
                }
            }
        }

        if (primary != null) {
            SculkFailurePolicy.restoreInterrupt(primary);
            throw SculkFailurePolicy.propagate(
                primary,
                "Failed to install Sculk server transaction " + transactionID
            );
        }
        return result;
    }

    private void publishManagedUpdate(
        final Path destination,
        final Path staging,
        final ServerInstallJournal journal
    ) throws IOException {
        for (String relative : journal.newManagedFiles().keySet()) {
            this.publishFile(staging.resolve(relative), destination.resolve(relative),
                journal.previousManagedFiles().containsKey(relative));
        }
        for (Map.Entry<String, String> previous : journal.previousManagedFiles().entrySet()) {
            if (!journal.newManagedFiles().containsKey(previous.getKey())) {
                Path obsolete = destination.resolve(previous.getKey());
                if (Files.exists(obsolete, LinkOption.NOFOLLOW_LINKS)) {
                    this.requireRegularFileHash(obsolete, previous.getValue());
                    Files.delete(obsolete);
                }
            }
        }
        if (!journal.existingEula()) {
            this.publishFile(
                staging.resolve(ServerManagedFilePolicy.EULA_FILE),
                destination.resolve(ServerManagedFilePolicy.EULA_FILE),
                false
            );
        }
    }

    private void backupManagedFiles(
        final Path destination,
        final Path backup,
        final Map<String, String> previousManaged
    ) {
        for (Map.Entry<String, String> entry : previousManaged.entrySet()) {
            Path source = destination.resolve(entry.getKey());
            this.requireRegularFileHash(source, entry.getValue());
            this.copyRegularFile(source, backup.resolve(entry.getKey()));
        }
    }

    private void recoverIfPresent(final Path destination) {
        Path transactionRoot = transactionRoot(destination);
        if (!Files.exists(transactionRoot, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        Path journalPath = transactionRoot.resolve(JOURNAL_NAME);
        if (!Files.isRegularFile(journalPath, LinkOption.NOFOLLOW_LINKS)) {
            throw new PatcherException(
                "Refusing to remove an unrecognised server transaction directory: " + transactionRoot
            );
        }
        ServerInstallJournal journal = ServerInstallJournal.read(journalPath);
        if (!journal.destination().equals(destination.toAbsolutePath().normalize())) {
            throw new PatcherException(
                "Sculk server transaction journal targets a different directory"
            );
        }
        if ("COMMITTED".equals(journal.status())) {
            this.deleteOwnedTree(transactionRoot);
            return;
        }
        this.rollback(journal, transactionRoot);
    }

    private void rollback(
        final ServerInstallJournal journal,
        final Path transactionRoot
    ) {
        if ("PREPARING".equals(journal.status())) {
            this.deleteOwnedTree(transactionRoot);
            return;
        }
        Path destination = journal.destination();
        Path backup = transactionRoot.resolve("backup");
        if (journal.wholeDirectoryPublication()) {
            if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
                Path manifestPath = destination.resolve(ServerManagedFilePolicy.INSTALL_MANIFEST);
                if (Files.isRegularFile(manifestPath, LinkOption.NOFOLLOW_LINKS)) {
                    ServerInstallManifest current = ServerInstallManifest.read(manifestPath);
                    if (!journal.transactionID().equals(current.transactionID())) {
                        throw new PatcherException(
                            "Refusing to roll back a Sculk server directory changed after interruption"
                        );
                    }
                    this.distributionVerifier.verify(
                        destination,
                        current.minecraftVersion(),
                        current.platform(),
                        current.runtimeSHA256(),
                        true
                    );
                    this.deleteOwnedTree(destination);
                } else {
                    this.requireEmptyDirectory(destination);
                }
            }
            if (journal.originalDirectoryExisted()
                && !Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
                try {
                    Files.createDirectory(destination);
                } catch (IOException exception) {
                    throw new PatcherException(
                        "Failed to restore the original empty server directory",
                        exception
                    );
                }
            }
        } else {
            this.rollbackManagedUpdate(journal, backup);
        }
        this.deleteOwnedTree(transactionRoot);
    }

    private void rollbackManagedUpdate(
        final ServerInstallJournal journal,
        final Path backup
    ) {
        Path destination = journal.destination();
        this.preflightManagedRollback(journal);
        try {
            for (String relative : journal.newManagedFiles().keySet()) {
                Files.deleteIfExists(destination.resolve(relative));
            }
            Path manifest = destination.resolve(ServerManagedFilePolicy.INSTALL_MANIFEST);
            Files.deleteIfExists(manifest);
            for (String relative : journal.previousManagedFiles().keySet()) {
                this.copyRegularFile(backup.resolve(relative), destination.resolve(relative));
            }
            this.copyRegularFile(
                backup.resolve(ServerManagedFilePolicy.INSTALL_MANIFEST),
                manifest
            );
            if (!journal.existingEula()) {
                Files.deleteIfExists(destination.resolve(ServerManagedFilePolicy.EULA_FILE));
            }
        } catch (IOException exception) {
            throw new PatcherException("Failed to roll back Sculk server managed files", exception);
        }
    }

    private void preflightManagedRollback(final ServerInstallJournal journal) {
        Path destination = journal.destination();
        for (Map.Entry<String, String> entry : journal.newManagedFiles().entrySet()) {
            Path current = destination.resolve(entry.getKey());
            if (!Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            requireRecoveryRegularFile(current);
            String actual = this.sha256Hasher.sha256(current);
            String previous = journal.previousManagedFiles().get(entry.getKey());
            if (!actual.equals(entry.getValue()) && !actual.equals(previous)) {
                throw new PatcherException(
                    "Refusing to overwrite a managed server file changed during recovery: "
                        + entry.getKey()
                );
            }
        }
        Path manifest = destination.resolve(ServerManagedFilePolicy.INSTALL_MANIFEST);
        if (Files.exists(manifest, LinkOption.NOFOLLOW_LINKS)) {
            requireRecoveryRegularFile(manifest);
            ServerInstallManifest current = ServerInstallManifest.read(manifest);
            Path previousManifest = transactionRoot(destination).resolve("backup")
                .resolve(ServerManagedFilePolicy.INSTALL_MANIFEST);
            requireRecoveryRegularFile(previousManifest);
            ServerInstallManifest previous = ServerInstallManifest.read(previousManifest);
            if (!current.transactionID().equals(journal.transactionID())
                && !current.transactionID().equals(previous.transactionID())) {
                throw new PatcherException(
                    "Refusing to replace a server install manifest changed during recovery"
                );
            }
        }
        if (!journal.existingEula()) {
            Path eula = destination.resolve(ServerManagedFilePolicy.EULA_FILE);
            if (Files.exists(eula, LinkOption.NOFOLLOW_LINKS)) {
                requireRecoveryRegularFile(eula);
                if (!journal.stagedEulaSHA256().equals(this.sha256Hasher.sha256(eula))) {
                    throw new PatcherException(
                        "Refusing to remove an EULA.md changed during recovery"
                    );
                }
            }
        }
    }

    private static void requireRecoveryRegularFile(final Path path) {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
            || Files.isSymbolicLink(path)) {
            throw new PatcherException(
                "Refusing to follow a linked or non-regular Sculk server recovery path: " + path
            );
        }
    }

    private void publishFile(final Path source, final Path target) throws IOException {
        this.publishFile(source, target, true);
    }

    private void publishFile(final Path source, final Path target, final boolean replaceExisting) throws IOException {
        if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)
            || Files.isSymbolicLink(source)) {
            throw new PatcherException("Invalid staged Sculk server file: " + source);
        }
        Files.createDirectories(target.getParent());
        Path temporary = target.resolveSibling(
            "." + target.getFileName() + ".sculk-publish-" + UUID.randomUUID()
        );
        try {
            Files.copy(source, temporary, StandardCopyOption.COPY_ATTRIBUTES);
            if (replaceExisting) {
                this.fileMover.move(temporary, target, true);
            } else {
                Files.move(temporary, target);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private void copyRegularFile(final Path source, final Path target) {
        if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)
            || Files.isSymbolicLink(source)) {
            throw new PatcherException("Expected a regular Sculk server file: " + source);
        }
        try {
            Files.createDirectories(target.getParent());
            Files.copy(
                source,
                target,
                StandardCopyOption.COPY_ATTRIBUTES,
                StandardCopyOption.REPLACE_EXISTING
            );
        } catch (IOException exception) {
            throw new PatcherException("Failed to copy Sculk server transaction file", exception);
        }
    }

    private void requireRegularFileHash(final Path file, final String expectedSHA256) {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
            || Files.isSymbolicLink(file)
            || !expectedSHA256.equals(this.sha256Hasher.sha256(file))) {
            throw new PatcherException("Managed Sculk server file changed unexpectedly: " + file);
        }
    }

    private void requireEmptyDirectory(final Path directory) {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new PatcherException("Expected an empty Sculk server destination: " + directory);
        }
        try (Stream<Path> children = Files.list(directory)) {
            if (children.findAny().isPresent()) {
                throw new PatcherException("Sculk server destination changed before publication");
            }
        } catch (IOException exception) {
            throw new PatcherException("Failed to inspect Sculk server destination", exception);
        }
    }

    private void deleteOwnedTree(final Path root) {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(root)) {
            List<Path> ordered = paths.sorted(Comparator.reverseOrder()).toList();
            for (Path path : ordered) {
                BasicFileAttributes attributes = Files.readAttributes(
                    path,
                    BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS
                );
                if (attributes.isSymbolicLink() || attributes.isOther()) {
                    throw new PatcherException(
                        "Refusing to remove linked Sculk server transaction path: " + path
                    );
                }
                Files.deleteIfExists(path);
            }
        } catch (IOException exception) {
            throw new PatcherException("Failed to clean Sculk server transaction path", exception);
        }
    }

    private void after(final ServerInstallTransactionStage stage) throws IOException {
        this.observer.after(stage);
    }

    private static Path transactionRoot(final Path destination) {
        return ServerInstallLock.sibling(destination, TRANSACTION_SUFFIX);
    }
}
