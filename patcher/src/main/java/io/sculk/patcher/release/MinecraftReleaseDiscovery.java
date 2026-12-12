package io.sculk.patcher.release;

import io.sculk.patcher.mojang.MojangVersionManifest;
import java.util.Comparator;
import java.util.List;

public final class MinecraftReleaseDiscovery {
    private static final String RELEASE_TYPE = "release";

    public List<MojangVersionManifest.Entry> discoverFrom(
        final MojangVersionManifest manifest,
        final String firstSupportedVersion
    ) {
        MinecraftVersionID floor = MinecraftVersionID.parse(firstSupportedVersion);
        return manifest.versions().stream()
            .filter(entry -> RELEASE_TYPE.equals(entry.type()))
            .filter(entry -> isNumericReleaseAtOrAfter(entry.id(), floor))
            .sorted(Comparator.comparing(entry -> MinecraftVersionID.parse(entry.id())))
            .toList();
    }

    private static boolean isNumericReleaseAtOrAfter(final String versionId, final MinecraftVersionID floor) {
        try {
            return MinecraftVersionID.parse(versionId).compareTo(floor) >= 0;
        } catch (RuntimeException exception) {
            return false;
        }
    }
}
