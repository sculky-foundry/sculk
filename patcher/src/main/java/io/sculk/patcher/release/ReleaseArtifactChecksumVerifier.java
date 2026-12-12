package io.sculk.patcher.release;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.io.SHA256Hasher;
import io.sculk.patcher.io.WorkspacePathValidator;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public final class ReleaseArtifactChecksumVerifier {
    private static final Pattern SHA256 = Pattern.compile("^[0-9a-f]{64}$");

    private final WorkspacePathValidator pathValidator;
    private final SHA256Hasher hasher;

    public ReleaseArtifactChecksumVerifier(
        final WorkspacePathValidator pathValidator,
        final SHA256Hasher hasher
    ) {
        this.pathValidator = pathValidator;
        this.hasher = hasher;
    }

    public Map<String, String> verify(
        final Path workspace,
        final Path checksumManifest,
        final List<Path> requiredArtifacts
    ) {
        Path manifest = this.pathValidator.resolveInside(workspace, checksumManifest);
        if (!Files.isRegularFile(manifest, LinkOption.NOFOLLOW_LINKS)) {
            throw new PatcherException("Release artefact checksum manifest is missing: " + checksumManifest);
        }

        Map<String, String> expected = this.readManifest(manifest);
        Set<String> required = requiredArtifacts.stream()
            .map(Path::normalize)
            .map(ReleaseArtifactChecksumVerifier::portablePath)
            .collect(Collectors.toUnmodifiableSet());
        if (!expected.keySet().equals(required)) {
            throw new PatcherException(
                "Release artefact checksum paths differ from the required artefacts: missing="
                    + difference(required, expected.keySet())
                    + ", extra="
                    + difference(expected.keySet(), required)
            );
        }

        Map<String, String> verified = new TreeMap<>();
        for (Map.Entry<String, String> entry : expected.entrySet()) {
            Path artifact = this.pathValidator.resolveInside(workspace, Path.of(entry.getKey()));
            if (!Files.isRegularFile(artifact, LinkOption.NOFOLLOW_LINKS)) {
                throw new PatcherException("Required release artefact is missing: " + entry.getKey());
            }
            String actual = this.hasher.sha256(artifact);
            if (!actual.equals(entry.getValue())) {
                throw new PatcherException(
                    "Release artefact SHA-256 mismatch for "
                        + entry.getKey()
                        + ": expected "
                        + entry.getValue()
                        + ", found "
                        + actual
                );
            }
            verified.put(entry.getKey(), actual);
        }
        return Map.copyOf(verified);
    }

    private Map<String, String> readManifest(final Path manifest) {
        final List<String> lines;
        try {
            lines = Files.readAllLines(manifest);
        } catch (IOException exception) {
            throw new PatcherException("Failed to read release artefact checksum manifest " + manifest, exception);
        }

        Map<String, String> entries = new LinkedHashMap<>();
        for (int index = 0; index < lines.size(); index++) {
            String line = lines.get(index);
            if (line.isBlank()) {
                continue;
            }
            String[] fields = line.split("\\t", -1);
            if (fields.length != 2 || !SHA256.matcher(fields[0]).matches() || fields[1].isBlank()) {
                throw new PatcherException(
                    "Malformed release artefact checksum row " + (index + 1) + " in " + manifest
                );
            }
            Path relative = Path.of(fields[1]).normalize();
            if (relative.isAbsolute() || relative.startsWith("..")) {
                throw new PatcherException("Release artefact checksum path escapes the workspace: " + fields[1]);
            }
            String path = portablePath(relative);
            if (entries.putIfAbsent(path, fields[0]) != null) {
                throw new PatcherException("Duplicate release artefact checksum path: " + path);
            }
        }
        return Map.copyOf(entries);
    }

    private static Set<String> difference(final Set<String> left, final Set<String> right) {
        return left.stream().filter(value -> !right.contains(value)).collect(Collectors.toCollection(java.util.TreeSet::new));
    }

    private static String portablePath(final Path path) {
        return path.toString().replace('\\', '/');
    }
}
