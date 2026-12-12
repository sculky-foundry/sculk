package io.sculk.patcher.launcher;

import io.sculk.patcher.assets.BrandAssets;
import io.sculk.patcher.PatcherException;
import io.sculk.patcher.io.WorkspacePathValidator;
import java.nio.file.Path;
import java.util.Optional;

public final class LauncherProfilePlanner {
    private final WorkspacePathValidator pathValidator;
    private final Path workspace;
    private final BrandAssets brandAssets;

    public LauncherProfilePlanner(final WorkspacePathValidator pathValidator) {
        this(pathValidator, Path.of("").toAbsolutePath().normalize());
    }

    public LauncherProfilePlanner(final WorkspacePathValidator pathValidator, final Path workspace) {
        this.pathValidator = pathValidator;
        this.workspace = workspace.toAbsolutePath().normalize();
        this.brandAssets = new BrandAssets(pathValidator);
    }

    public LauncherProfilePlan plan(final Path minecraftDirectory, final String version, final boolean reinstall) {
        return this.plan(minecraftDirectory, version, version, reinstall);
    }

    public LauncherProfilePlan plan(final Path minecraftDirectory, final String version, final String sourceVersion, final boolean reinstall) {
        validateVersionId(version);
        validateVersionId(sourceVersion);
        final String versionId = SculkLauncherVersionIDs.versionId(version, sourceVersion);
        Path root = minecraftDirectory.toAbsolutePath().normalize();
        Path versionDirectory = this.pathValidator.resolveInside(root, Path.of("versions", versionId));
        Path clientJar = this.pathValidator.resolveInside(versionDirectory, Path.of(versionId + ".jar"));
        Path versionJson = this.pathValidator.resolveInside(versionDirectory, Path.of(versionId + ".json"));
        Path launcherProfiles = this.pathValidator.resolveInside(root, Path.of("launcher_profiles.json"));
        Optional<io.sculk.patcher.assets.AssetResource> plannedProfileIcon = this.brandAssets.launcherIcon(this.workspace, version, sourceVersion);
        String profileName = SculkLauncherVersionIDs.profileName(version, sourceVersion);
        ClientManagedInstallationClassifier.Result ownership =
            new ClientManagedInstallationClassifier(this.pathValidator).classify(
                root,
                version,
                sourceVersion,
                Optional.empty()
            );
        boolean existingProfile = ownership.profilePresent();
        boolean existingVersionDirectory = ownership.versionPresent();
        LauncherProfilePlan.Decision decision = this.decision(ownership.status(), reinstall);
        return new LauncherProfilePlan(
            version,
            root,
            versionDirectory,
            clientJar,
            versionJson,
            launcherProfiles,
            plannedProfileIcon,
            profileName,
            existingProfile,
            existingVersionDirectory,
            decision
        );
    }

    static void validateVersionId(final String version) {
        if (version == null || version.isBlank() || version.contains("/") || version.contains("\\") || version.contains("..")) {
            throw new PatcherException("Unsafe Sculk launcher version id: " + version);
        }
    }

    private LauncherProfilePlan.Decision decision(
        final ClientManagedInstallationClassifier.Status ownership,
        final boolean reinstall
    ) {
        return switch (ownership) {
            case MISSING -> LauncherProfilePlan.Decision.INSTALL;
            case STRONGLY_MANAGED -> reinstall
                ? LauncherProfilePlan.Decision.REINSTALL
                : LauncherProfilePlan.Decision.SKIP;
            case STALE_MANAGED -> reinstall
                ? LauncherProfilePlan.Decision.REINSTALL
                : LauncherProfilePlan.Decision.REPAIR;
            case USER_OWNED, AMBIGUOUS -> LauncherProfilePlan.Decision.BLOCKED;
        };
    }
}
