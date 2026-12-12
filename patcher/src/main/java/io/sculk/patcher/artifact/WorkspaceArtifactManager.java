package io.sculk.patcher.artifact;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.io.OfficialJarDownloader;
import io.sculk.patcher.io.SHA1Verifier;
import io.sculk.patcher.io.WorkspacePathValidator;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

public final class WorkspaceArtifactManager {
    private static final Pattern SNAPSHOT_VERSION = Pattern.compile("^(\\d+\\.\\d+)-snapshot-(\\d+)$");
    private static final Duration INCOMPLETE_SESSION_GRACE = Duration.ofSeconds(30);

    private final Path workspace;
    private final WorkspacePathValidator pathValidator;
    private final WorkspaceTreeDeleter treeDeleter;

    public WorkspaceArtifactManager(final Path workspace, final WorkspacePathValidator pathValidator) {
        this.workspace = workspace.toAbsolutePath().normalize();
        this.pathValidator = pathValidator;
        this.pathValidator.resolveInside(this.workspace, this.workspace);
        this.treeDeleter = new WorkspaceTreeDeleter(this.workspace, pathValidator);
    }

    public Path workspace() {
        return this.workspace;
    }

    public Path transactionRoot() {
        return this.pathValidator.resolveInside(this.workspace, WorkspaceArtifactPaths.sessionRoot());
    }

    WorkspaceMutationLock acquireWorkspaceLock() {
        return WorkspaceMutationLock.acquire(this.workspace, this.pathValidator);
    }

    void recoverRuntimePublications() {
        Path root = this.pathValidator.revalidateForMutation(this.workspace, WorkspaceArtifactPaths.runtimeOutputRoot());
        new io.sculk.patcher.patch.LocalRuntimePublicationRecovery(this.pathValidator).recover(root);
    }

    public OfficialArtifactSession openSession(
        final OfficialJarDownloader downloader,
        final SHA1Verifier verifier
    ) {
        Path sessionRoot = this.pathValidator.resolveInside(
            this.transactionRoot(),
            Path.of(UUID.randomUUID().toString())
        );
        return new OfficialArtifactSession(this, sessionRoot, downloader, verifier, this.pathValidator);
    }

    public List<Path> recoverInterruptedTransactions() {
        Path root = this.pathValidator.revalidateForMutation(this.workspace, this.transactionRoot());
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }

        List<Path> removed = new ArrayList<>();
        try (Stream<Path> children = Files.list(root)) {
            for (Path child : children.sorted(Comparator.comparing(Path::toString)).toList()) {
                Path checked = this.pathValidator.resolveInside(root, child);
                if (!Files.isDirectory(checked, LinkOption.NOFOLLOW_LINKS)
                    || this.hasActiveLease(checked)
                    || this.isRecentlyCreatedWithoutLease(checked)) {
                    continue;
                }
                this.deleteOwnedTree(root, checked);
                removed.add(checked);
            }
        } catch (IOException exception) {
            throw new PatcherException("Failed to recover interrupted Sculk artefact transactions", exception);
        }
        this.removeEmptySessionRoots();
        return List.copyOf(removed);
    }

    public List<Path> pruneSupersededSnapshots(
        final Path artifactRoot,
        final String verifiedReplacement,
        final Set<Path> activeLeasePaths,
        final boolean apply
    ) {
        Path root = this.pathValidator.resolveInside(this.workspace, artifactRoot);
        Matcher replacement = SNAPSHOT_VERSION.matcher(verifiedReplacement);
        if (!replacement.matches() || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }

        String lineage = replacement.group(1);
        int replacementSequence = Integer.parseInt(replacement.group(2));
        Set<Path> normalizedLeases = activeLeasePaths.stream()
            .map(path -> path.toAbsolutePath().normalize())
            .collect(java.util.stream.Collectors.toUnmodifiableSet());
        List<Path> removed = new ArrayList<>();
        try (Stream<Path> candidates = Files.list(root)) {
            for (Path candidate : candidates.sorted(Comparator.comparing(Path::toString)).toList()) {
                Path checked = this.pathValidator.resolveInside(root, candidate);
                Matcher parsed = SNAPSHOT_VERSION.matcher(checked.getFileName().toString());
                if (!parsed.matches()
                    || !lineage.equals(parsed.group(1))
                    || Integer.parseInt(parsed.group(2)) >= replacementSequence
                    || normalizedLeases.stream().anyMatch(lease -> lease.startsWith(checked))) {
                    continue;
                }
                if (apply) {
                    this.deleteOwnedTree(root, checked);
                }
                removed.add(checked);
            }
        } catch (IOException exception) {
            throw new PatcherException("Failed to prune superseded Sculk snapshot artefacts", exception);
        }
        return List.copyOf(removed);
    }

    void deleteSession(final Path sessionRoot) {
        this.deleteOwnedTree(this.transactionRoot(), sessionRoot);
        this.removeEmptySessionRoots();
    }

    private void removeEmptySessionRoots() {
        this.deleteEmptyDirectory(this.transactionRoot());
        this.deleteEmptyDirectory(this.pathValidator.resolveInside(
            this.workspace,
            WorkspaceArtifactPaths.temporaryRoot()
        ));
    }

    private void deleteEmptyDirectory(final Path directory) {
        Path checked = this.pathValidator.revalidateForDeletion(this.workspace, directory);
        try {
            Files.deleteIfExists(checked);
        } catch (DirectoryNotEmptyException ignored) {
            // Another active operation still owns this shared parent.
        } catch (IOException exception) {
            throw new PatcherException("Failed to remove empty Sculk temporary directory " + checked, exception);
        }
    }

    void deleteOwnedTree(final Path boundary, final Path target) {
        this.treeDeleter.deleteOwnedTree(boundary, target);
    }

    private boolean hasActiveLease(final Path transaction) {
        Path lease = this.pathValidator.resolveInside(transaction, Path.of(".lease"));
        if (!Files.isRegularFile(lease, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        lease = this.pathValidator.revalidateForMutation(this.workspace, lease);
        try (FileChannel channel = FileChannel.open(
                 lease,
                 StandardOpenOption.WRITE,
                 LinkOption.NOFOLLOW_LINKS
             );
             FileLock lock = channel.tryLock()) {
            return lock == null;
        } catch (OverlappingFileLockException exception) {
            return true;
        } catch (IOException exception) {
            return true;
        }
    }

    private boolean isRecentlyCreatedWithoutLease(final Path transaction) {
        Path lease = this.pathValidator.resolveInside(transaction, Path.of(".lease"));
        if (Files.exists(lease, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        try {
            Path checkedTransaction = this.pathValidator.revalidateForMutation(this.workspace, transaction);
            FileTime modified = Files.getLastModifiedTime(checkedTransaction, LinkOption.NOFOLLOW_LINKS);
            return modified.toInstant().isAfter(Instant.now().minus(INCOMPLETE_SESSION_GRACE));
        } catch (IOException exception) {
            return true;
        }
    }
}
