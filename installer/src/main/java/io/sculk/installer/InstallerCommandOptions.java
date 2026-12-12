package io.sculk.installer;

import io.sculk.patcher.RuntimeTarget;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;

record InstallerCommandOptions(
    String version,
    Set<RuntimeTarget> targets,
    boolean experimental,
    Path workspace,
    Path supportedVersionsPath,
    Optional<String> classFilter,
    Optional<String> methodFilter,
    Optional<String> containerJar,
    String fromVersion,
    Path minecraftDirectory,
    boolean reinstall,
    boolean repair,
    boolean strict,
    boolean exactClassFilter,
    boolean includeBytecode,
    boolean writeInspectReport,
    boolean jsonEvents,
    Optional<Path> serverDirectory
) {
    InstallerCommandOptions forVersion(final String selectedVersion) {
        return new InstallerCommandOptions(
            selectedVersion, targets, experimental, workspace, supportedVersionsPath,
            classFilter, methodFilter, containerJar, fromVersion, minecraftDirectory,
            reinstall, repair, strict, exactClassFilter, includeBytecode, writeInspectReport,
            jsonEvents, serverDirectory
        );
    }

    InstallerCommandOptions {
        targets = Set.copyOf(targets);
        classFilter = classFilter == null ? Optional.empty() : classFilter;
        methodFilter = methodFilter == null ? Optional.empty() : methodFilter;
        containerJar = containerJar == null ? Optional.empty() : containerJar;
        workspace = workspace.toAbsolutePath().normalize();
        minecraftDirectory = minecraftDirectory.toAbsolutePath().normalize();
        serverDirectory = serverDirectory == null
            ? Optional.empty()
            : serverDirectory.map(path -> path.toAbsolutePath().normalize());
    }

    InstallerCommandOptions(
        final String version,
        final Set<RuntimeTarget> targets,
        final boolean experimental,
        final Path workspace,
        final Path supportedVersionsPath,
        final Optional<String> classFilter,
        final Optional<String> methodFilter,
        final Optional<String> containerJar,
        final String fromVersion,
        final Path minecraftDirectory,
        final boolean reinstall,
        final boolean repair,
        final boolean strict,
        final boolean exactClassFilter,
        final boolean includeBytecode,
        final boolean writeInspectReport,
        final boolean jsonEvents
    ) {
        this(
            version, targets, experimental, workspace, supportedVersionsPath, classFilter, methodFilter,
            containerJar, fromVersion, minecraftDirectory, reinstall, repair, strict, exactClassFilter,
            includeBytecode, writeInspectReport, jsonEvents, Optional.empty()
        );
    }
}
