package io.sculk.patcher.patch;

import io.sculk.patcher.RuntimeTarget;
import java.nio.file.Path;
import java.util.Set;

public record PatchDryRunRequest(
    String version,
    Set<RuntimeTarget> targets,
    boolean experimentalMode,
    Path workspace
) {
    public PatchDryRunRequest {
        targets = Set.copyOf(targets);
    }
}
