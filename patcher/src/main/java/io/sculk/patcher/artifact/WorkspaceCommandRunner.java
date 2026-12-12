package io.sculk.patcher.artifact;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.SculkFailurePolicy;
import io.sculk.patcher.io.OfficialJarDownloader;
import io.sculk.patcher.io.SHA1Verifier;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public final class WorkspaceCommandRunner {
    private final WorkspaceArtifactManager artifactManager;
    private final WorkspaceHygienePolicy hygienePolicy;
    private final OfficialJarDownloader downloader;
    private final SHA1Verifier verifier;

    public WorkspaceCommandRunner(
        final WorkspaceArtifactManager artifactManager,
        final WorkspaceHygienePolicy hygienePolicy,
        final OfficialJarDownloader downloader,
        final SHA1Verifier verifier
    ) {
        this.artifactManager = artifactManager;
        this.hygienePolicy = hygienePolicy;
        this.downloader = downloader;
        this.verifier = verifier;
    }

    public <T> WorkspaceCommandResult<T> run(
        final WorkspaceCommandContext context,
        final ArtifactRetentionPolicy retention,
        final CheckedArtifactAction<T> action
    ) {
        List<Path> recovered = new ArrayList<>();
        OfficialArtifactSession session = null;
        WorkspaceMutationLock mutationLock = null;
        T value = null;
        Throwable primary = null;
        List<Path> superseded = List.of();
        WorkspaceHygieneReport finalReport = null;
        Set<Path> inherited = null;
        boolean cleanupComplete = true;
        try {
            if (!context.workspace().equals(this.artifactManager.workspace())) {
                throw new PatcherException("Command context does not match the artefact-manager workspace");
            }
            mutationLock = this.artifactManager.acquireWorkspaceLock();
            this.artifactManager.recoverRuntimePublications();
            inherited = this.hygienePolicy.existingRuntimeOutputs();
            recovered.addAll(this.artifactManager.recoverInterruptedTransactions());
            session = this.artifactManager.openSession(this.downloader, this.verifier);
            value = action.run(session);
        } catch (Throwable failure) {
            primary = failure;
        } finally {
            if (session != null) {
                superseded = session.supersededSnapshots();
                try {
                    session.close();
                } catch (Throwable cleanupFailure) {
                    cleanupComplete = false;
                    primary = attach(primary, cleanupFailure);
                }
            }

            if (mutationLock != null) {
                if (inherited != null) {
                    try {
                        this.artifactManager.recoverRuntimePublications();
                    } catch (Throwable cleanupFailure) {
                        cleanupComplete = false;
                        primary = attach(primary, cleanupFailure);
                    }
                }
                try {
                    ArtifactRetentionPolicy effectiveRetention = primary == null
                        ? retention
                        : ArtifactRetentionPolicy.KEEP_NO_LOCAL_OUTPUT;
                    Set<Path> effectiveRetainedPaths = primary == null
                        ? context.retainedPaths()
                        : Set.of();
                    if (inherited != null && cleanupComplete) {
                        WorkspaceHygieneReport purge = this.hygienePolicy.purgeCommand(
                            context.commandName(),
                            effectiveRetention,
                            effectiveRetainedPaths,
                            inherited
                        );
                        WorkspaceHygieneReport verify = this.hygienePolicy.verifyCommand(
                            context.commandName(),
                            effectiveRetention,
                            effectiveRetainedPaths,
                            inherited
                        );
                        List<Path> removed = new ArrayList<>(recovered);
                        removed.addAll(purge.removedPaths());
                        finalReport = new WorkspaceHygieneReport(
                            context.commandName(),
                            false,
                            removed,
                            verify.retainedPaths(),
                            verify.forbiddenPaths(),
                            superseded
                        );
                    }
                } catch (Throwable cleanupFailure) {
                    primary = attach(primary, cleanupFailure);
                }
                try {
                    mutationLock.close();
                } catch (Throwable cleanupFailure) {
                    primary = attach(primary, cleanupFailure);
                }
            }
        }

        if (primary != null) {
            SculkFailurePolicy.restoreInterrupt(primary);
            throw propagate(primary, context.commandName());
        }
        return new WorkspaceCommandResult<>(value, finalReport);
    }

    static Throwable attach(final Throwable primary, final Throwable cleanupFailure) {
        return SculkFailurePolicy.attach(primary, cleanupFailure);
    }

    private static RuntimeException propagate(final Throwable failure, final String commandName) {
        return SculkFailurePolicy.propagate(
            failure,
            "Sculk command failed: " + commandName
        );
    }
}
