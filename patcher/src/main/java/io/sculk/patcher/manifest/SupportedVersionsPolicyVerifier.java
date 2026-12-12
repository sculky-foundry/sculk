package io.sculk.patcher.manifest;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.release.MinecraftSourceChannel;
import io.sculk.patcher.release.MinecraftVersionID;
import java.util.Comparator;
import java.util.List;

final class SupportedVersionsPolicyVerifier {
    private SupportedVersionsPolicyVerifier() {
    }

    static void verify(final SupportedVersions catalog) {
        List<SupportedVersion> recommended = catalog.versions().stream()
            .filter(version -> version.installerStatus() == InstallerStatus.RECOMMENDED)
            .toList();
        if (recommended.size() != 1) {
            throw new PatcherException(
                "supported-versions must declare exactly one recommended entry, found " + recommended.size()
            );
        }

        SupportedVersion selected = recommended.getFirst();
        if (!selected.releaseOnly()) {
            throw new PatcherException(
                "Recommended Minecraft version must declare releaseOnly=true: " + selected.id()
            );
        }
        requireStableRelease(selected, "Recommended Minecraft version");

        SupportedVersion latestStable = catalog.versions().stream()
            .filter(version -> version.installerStatus().supportedStableCandidate())
            .filter(SupportedVersionsPolicyVerifier::isStableRelease)
            .max(Comparator.comparing(version -> MinecraftVersionID.parse(version.id())))
            .orElseThrow(() -> new PatcherException(
                "supported-versions does not contain a stable supported Minecraft version"
            ));
        if (!selected.id().equals(latestStable.id())) {
            throw new PatcherException(
                "Recommended Minecraft version "
                    + selected.id()
                    + " is not the highest stable supported version "
                    + latestStable.id()
            );
        }
    }

    private static boolean isStableRelease(final SupportedVersion version) {
        if (!version.releaseOnly()) {
            return false;
        }
        try {
            requireStableRelease(version, "Supported Minecraft version");
            return true;
        } catch (PatcherException exception) {
            return false;
        }
    }

    private static void requireStableRelease(final SupportedVersion version, final String subject) {
        try {
            MinecraftVersionID.parse(version.id());
            if (MinecraftSourceChannel.fromVersionId(version.sourceVersionFor(version.id()))
                != MinecraftSourceChannel.RELEASE) {
                throw new PatcherException(subject + " is sourced from a preview: " + version.id());
            }
        } catch (PatcherException exception) {
            throw new PatcherException(subject + " is not a stable release: " + version.id(), exception);
        }
    }
}
