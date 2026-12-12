package io.sculk.patcher.launcher;

import java.nio.file.Path;

public record LauncherProfileInstallRequest(
    String version,
    boolean experimentalMode,
    Path workspace,
    Path sourceClientJar,
    Path minecraftDirectory,
    boolean reinstall,
    boolean repair,
    boolean allowExactExisting
) {
    public LauncherProfileInstallRequest(
        final String version,
        final boolean experimentalMode,
        final Path workspace,
        final Path sourceClientJar,
        final Path minecraftDirectory,
        final boolean reinstall,
        final boolean repair
    ) {
        this(
            version,
            experimentalMode,
            workspace,
            sourceClientJar,
            minecraftDirectory,
            reinstall,
            repair,
            false
        );
    }
}
