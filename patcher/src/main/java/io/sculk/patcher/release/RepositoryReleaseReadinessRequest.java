package io.sculk.patcher.release;

import java.nio.file.Path;
import java.util.List;

public record RepositoryReleaseReadinessRequest(
    Path workspace,
    Path checksumManifest,
    List<Path> requiredArtifacts,
    boolean fullBuildPassed,
    boolean testsPassed,
    boolean java25RuntimeGatePassed,
    boolean deterministicPackagingPassed,
    boolean workspaceHygienePassed,
    String sourceRevision
) {
    public RepositoryReleaseReadinessRequest {
        workspace = workspace.toAbsolutePath().normalize();
        checksumManifest = checksumManifest.normalize();
        requiredArtifacts = requiredArtifacts.stream().map(Path::normalize).toList();
        sourceRevision = sourceRevision == null ? "" : sourceRevision;
    }
}
