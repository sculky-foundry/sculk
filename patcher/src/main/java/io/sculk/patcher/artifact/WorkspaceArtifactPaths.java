package io.sculk.patcher.artifact;

import java.nio.file.Path;

public final class WorkspaceArtifactPaths {
    public static final String TEMPORARY_DIRECTORY_NAME = "_";

    private WorkspaceArtifactPaths() {
    }

    public static Path temporaryRoot() {
        return Path.of(TEMPORARY_DIRECTORY_NAME);
    }

    public static Path sessionRoot() {
        return temporaryRoot().resolve("sessions");
    }

    public static Path defaultOverlayRoot() {
        return temporaryRoot().resolve("overlay");
    }

    public static Path runtimeOutputRoot() {
        return Path.of(".generated", "runtime");
    }
}
