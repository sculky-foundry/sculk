package io.sculk.patcher.manifest;

import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.PatcherException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public record SupportedVersions(List<SupportedVersion> versions) {
    public SupportedVersions {
        versions = List.copyOf(versions);
        Set<String> ids = new HashSet<>();
        for (SupportedVersion version : versions) {
            if (!ids.add(version.id())) {
                throw new PatcherException("Duplicate supported version id: " + version.id());
            }
        }
    }

    public SupportedVersion recommended() {
        List<SupportedVersion> recommended = this.versions.stream()
            .filter(version -> version.installerStatus() == InstallerStatus.RECOMMENDED)
            .toList();
        if (recommended.size() != 1) {
            throw new PatcherException(
                "Expected exactly one recommended Minecraft version, found " + recommended.size()
            );
        }
        return recommended.getFirst();
    }

    public SupportedVersion requireSupported(final String minecraftVersion, final RuntimeTarget target, final boolean experimentalMode) {
        SupportedVersion supported = this.versions.stream()
            .filter(version -> version.matches(minecraftVersion))
            .filter(version -> version.targets().contains(target))
            .findFirst()
            .orElseThrow(() -> new UnsupportedVersionException(
                "Minecraft "
                    + minecraftVersion
                    + " does not support "
                    + target.id()
                    + " in Sculk"
            ));

        if (!experimentalMode && !supported.releaseOnly()) {
            throw new UnsupportedVersionException("Experimental Minecraft version requires --experimental: " + minecraftVersion);
        }

        return supported;
    }
}
