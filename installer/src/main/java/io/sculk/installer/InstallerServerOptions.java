package io.sculk.installer;

import io.sculk.patcher.PatcherException;
import java.nio.file.Path;
import java.util.Optional;

record InstallerServerOptions(
    Path serverDirectory,
    Optional<Path> javaHome,
    boolean acceptMinecraftEula
) {
    InstallerServerOptions {
        serverDirectory = serverDirectory.toAbsolutePath().normalize();
        javaHome = javaHome == null
            ? Optional.empty()
            : javaHome.map(path -> path.toAbsolutePath().normalize());
    }

    void requireOutsideWorkspace(final Path workspace) {
        if (serverDirectory.startsWith(workspace.toAbsolutePath().normalize())) {
            throw new PatcherException(
                "Server installation must remain outside the source workspace; use --server-dir: " + serverDirectory
            );
        }
    }
}
