package io.sculk.patcher.artifact;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.io.SHA256Hasher;
import io.sculk.patcher.validation.RuntimeBuildEvidenceLoader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

public final class WorkspaceHygienePolicy {
    private static final Duration INCOMPLETE_SESSION_GRACE = Duration.ofSeconds(30);
    private static final List<Path> OWNED_EPHEMERAL_ROOTS = List.of(
        WorkspaceArtifactPaths.temporaryRoot(),
        Path.of(".cache", "mojang"),
        Path.of(".cache", "smoke"),
        Path.of(".cache", "gradle"),
        Path.of(".generated"),
        Path.of("build", "tmp", "sculk"),
        Path.of("build", "smoke")
    );
    private static final List<Path> EMPTY_OWNED_PARENT_ROOTS = List.of(Path.of(".cache"));

    private final Path workspace;
    private final WorkspacePathValidator pathValidator;
    private final WorkspaceTreeDeleter treeDeleter;

    public WorkspaceHygienePolicy(final Path workspace, final WorkspacePathValidator pathValidator) {
        this.workspace = workspace.toAbsolutePath().normalize();
        this.pathValidator = pathValidator;
        this.pathValidator.resolveInside(this.workspace, this.workspace);
        this.treeDeleter = new WorkspaceTreeDeleter(this.workspace, pathValidator);
    }

    public WorkspaceHygieneReport purge(
        final String commandName,
        final ArtifactRetentionPolicy retention,
        final Set<Path> retainedPaths,
        final boolean dryRun
    ) {
        Set<Path> retained = this.validateRetention(retention, retainedPaths);
        return this.purgeRetaining(commandName, retained, dryRun);
    }

    WorkspaceHygieneReport purgeCommand(
        final String commandName, final ArtifactRetentionPolicy retention,
        final Set<Path> requested, final Set<Path> inherited
    ) {
        Set<Path> retained = new java.util.HashSet<>(this.validateRetention(retention, requested));
        inherited.forEach(path -> retained.add(this.pathValidator.revalidateForMutation(this.workspace, path)));
        return this.purgeRetaining(commandName, Set.copyOf(retained), false);
    }

    private WorkspaceHygieneReport purgeRetaining(
        final String commandName, final Set<Path> retained, final boolean dryRun
    ) {
        List<Path> removed = new ArrayList<>();
        for (Path relativeRoot : OWNED_EPHEMERAL_ROOTS) {
            Path root = this.pathValidator.resolveInside(this.workspace, relativeRoot);
            if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            Set<Path> protectedPaths = this.activeTransactionPaths(root);
            Set<Path> effectiveRetained = java.util.stream.Stream.concat(retained.stream(), protectedPaths.stream())
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
            if (effectiveRetained.stream().noneMatch(path -> path.startsWith(root))) {
                if (!dryRun) {
                    this.deleteTree(root, effectiveRetained);
                }
                removed.add(root);
                continue;
            }
            List<Path> plannedRemovals = this.unretainedChildren(root, effectiveRetained);
            if (!dryRun) {
                this.deleteTree(root, effectiveRetained);
            }
            removed.addAll(plannedRemovals);
        }
        removed.addAll(this.removeEmptyOwnedParentRoots(dryRun));
        return new WorkspaceHygieneReport(
            commandName,
            dryRun,
            removed,
            retained.stream().toList(),
            List.of(),
            List.of()
        );
    }

    public WorkspaceHygieneReport verify(
        final String commandName,
        final ArtifactRetentionPolicy retention,
        final Set<Path> retainedPaths
    ) {
        Set<Path> retained = this.validateRetention(retention, retainedPaths);
        return this.verifyRetaining(commandName, retained);
    }

    WorkspaceHygieneReport verifyCommand(
        final String commandName, final ArtifactRetentionPolicy retention,
        final Set<Path> requested, final Set<Path> inherited
    ) {
        Set<Path> retained = new java.util.HashSet<>(this.validateRetention(retention, requested));
        inherited.forEach(path -> retained.add(this.pathValidator.revalidateForMutation(this.workspace, path)));
        WorkspaceHygieneReport report = this.verifyRetaining(commandName, Set.copyOf(retained));
        if (!report.clean()) {
            throw new PatcherException("Command left forbidden Minecraft artefacts: " + report.forbiddenPaths());
        }
        return report;
    }

    private WorkspaceHygieneReport verifyRetaining(final String commandName, final Set<Path> retained) {
        List<Path> forbidden = new ArrayList<>();
        for (Path relativeRoot : OWNED_EPHEMERAL_ROOTS) {
            Path root = this.pathValidator.resolveInside(this.workspace, relativeRoot);
            if (!Files.exists(root)) {
                continue;
            }
            forbidden.addAll(this.unretainedChildren(root, retained));
        }
        this.findForbiddenWorkspaceArtifacts(forbidden, retained);
        return new WorkspaceHygieneReport(
            commandName,
            false,
            List.of(),
            retained.stream().toList(),
            forbidden,
            List.of()
        );
    }

    public WorkspaceHygieneReport verifyClean(
        final String commandName,
        final ArtifactRetentionPolicy retention,
        final Set<Path> retainedPaths
    ) {
        WorkspaceHygieneReport report = this.verify(commandName, retention, retainedPaths);
        if (!report.clean()) {
            throw new PatcherException(
                "Workspace contains forbidden Minecraft artefacts: "
                    + String.join(", ", report.forbiddenPaths().stream().map(Path::toString).toList())
            );
        }
        return report;
    }

    private Set<Path> validateRetention(
        final ArtifactRetentionPolicy retention,
        final Set<Path> retainedPaths
    ) {
        Set<Path> retained = retainedPaths.stream()
            .map(path -> this.pathValidator.resolveInside(this.workspace, path))
            .collect(java.util.stream.Collectors.toUnmodifiableSet());
        if (retention == ArtifactRetentionPolicy.KEEP_NO_LOCAL_OUTPUT && !retained.isEmpty()) {
            throw new PatcherException("KEEP_NO_LOCAL_OUTPUT does not permit retained workspace paths");
        }
        Path runtimeRoot = this.pathValidator.resolveInside(this.workspace, Path.of(".generated", "runtime"));
        Path reportRoot = this.pathValidator.resolveInside(this.workspace, Path.of("build", "reports", "sculk"));
        for (Path retainedPath : retained) {
            if (retention == ArtifactRetentionPolicy.KEEP_REQUESTED_RUNTIME_OUTPUT
                && !retainedPath.startsWith(runtimeRoot)) {
                throw new PatcherException("Runtime retention path is outside .generated/runtime: " + retainedPath);
            }
            if (retention == ArtifactRetentionPolicy.KEEP_EXPLICIT_DEBUG_EVIDENCE
                && !retainedPath.startsWith(reportRoot)) {
                throw new PatcherException("Debug-evidence retention path is outside build/reports/sculk: " + retainedPath);
            }
        }
        return retained;
    }

    // A command's output policy does not revoke earlier, verified build ownership.
    Set<Path> existingRuntimeOutputs() {
        Path root = this.pathValidator.revalidateForMutation(this.workspace, WorkspaceArtifactPaths.runtimeOutputRoot());
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
            return Set.of();
        }
        Set<Path> retained = new java.util.HashSet<>();
        try (Stream<Path> versions = Files.list(root)) {
            for (Path version : versions.sorted().toList()) {
                String id = version.getFileName().toString();
                if (id.equals("_")) {
                    continue;
                }
                if (!id.matches("[0-9]+\\.[0-9]+(?:\\.[0-9]+)?")) {
                    throw new PatcherException("Unrecognised existing runtime output: " + version);
                }
                this.pathValidator.revalidateForMutation(this.workspace, version);
                try (Stream<Path> targets = Files.list(version)) {
                    for (Path target : targets.sorted().toList()) {
                        String name = target.getFileName().toString();
                        if (!name.equals("client") && !name.equals("server")) {
                            throw new PatcherException("Unrecognised existing runtime target: " + target);
                        }
                        this.pathValidator.revalidateForMutation(this.workspace, target);
                        String prefix = "sculk-" + id + "-" + name;
                        Path jar = this.pathValidator.revalidateForMutation(this.workspace, target.resolve(prefix + ".jar"));
                        Path report = this.pathValidator.revalidateForMutation(this.workspace, target.resolve(prefix + ".build-report.txt"));
                        var identity = new RuntimeBuildEvidenceLoader().load(report).identity();
                        if (!id.equals(identity.minecraftVersion()) || !name.equals(identity.target().id())
                            || !identity.runtimeSHA256().equals(new SHA256Hasher().sha256(jar))) {
                            throw new PatcherException("Existing runtime does not match its build evidence: " + target);
                        }
                        try (Stream<Path> entries = Files.list(target)) {
                            for (Path entry : entries.toList()) {
                                this.pathValidator.revalidateForMutation(this.workspace, entry);
                                if (!Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)
                                    || !(entry.equals(jar) || entry.equals(report)
                                        || name.equals("server") && entry.getFileName().toString().equals("server-icon.png"))) {
                                    throw new PatcherException("Unexpected retained runtime content: " + entry);
                                }
                            }
                        }
                        retained.add(target);
                    }
                }
            }
            return Set.copyOf(retained);
        } catch (IOException exception) {
            throw new PatcherException("Cannot establish ownership of existing runtime outputs", exception);
        }
    }

    private List<Path> unretainedChildren(final Path root, final Set<Path> retained) {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        try (Stream<Path> paths = Files.walk(root)) {
            List<Path> result = paths
                .filter(path -> !path.equals(root))
                .filter(path -> retained.stream().noneMatch(retainedPath ->
                    path.startsWith(retainedPath) || retainedPath.startsWith(path)))
                .toList();
            if (result.isEmpty()
                && retained.stream().noneMatch(path -> path.startsWith(root))
                && this.hasEntries(root)) {
                return List.of(root);
            }
            return result;
        } catch (IOException exception) {
            throw new PatcherException("Failed to inspect owned Sculk artefact root " + root, exception);
        }
    }

    private void deleteTree(final Path root, final Set<Path> retained) {
        boolean hasProtectedPath = retained.stream().anyMatch(retainedPath ->
            retainedPath.startsWith(root) || root.startsWith(retainedPath));
        if (!hasProtectedPath) {
            this.treeDeleter.deleteOwnedTree(this.workspace, root);
            return;
        }
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Path resolved = this.pathValidator.resolveInside(root, path);
                boolean retainPath = retained.stream().anyMatch(retainedPath ->
                    resolved.startsWith(retainedPath) || retainedPath.startsWith(resolved));
                if (!retainPath) {
                    Path checked = this.pathValidator.revalidateForDeletion(this.workspace, resolved);
                    Files.deleteIfExists(checked);
                }
            }
        } catch (IOException exception) {
            throw new PatcherException("Failed to remove owned Sculk artefact root " + root, exception);
        }
    }

    private List<Path> removeEmptyOwnedParentRoots(final boolean dryRun) {
        List<Path> removed = new ArrayList<>();
        for (Path relativeRoot : EMPTY_OWNED_PARENT_ROOTS) {
            Path root = this.pathValidator.resolveInside(this.workspace, relativeRoot);
            if (!Files.isDirectory(root, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            try {
                if (this.hasEntries(root)) {
                    continue;
                }
                if (!dryRun) {
                    Files.deleteIfExists(this.pathValidator.revalidateForDeletion(this.workspace, root));
                }
                removed.add(root);
            } catch (IOException exception) {
                throw new PatcherException("Failed to remove empty owned Sculk artefact parent " + root, exception);
            }
        }
        return removed;
    }

    private void findForbiddenWorkspaceArtifacts(final List<Path> forbidden, final Set<Path> retained) {
        try (Stream<Path> paths = Files.walk(this.workspace)) {
            for (Path path : paths.toList()) {
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                    || retained.stream().anyMatch(path::startsWith)) {
                    continue;
                }
                String name = path.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
                if (name.equals("client.jar")
                    || name.equals("server.jar")
                    || name.endsWith(".hprof")
                    || name.matches("sculk-.+-(client|server)\\.jar")) {
                    forbidden.add(path);
                }
            }
        } catch (IOException exception) {
            throw new PatcherException("Failed to inspect Sculk workspace", exception);
        }
    }

    private boolean hasEntries(final Path directory) throws IOException {
        try (Stream<Path> entries = Files.list(directory)) {
            return entries.findAny().isPresent();
        }
    }

    private Set<Path> activeTransactionPaths(final Path root) {
        Path temporaryRoot = this.pathValidator.resolveInside(
            this.workspace,
            WorkspaceArtifactPaths.temporaryRoot()
        );
        Path transactionRoot = this.pathValidator.resolveInside(
            this.workspace,
            WorkspaceArtifactPaths.sessionRoot()
        );
        if (!root.equals(temporaryRoot) || !Files.isDirectory(transactionRoot, LinkOption.NOFOLLOW_LINKS)) {
            return Set.of();
        }
        try (Stream<Path> children = Files.list(transactionRoot)) {
            return children
                .filter(path -> Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS))
                .filter(path -> this.hasActiveLease(path) || this.isRecentlyCreatedWithoutLease(path))
                .map(Path::toAbsolutePath)
                .map(Path::normalize)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        } catch (IOException exception) {
            throw new PatcherException("Failed to inspect active Sculk artefact leases", exception);
        }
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
            return Files.getLastModifiedTime(checkedTransaction, LinkOption.NOFOLLOW_LINKS).toInstant()
                .isAfter(Instant.now().minus(INCOMPLETE_SESSION_GRACE));
        } catch (IOException exception) {
            return true;
        }
    }
}
