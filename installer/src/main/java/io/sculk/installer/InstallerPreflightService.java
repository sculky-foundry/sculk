package io.sculk.installer;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.launcher.LauncherProfilePlanner;
import io.sculk.patcher.manifest.SupportedVersion;
import io.sculk.patcher.manifest.SupportedVersions;
import io.sculk.patcher.server.ServerInstallDestinationValidator;
import java.io.IOException;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

final class InstallerPreflightService {
    private static final long MINIMUM_OPERATION_FREE_BYTES = 3L * 1024L * 1024L * 1024L;

    private final WorkspacePathValidator pathValidator;

    InstallerPreflightService(final WorkspacePathValidator pathValidator) {
        this.pathValidator = pathValidator;
    }

    InstallerPreflightResult verify(
        final InstallerCommandOptions options,
        final InstallerServerOptions serverOptions,
        final SupportedVersions supportedVersions
    ) {
        List<RuntimeTarget> targets = options.targets().stream()
            .sorted(Comparator.comparing(RuntimeTarget::id))
            .toList();
        Set<String> sourceVersions = new LinkedHashSet<>();
        for (RuntimeTarget target : targets) {
            SupportedVersion supported = supportedVersions.requireSupported(
                options.version(),
                target,
                options.experimental()
            );
            sourceVersions.add(supported.sourceVersionFor(options.version()));
            for (SupportedVersion.ComponentPatchSet component : supported.compositionFor(target)) {
                Path patchManifest = this.pathValidator.resolveInside(
                    options.workspace(),
                    component.patchSet().resolve("patch-set.json")
                );
                requireUnlinkedRegularFile(patchManifest, "exact patch-set manifest");
            }
        }
        if (sourceVersions.size() != 1) {
            throw new PatcherException(
                "Preflight targets resolve to different official Minecraft sources: "
                    + sourceVersions
            );
        }

        List<InstallerEvent> events = new ArrayList<>();
        Set<FileStore> probedFileStores = new LinkedHashSet<>();
        inspectDirectory(options.workspace(), "patch workspace", probedFileStores);
        if (targets.contains(RuntimeTarget.CLIENT)) {
            String sourceVersion = sourceVersions.iterator().next();
            new LauncherProfilePlanner(this.pathValidator, options.workspace()).plan(
                options.minecraftDirectory(),
                options.version(),
                sourceVersion,
                options.reinstall()
            );
            inspectDirectory(
                options.minecraftDirectory(),
                "Minecraft launcher directory",
                probedFileStores
            );
        }
        if (targets.contains(RuntimeTarget.SERVER)) {
            serverOptions.requireOutsideWorkspace(options.workspace());
            new ServerInstallDestinationValidator().validate(serverOptions.serverDirectory());
            inspectDirectory(
                serverOptions.serverDirectory(),
                "server destination",
                probedFileStores
            );
        }
        return new InstallerPreflightResult(
            "Sculk preflight passed for Minecraft " + options.version()
                + " targets " + targets.stream().map(RuntimeTarget::id).toList()
                + "; source " + sourceVersions.iterator().next()
                + "; filesystem probes cleaned",
            events
        );
    }

    private static void inspectDirectory(
        final Path requested,
        final String description,
        final Set<FileStore> probedFileStores
    ) {
        Path probeRoot = nearestExistingDirectory(requested.toAbsolutePath().normalize());
        rejectLinkedSegments(probeRoot);
        requireFreeSpace(probeRoot, description, probedFileStores);
    }

    private static void requireFreeSpace(
        final Path directory,
        final String description,
        final Set<FileStore> probedFileStores
    ) {
        try {
            FileStore store = Files.getFileStore(directory);
            if (probedFileStores.add(store)
                && store.getUsableSpace() < MINIMUM_OPERATION_FREE_BYTES) {
                throw new PatcherException(
                    "Sculk preflight requires at least " + MINIMUM_OPERATION_FREE_BYTES
                        + " usable bytes for " + description
                );
            }
        } catch (IOException exception) {
            throw new PatcherException("Could not inspect free space for " + description, exception);
        }
    }

    private static Path nearestExistingDirectory(final Path requested) {
        Path current = requested;
        while (current != null && !Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
            current = current.getParent();
        }
        if (current == null || !Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS)) {
            throw new PatcherException("No existing directory can host Sculk path " + requested);
        }
        return current;
    }

    private static void rejectLinkedSegments(final Path path) {
        Path current = path.getRoot();
        for (Path segment : path) {
            current = current == null ? segment : current.resolve(segment);
            try {
                BasicFileAttributes attributes = Files.readAttributes(
                    current,
                    BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS
                );
                if (attributes.isSymbolicLink() || attributes.isOther()) {
                    throw new PatcherException("Linked paths are not permitted during preflight: " + current);
                }
            } catch (IOException exception) {
                throw new PatcherException("Could not inspect preflight path " + current, exception);
            }
        }
    }

    private static void requireUnlinkedRegularFile(final Path path, final String description) {
        try {
            BasicFileAttributes attributes = Files.readAttributes(
                path,
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            if (!attributes.isRegularFile() || attributes.isSymbolicLink()) {
                throw new PatcherException(description + " is not an unlinked file: " + path);
            }
        } catch (IOException exception) {
            throw new PatcherException("Could not inspect " + description + ": " + path, exception);
        }
    }
}
