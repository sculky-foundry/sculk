package io.sculk.patcher.verify;

import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.launcher.ClientManagedInstallationClassifier;
import io.sculk.patcher.launcher.SculkLauncherVersionIDs;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public final class SculkRemovePlanner {
    private final ValidationStatusCatalog validationStatus;
    private final WorkspacePathValidator pathValidator;

    public SculkRemovePlanner(final ValidationStatusCatalog validationStatus, final WorkspacePathValidator pathValidator) {
        this.validationStatus = validationStatus;
        this.pathValidator = pathValidator;
    }

    public SculkRemovePlanResult plan(final Optional<String> requestedVersion, final Path minecraftDirectory) {
        Path root = minecraftDirectory.toAbsolutePath().normalize();
        List<String> versions = requestedVersion.map(List::of).orElseGet(this.validationStatus::versions);
        List<SculkRemovePlanResult.Entry> entries = new ArrayList<>();
        ClientManagedInstallationClassifier classifier =
            new ClientManagedInstallationClassifier(this.pathValidator);
        for (String version : versions) {
            String sourceVersion = this.validationStatus
                .require(version, RuntimeTarget.CLIENT)
                .officialSourceVersion();
            ClientManagedInstallationClassifier.Result ownership = classifier.classify(
                root,
                version,
                sourceVersion,
                Optional.empty()
            );
            boolean managed = ownership.status()
                == ClientManagedInstallationClassifier.Status.STRONGLY_MANAGED
                || ownership.status() == ClientManagedInstallationClassifier.Status.STALE_MANAGED;
            if (managed && ownership.managedProfileKey().isPresent()) {
                entries.add(new SculkRemovePlanResult.Entry(
                    "would-remove",
                    "launcher-profile",
                    ownership.managedProfileKey().orElseThrow(),
                    "profile has strong Sculk-managed identity"
                ));
            } else if (ownership.profilePresent()) {
                entries.add(new SculkRemovePlanResult.Entry(
                    "blocked",
                    "launcher-profile",
                    SculkLauncherVersionIDs.profileName(version, sourceVersion),
                    ownership.detail()
                ));
            } else {
                entries.add(new SculkRemovePlanResult.Entry(
                    "skip",
                    "launcher-profile",
                    SculkLauncherVersionIDs.profileName(version, sourceVersion),
                    "managed profile not present"
                ));
            }

            if (managed && !ownership.managedVersionDirectories().isEmpty()) {
                for (Path versionDirectory : ownership.managedVersionDirectories()) {
                    entries.add(new SculkRemovePlanResult.Entry(
                        "would-remove",
                        "launcher-version-folder",
                        versionDirectory.getFileName().toString(),
                        "version folder has strong Sculk-managed identity"
                    ));
                }
            } else if (ownership.versionPresent()) {
                for (Path versionDirectory : ownership.presentVersionDirectories()) {
                    entries.add(new SculkRemovePlanResult.Entry(
                        "blocked",
                        "launcher-version-folder",
                        versionDirectory.getFileName().toString(),
                        ownership.detail()
                    ));
                }
            } else {
                entries.add(new SculkRemovePlanResult.Entry(
                    "skip",
                    "launcher-version-folder",
                    ownership.versionID(),
                    "managed version folder not present"
                ));
            }
        }

        entries.add(new SculkRemovePlanResult.Entry("never-remove", "worlds", "saves", "Sculk remove planning never targets worlds"));
        entries.add(new SculkRemovePlanResult.Entry("never-remove", "vanilla-versions", "official-version-folders", "Sculk remove planning never targets Mojang version folders"));
        return new SculkRemovePlanResult(entries);
    }
}
