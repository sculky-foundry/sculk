package io.sculk.patcher.server;

import io.sculk.patcher.PatcherException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

public final class ServerInstallDestinationValidator {
    private final Path homeDirectory;
    private final Set<Path> minecraftDirectories;

    public ServerInstallDestinationValidator() {
        this(defaultHomeDirectory(), defaultMinecraftDirectories());
    }

    ServerInstallDestinationValidator(
        final Path homeDirectory,
        final Set<Path> minecraftDirectories
    ) {
        this.homeDirectory = homeDirectory.toAbsolutePath().normalize();
        this.minecraftDirectories = minecraftDirectories.stream()
            .map(path -> path.toAbsolutePath().normalize())
            .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    public Validation validate(final Path requestedDirectory) {
        if (requestedDirectory == null) {
            throw new IllegalArgumentException("Server directory is required");
        }
        Path destination = requestedDirectory.toAbsolutePath().normalize();
        this.rejectProtectedDestination(destination);
        this.rejectLinkedExistingSegments(destination);

        if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)
            && !Files.isDirectory(destination, LinkOption.NOFOLLOW_LINKS)) {
            throw new PatcherException("Sculk server destination is not a directory: " + destination);
        }

        Path manifestPath = destination.resolve(ServerManagedFilePolicy.INSTALL_MANIFEST);
        Optional<ServerInstallManifest> existingManifest = Optional.empty();
        if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
            boolean nonEmpty = this.isNonEmpty(destination);
            if (Files.exists(manifestPath, LinkOption.NOFOLLOW_LINKS)) {
                this.rejectLinkLike(destination.resolve(".sculk"));
                this.rejectLinkLike(manifestPath);
                existingManifest = Optional.of(ServerInstallManifest.read(manifestPath));
            } else if (nonEmpty) {
                throw new PatcherException(
                    "Refusing to take over a non-empty directory not owned by Sculk: " + destination
                );
            }
        }
        return new Validation(destination, existingManifest);
    }

    public Validation prepareAndRevalidateForMutation(final Path requestedDirectory) {
        Path destination = requestedDirectory.toAbsolutePath().normalize();
        this.rejectProtectedDestination(destination);
        Path parent = destination.getParent();
        try {
            Files.createDirectories(parent);
        } catch (IOException exception) {
            throw new PatcherException("Failed to create Sculk server parent directory: " + parent, exception);
        }
        this.rejectLinkedExistingSegments(destination);
        return this.validate(destination);
    }

    private void rejectProtectedDestination(final Path destination) {
        if (destination.getParent() == null || destination.getFileName() == null) {
            throw new PatcherException("A filesystem root cannot be a Sculk server instance");
        }
        if (destination.equals(this.homeDirectory)) {
            throw new PatcherException("The user home directory cannot be a Sculk server instance");
        }
        if (destination.getFileName().toString().toLowerCase(Locale.ROOT).equals(".minecraft")
            || this.minecraftDirectories.contains(destination)) {
            throw new PatcherException(".minecraft cannot be a Sculk server instance");
        }
    }

    private void rejectLinkedExistingSegments(final Path destination) {
        Path current = destination.getRoot();
        for (Path segment : destination) {
            current = current == null ? segment : current.resolve(segment);
            if (!Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            this.rejectLinkLike(current);
            if (!current.equals(destination)
                && !Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS)) {
                throw new PatcherException(
                    "Non-directory path blocks the Sculk server destination: " + current
                );
            }
        }
    }

    private void rejectLinkLike(final Path path) {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try {
            BasicFileAttributes attributes = Files.readAttributes(
                path,
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            if (attributes.isSymbolicLink() || attributes.isOther() || isWindowsReparsePoint(path)) {
                throw new PatcherException(
                    "Linked or reparse-point paths are not permitted for a Sculk server instance: " + path
                );
            }
        } catch (IOException exception) {
            throw new PatcherException("Failed to inspect Sculk server destination: " + path, exception);
        }
    }

    private boolean isNonEmpty(final Path directory) {
        try (Stream<Path> children = Files.list(directory)) {
            return children.findAny().isPresent();
        } catch (IOException exception) {
            throw new PatcherException("Failed to inspect Sculk server destination: " + directory, exception);
        }
    }

    private static boolean isWindowsReparsePoint(final Path path) {
        try {
            Object value = Files.getAttribute(path, "dos:reparsePoint", LinkOption.NOFOLLOW_LINKS);
            return value instanceof Boolean bool && bool;
        } catch (IOException | UnsupportedOperationException | IllegalArgumentException ignored) {
            return false;
        }
    }

    private static Path defaultHomeDirectory() {
        return Path.of(System.getProperty("user.home")).toAbsolutePath().normalize();
    }

    private static Set<Path> defaultMinecraftDirectories() {
        Set<Path> paths = new LinkedHashSet<>();
        paths.add(defaultHomeDirectory().resolve(".minecraft"));
        String appData = System.getenv("APPDATA");
        if (appData != null && !appData.isBlank()) {
            paths.add(Path.of(appData).resolve(".minecraft").toAbsolutePath().normalize());
        }
        return Set.copyOf(paths);
    }

    public record Validation(
        Path destination,
        Optional<ServerInstallManifest> existingManifest
    ) {
        public Validation {
            destination = destination.toAbsolutePath().normalize();
            existingManifest = existingManifest == null ? Optional.empty() : existingManifest;
        }
    }
}
