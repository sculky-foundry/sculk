package io.sculk.patcher.release;

import io.sculk.patcher.RuntimeTarget;
import java.nio.file.Path;

public record ReleaseStatusRequest(
    String version,
    RuntimeTarget target,
    boolean experimentalMode,
    Path workspace,
    Path minecraftDirectory
) {
    public ReleaseStatusRequest {
        workspace = workspace.toAbsolutePath().normalize();
        minecraftDirectory = minecraftDirectory.toAbsolutePath().normalize();
    }
}
