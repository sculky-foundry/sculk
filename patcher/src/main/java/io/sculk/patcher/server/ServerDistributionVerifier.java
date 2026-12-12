package io.sculk.patcher.server;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.SculkBuildVersion;
import io.sculk.patcher.io.SHA256Hasher;
import io.sculk.patcher.patch.RuntimeClassFileVersionVerifier;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Locale;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

public final class ServerDistributionVerifier {
    private final SHA256Hasher sha256Hasher;
    private final ServerManagedFilePolicy managedFilePolicy;

    public ServerDistributionVerifier(final SHA256Hasher sha256Hasher) {
        this.sha256Hasher = sha256Hasher;
        this.managedFilePolicy = new ServerManagedFilePolicy();
    }

    public ServerInstallManifest verify(
        final Path root,
        final String minecraftVersion,
        final ServerLauncherPlatform platform,
        final String expectedRuntimeSHA256,
        final boolean exactLayout
    ) {
        Path normalizedRoot = root.toAbsolutePath().normalize();
        this.requireUnlinkedDirectory(normalizedRoot);
        ServerInstallManifest manifest = ServerInstallManifest.read(
            normalizedRoot.resolve(ServerManagedFilePolicy.INSTALL_MANIFEST)
        );
        if (!SculkBuildVersion.current().equals(manifest.sculkVersion())
            || !minecraftVersion.equals(manifest.minecraftVersion())
            || !"server".equals(manifest.target())
            || manifest.platform() != platform
            || !expectedRuntimeSHA256.equals(manifest.runtimeSHA256())) {
            throw new PatcherException("Sculk server distribution identity mismatch");
        }

        Set<String> expectedManaged = new TreeSet<>(
            this.managedFilePolicy.managedFiles(minecraftVersion, platform)
        );
        String legacyLauncher = ServerManagedFilePolicy.legacyLauncherName(minecraftVersion);
        if (platform == ServerLauncherPlatform.WINDOWS && manifest.managedFiles().containsKey(legacyLauncher)) {
            expectedManaged.add(legacyLauncher);
        }
        if (!manifest.managedFiles().keySet().equals(expectedManaged)) {
            throw new PatcherException("Sculk server managed file set is incomplete");
        }
        for (Map.Entry<String, String> entry : manifest.managedFiles().entrySet()) {
            Path file = normalizedRoot.resolve(entry.getKey()).normalize();
            if (!file.startsWith(normalizedRoot)
                || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(file)
                || !entry.getValue().equals(this.sha256Hasher.sha256(file))) {
                throw new PatcherException(
                    "Sculk server managed file failed SHA-256 verification: " + entry.getKey()
                );
            }
        }

        Path runtime = normalizedRoot.resolve(ServerManagedFilePolicy.runtimeJarName(minecraftVersion));
        if (!expectedRuntimeSHA256.equals(this.sha256Hasher.sha256(runtime))) {
            throw new PatcherException("Sculk server runtime SHA-256 mismatch");
        }
        new RuntimeClassFileVersionVerifier().verify(runtime);
        this.verifyChecksums(normalizedRoot, manifest);
        Path eula = normalizedRoot.resolve(ServerManagedFilePolicy.EULA_FILE);
        if (!Files.isRegularFile(eula, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(eula)) {
            throw new PatcherException("Sculk server EULA.md is missing");
        }
        this.verifyEula(eula);
        if (exactLayout) {
            this.verifyExactLayout(normalizedRoot, expectedManaged);
        }
        return manifest;
    }

    private void verifyEula(final Path eula) {
        try {
            String value = Files.readString(eula).trim().toUpperCase(Locale.ROOT);
            if (!"EULA=TRUE".equals(value) && !"EULA=FALSE".equals(value)) {
                throw new PatcherException(
                    "Sculk server EULA.md must contain exactly EULA=TRUE or EULA=FALSE"
                );
            }
        } catch (IOException exception) {
            throw new PatcherException("Failed to read Sculk server EULA.md", exception);
        }
    }

    private void verifyChecksums(
        final Path root,
        final ServerInstallManifest manifest
    ) {
        Path checksums = root.resolve(ServerManagedFilePolicy.CHECKSUMS);
        Map<String, String> actual = new LinkedHashMap<>();
        this.requireUnlinkedRegularFile(checksums);
        try {
            for (String line : Files.readAllLines(checksums)) {
                if (line.isBlank()) {
                    continue;
                }
                String[] fields = line.split("  ", -1);
                if (fields.length != 2 || !fields[0].matches("[0-9a-f]{64}")) {
                    throw new PatcherException("Malformed Sculk server SHA256SUMS row");
                }
                this.managedFilePolicy.requireSafeRelativePath(fields[1]);
                if (actual.put(fields[1], fields[0]) != null) {
                    throw new PatcherException("Duplicate path in Sculk server SHA256SUMS");
                }
            }
        } catch (IOException exception) {
            throw new PatcherException("Failed to read Sculk server SHA256SUMS", exception);
        }

        Map<String, String> expected = new LinkedHashMap<>(manifest.managedFiles());
        expected.remove(ServerManagedFilePolicy.CHECKSUMS);
        if (!actual.equals(expected)) {
            throw new PatcherException("Sculk server SHA256SUMS does not match managed files");
        }
    }

    private void verifyExactLayout(final Path root, final Set<String> managedFiles) {
        Set<String> expected = new TreeSet<>(managedFiles);
        expected.add(ServerManagedFilePolicy.EULA_FILE);
        expected.add(ServerManagedFilePolicy.SERVER_PROPERTIES);
        expected.add(ServerManagedFilePolicy.INSTALL_MANIFEST);
        Set<String> actual = new TreeSet<>();
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path path : paths.filter(value -> !value.equals(root)).toList()) {
                if (Files.isSymbolicLink(path)) {
                    throw new PatcherException("Symbolic link in Sculk server distribution: " + path);
                }
                if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                    actual.add(root.relativize(path).toString().replace('\\', '/'));
                }
            }
        } catch (IOException exception) {
            throw new PatcherException("Failed to inspect Sculk server distribution", exception);
        }
        if (!actual.equals(expected)) {
            throw new PatcherException(
                "Unexpected Sculk server distribution layout: missing="
                    + difference(expected, actual)
                    + ", extra="
                    + difference(actual, expected)
            );
        }
    }

    private void requireUnlinkedDirectory(final Path root) {
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            throw new PatcherException("Sculk server distribution root is missing: " + root);
        }
        try {
            BasicFileAttributes attributes = Files.readAttributes(
                root,
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            if (attributes.isSymbolicLink() || attributes.isOther()) {
                throw new PatcherException("Linked server distribution root: " + root);
            }
        } catch (IOException exception) {
            throw new PatcherException("Failed to validate Sculk server distribution paths", exception);
        }
    }

    private void requireUnlinkedRegularFile(final Path path) {
        try {
            BasicFileAttributes attributes = Files.readAttributes(
                path,
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            if (!attributes.isRegularFile() || attributes.isSymbolicLink() || attributes.isOther()) {
                throw new PatcherException("Linked or non-regular managed server file: " + path);
            }
        } catch (IOException exception) {
            throw new PatcherException("Failed to inspect managed server file: " + path, exception);
        }
    }

    private static Set<String> difference(final Set<String> left, final Set<String> right) {
        Set<String> values = new TreeSet<>(left);
        values.removeAll(right);
        return values;
    }
}
