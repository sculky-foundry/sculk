package io.sculk.patcher.verify;

import io.sculk.patcher.RuntimeTarget;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Set;

public record SculkVerifyRequest(
    Optional<String> version,
    Set<RuntimeTarget> targets,
    boolean experimentalMode,
    Path workspace,
    Path minecraftDirectory,
    boolean strict,
    Optional<Path> serverDirectory
) {
    public SculkVerifyRequest {
        targets = Set.copyOf(targets);
        workspace = workspace.toAbsolutePath().normalize();
        minecraftDirectory = minecraftDirectory.toAbsolutePath().normalize();
        serverDirectory = serverDirectory == null
            ? Optional.empty()
            : serverDirectory.map(path -> path.toAbsolutePath().normalize());
    }

    public SculkVerifyRequest(
        final Optional<String> version,
        final Set<RuntimeTarget> targets,
        final boolean experimentalMode,
        final Path workspace,
        final Path minecraftDirectory,
        final boolean strict
    ) {
        this(version, targets, experimentalMode, workspace, minecraftDirectory, strict, Optional.empty());
    }
}
