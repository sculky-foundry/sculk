package io.sculk.patcher.install;

import io.sculk.patcher.RuntimeTarget;
import java.nio.file.Path;
import java.util.Set;

public record InstallRequest(
    String version,
    Set<RuntimeTarget> targets,
    boolean experimentalMode,
    Path workspace,
    InstallMode mode
) {
    public InstallRequest {
        targets = Set.copyOf(targets);
        workspace = workspace.toAbsolutePath().normalize();
    }
}
