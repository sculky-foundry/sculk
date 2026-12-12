package io.sculk.patcher.artifact;

import java.nio.file.Path;
import java.util.Set;

public record WorkspaceCommandContext(Path workspace, String commandName, Set<Path> retainedPaths) {
    public WorkspaceCommandContext {
        if (workspace == null) {
            throw new IllegalArgumentException("Workspace must not be null");
        }
        workspace = workspace.toAbsolutePath().normalize();
        if (commandName == null || commandName.isBlank()) {
            throw new IllegalArgumentException("Command name must not be blank");
        }
        retainedPaths = retainedPaths == null ? Set.of() : Set.copyOf(retainedPaths);
    }

    public WorkspaceCommandContext(final Path workspace, final String commandName) {
        this(workspace, commandName, Set.of());
    }
}
