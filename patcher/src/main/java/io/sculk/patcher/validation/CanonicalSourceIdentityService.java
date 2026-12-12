package io.sculk.patcher.validation;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.validation.SourceTreeIdentity.WorkingTreeState;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

public final class CanonicalSourceIdentityService {
    private static final int BUFFER_SIZE = 16 * 1024;

    public SourceTreeIdentity identify(final Path workspace) {
        Path root = requireWorkspace(workspace);

        GitSnapshot git = this.gitSnapshot(root);
        List<String> paths = git.available()
            ? git.paths()
            : this.fallbackPaths(root);
        return new SourceTreeIdentity(
            git.commitSHA(),
            git.available() ? (git.dirty() ? WorkingTreeState.DIRTY : WorkingTreeState.CLEAN) : WorkingTreeState.UNAVAILABLE,
            git.available() && !git.dirty()
                ? this.canonicalCommitDigest(root, git.commitSHA().orElseThrow())
                : this.canonicalDigest(root, paths)
        );
    }

    public SourceTreeIdentity identifyCommit(final Path workspace, final String commitSHA) {
        Path root = requireWorkspace(workspace);
        if (commitSHA == null || !commitSHA.matches("[0-9a-f]{40}")) {
            throw new PatcherException("Source provenance requires a full commit SHA");
        }
        CommandResult revision = run(
            root,
            List.of("git", "rev-parse", "--verify", commitSHA + "^{commit}")
        );
        if (revision.exitCode() != 0 || !commitSHA.equals(revision.stdoutText().trim())) {
            throw new PatcherException("Source provenance commit is unavailable: " + commitSHA);
        }
        return new SourceTreeIdentity(
            Optional.of(commitSHA),
            WorkingTreeState.CLEAN,
            this.canonicalCommitDigest(root, commitSHA)
        );
    }

    public boolean verifiesProvenance(
        final Path workspace,
        final SourceTreeIdentity evidenceSource,
        final SourceTreeIdentity releaseSource
    ) {
        if (evidenceSource == null
            || releaseSource == null
            || !evidenceSource.cleanCommit()
            || !releaseSource.cleanCommit()
            || !evidenceSource.canonicalSourceSHA256().equals(
                releaseSource.canonicalSourceSHA256()
            )) {
            return false;
        }
        String evidenceCommit = evidenceSource.commitSHA().orElseThrow();
        String releaseCommit = releaseSource.commitSHA().orElseThrow();
        SourceTreeIdentity committedEvidence = this.identifyCommit(workspace, evidenceCommit);
        SourceTreeIdentity committedRelease = this.identifyCommit(workspace, releaseCommit);
        if (!evidenceSource.canonicalSourceSHA256().equals(
                committedEvidence.canonicalSourceSHA256()
            )
            || !releaseSource.canonicalSourceSHA256().equals(
                committedRelease.canonicalSourceSHA256()
            )) {
            return false;
        }
        CommandResult ancestry = run(
            requireWorkspace(workspace),
            List.of("git", "merge-base", "--is-ancestor", evidenceCommit, releaseCommit)
        );
        if (ancestry.exitCode() == 0) {
            return true;
        }
        if (ancestry.exitCode() == 1) {
            return false;
        }
        throw new PatcherException("Failed to verify evidence-to-release Git ancestry");
    }

    private GitSnapshot gitSnapshot(final Path root) {
        CommandResult revision = run(root, List.of("git", "rev-parse", "--verify", "HEAD"));
        CommandResult files = run(root, List.of(
            "git", "ls-files", "-z", "--cached", "--others", "--exclude-standard"
        ));
        CommandResult status = run(root, List.of(
            "git", "status", "--porcelain=v1", "-z", "--untracked-files=all"
        ));
        String commit = revision.stdoutText().trim();
        if (revision.exitCode() != 0 || files.exitCode() != 0 || status.exitCode() != 0
            || !commit.matches("[0-9a-f]{40}")) {
            return GitSnapshot.unavailable();
        }
        return new GitSnapshot(
            true,
            Optional.of(commit),
            nulSeparated(files.stdout()),
            status.stdout().length > 0
        );
    }

    private List<String> fallbackPaths(final Path root) {
        try (var paths = Files.walk(root)) {
            List<Path> entries = paths
                .filter(path -> !path.equals(root))
                .sorted(Comparator.comparing(path -> portable(root.relativize(path))))
                .toList();
            List<String> files = new ArrayList<>();
            for (Path entry : entries) {
                String relative = portable(root.relativize(entry));
                if (!includedFallbackPath(relative)) {
                    continue;
                }
                BasicFileAttributes attributes = Files.readAttributes(
                    entry,
                    BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS
                );
                if (attributes.isSymbolicLink() || attributes.isOther()) {
                    throw new PatcherException(
                        "Source identity contains an unsupported entry: " + relative
                    );
                }
                if (attributes.isRegularFile()) {
                    files.add(relative);
                }
            }
            return List.copyOf(files);
        } catch (IOException exception) {
            throw new PatcherException("Failed to enumerate source workspace", exception);
        }
    }

    private String canonicalDigest(final Path root, final List<String> rawPaths) {
        List<String> paths = rawPaths.stream()
            .map(CanonicalSourceIdentityService::normalizeRelative)
            .filter(CanonicalSourceIdentityService::includedIdentityPath)
            .distinct()
            .sorted(Comparator.naturalOrder())
            .toList();
        if (paths.isEmpty()) {
            throw new PatcherException("Canonical source identity has no inputs");
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            update(digest, "sculk-validation-source-v1".getBytes(StandardCharsets.UTF_8));
            for (String relative : paths) {
                Path file = root.resolve(relative.replace('/', java.io.File.separatorChar)).normalize();
                if (!file.startsWith(root)) {
                    throw new PatcherException("Source identity path escapes workspace: " + relative);
                }
                this.rejectLinkLikeSegments(root, file, relative);
                update(digest, relative.getBytes(StandardCharsets.UTF_8));
                if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
                    digest.update((byte) 'M');
                    continue;
                }
                BasicFileAttributes attributes = Files.readAttributes(
                    file,
                    BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS
                );
                if (!attributes.isRegularFile() || attributes.isSymbolicLink() || Files.isSymbolicLink(file)) {
                    throw new PatcherException("Source identity contains unsupported entry: " + relative);
                }
                digest.update((byte) 'F');
                digest.update(ByteBuffer.allocate(Long.BYTES).putLong(attributes.size()).array());
                long total = 0L;
                byte[] buffer = new byte[BUFFER_SIZE];
                try (InputStream input = Files.newInputStream(file)) {
                    int read;
                    while ((read = input.read(buffer)) != -1) {
                        if (read > 0) {
                            digest.update(buffer, 0, read);
                            total += read;
                        }
                    }
                }
                if (total != attributes.size()) {
                    throw new PatcherException("Source changed while hashing: " + relative);
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (IOException | NoSuchAlgorithmException exception) {
            throw new PatcherException("Failed to calculate canonical source identity", exception);
        }
    }

    private String canonicalCommitDigest(final Path root, final String commitSHA) {
        CommandResult tree = run(root, List.of(
            "git", "ls-tree", "-rz", "--long", "--full-tree", commitSHA, "--"
        ));
        if (tree.exitCode() != 0) {
            throw new PatcherException("Failed to enumerate source provenance commit");
        }
        Map<String, GitTreeEntry> entries = new LinkedHashMap<>();
        for (String record : nulSeparated(tree.stdout())) {
            int tab = record.indexOf('\t');
            if (tab < 0) {
                throw new PatcherException("Malformed Git source provenance tree entry");
            }
            String relative = normalizeRelative(record.substring(tab + 1));
            if (!includedIdentityPath(relative)) {
                continue;
            }
            String[] metadata = record.substring(0, tab).trim().split(" +");
            if (metadata.length != 4
                || !metadata[0].matches("100(?:644|755)")
                || !"blob".equals(metadata[1])
                || !metadata[2].matches("[0-9a-f]{40}")
                || !metadata[3].matches("(?:0|[1-9][0-9]*)")) {
                throw new PatcherException(
                    "Source provenance contains an unsupported entry: " + relative
                );
            }
            long size;
            try {
                size = Long.parseLong(metadata[3]);
            } catch (NumberFormatException exception) {
                throw new PatcherException(
                    "Source provenance entry size is invalid: " + relative,
                    exception
                );
            }
            if (entries.put(relative, new GitTreeEntry(metadata[2], size)) != null) {
                throw new PatcherException(
                    "Source provenance contains duplicate canonical path: " + relative
                );
            }
        }
        if (entries.isEmpty()) {
            throw new PatcherException("Canonical source provenance identity has no inputs");
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            update(digest, "sculk-validation-source-v1".getBytes(StandardCharsets.UTF_8));
            for (Map.Entry<String, GitTreeEntry> item : entries.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .toList()) {
                CommandResult blob = run(root, List.of(
                    "git", "cat-file", "blob", item.getValue().objectSHA()
                ));
                if (blob.exitCode() != 0 || blob.stdout().length != item.getValue().size()) {
                    throw new PatcherException(
                        "Source provenance blob identity is invalid: " + item.getKey()
                    );
                }
                update(digest, item.getKey().getBytes(StandardCharsets.UTF_8));
                digest.update((byte) 'F');
                digest.update(ByteBuffer.allocate(Long.BYTES)
                    .putLong(item.getValue().size())
                    .array());
                digest.update(blob.stdout());
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException exception) {
            throw new PatcherException("Failed to calculate source provenance identity", exception);
        }
    }

    private void rejectLinkLikeSegments(
        final Path root,
        final Path file,
        final String relative
    ) throws IOException {
        Path current = root;
        Path path = root.relativize(file);
        for (int index = 0; index < path.getNameCount(); index++) {
            current = current.resolve(path.getName(index));
            if (!Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
                return;
            }
            BasicFileAttributes attributes = Files.readAttributes(
                current,
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            boolean finalSegment = index == path.getNameCount() - 1;
            if (attributes.isSymbolicLink() || attributes.isOther()) {
                throw new PatcherException(
                    "Source identity contains a linked path segment: " + relative
                );
            }
            if (!finalSegment && !attributes.isDirectory()) {
                throw new PatcherException(
                    "Source identity path is blocked by a non-directory: " + relative
                );
            }
        }
    }

    private static boolean includedIdentityPath(final String path) {
        if (path.equals("manifests/validation-status.json")
            || path.equals("manifests/manual-smoke-evidence.json")) {
            return false;
        }
        return path.equals(".gitignore")
            || path.equals("gradlew")
            || path.equals("gradlew.bat")
            || path.equals("build.gradle.kts")
            || path.equals("settings.gradle.kts")
            || path.equals("gradle.properties")
            || path.startsWith("gradle/")
            || path.startsWith("installer/")
            || path.startsWith("patcher/")
            || path.startsWith("overlays/")
            || path.startsWith("patches/")
            || path.equals("assets.sculk")
            || path.startsWith("manifests/")
            || path.startsWith("tools/")
            || path.startsWith("scripts/")
            || path.startsWith(".github/");
    }

    private static boolean includedFallbackPath(final String path) {
        return (path.equals("gradle/wrapper/gradle-wrapper.jar") || !path.endsWith(".jar"))
            && !path.endsWith(".class")
            && !path.contains("/build/")
            && !path.startsWith("build/")
            && !path.startsWith(".git/")
            && !path.startsWith(".gradle/")
            && !path.startsWith(".cache/")
            && !path.startsWith(".generated/")
            && !path.startsWith(".secrets/")
            && !path.startsWith("_/")
            && !path.contains("/node_modules/")
            && includedIdentityPath(path);
    }

    private static String normalizeRelative(final String value) {
        String normalized = value.replace('\\', '/');
        Path path = Path.of(normalized).normalize();
        if (path.isAbsolute() || normalized.startsWith("../") || normalized.equals("..")) {
            throw new PatcherException("Unsafe source identity path: " + value);
        }
        return portable(path);
    }

    private static String portable(final Path path) {
        return path.toString().replace('\\', '/');
    }

    private static List<String> nulSeparated(final byte[] bytes) {
        List<String> values = new ArrayList<>();
        int start = 0;
        for (int index = 0; index <= bytes.length; index++) {
            if (index == bytes.length || bytes[index] == 0) {
                if (index > start) {
                    values.add(new String(bytes, start, index - start, StandardCharsets.UTF_8));
                }
                start = index + 1;
            }
        }
        return values;
    }

    private static void update(final MessageDigest digest, final byte[] bytes) {
        digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
        digest.update(bytes);
    }

    private static Path requireWorkspace(final Path workspace) {
        Path root = workspace.toAbsolutePath().normalize();
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(root)) {
            throw new PatcherException("Source workspace must be an unlinked directory: " + root);
        }
        return root;
    }

    private static CommandResult run(final Path root, final List<String> command) {
        ProcessBuilder builder = new ProcessBuilder(command)
            .directory(root.toFile())
            .redirectErrorStream(false);
        try {
            Process process = builder.start();
            ByteArrayOutputStream stdout = new ByteArrayOutputStream();
            ByteArrayOutputStream stderr = new ByteArrayOutputStream();
            Thread stdoutReader = Thread.startVirtualThread(() -> transfer(process.getInputStream(), stdout));
            Thread stderrReader = Thread.startVirtualThread(() -> transfer(process.getErrorStream(), stderr));
            int exitCode = process.waitFor();
            stdoutReader.join();
            stderrReader.join();
            return new CommandResult(exitCode, stdout.toByteArray());
        } catch (IOException exception) {
            return new CommandResult(-1, new byte[0]);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new PatcherException("Interrupted while identifying source revision", exception);
        }
    }

    private static void transfer(final InputStream input, final ByteArrayOutputStream output) {
        try (input; output) {
            input.transferTo(output);
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private record CommandResult(int exitCode, byte[] stdout) {
        private String stdoutText() {
            return new String(this.stdout, StandardCharsets.US_ASCII);
        }
    }

    private record GitTreeEntry(String objectSHA, long size) {
    }

    private record GitSnapshot(
        boolean available,
        Optional<String> commitSHA,
        List<String> paths,
        boolean dirty
    ) {
        private static GitSnapshot unavailable() {
            return new GitSnapshot(false, Optional.empty(), List.of(), false);
        }
    }
}
