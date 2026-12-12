package io.sculk.patcher.manifest;

import io.sculk.patcher.RuntimeComponent;
import io.sculk.patcher.RuntimeTarget;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

public record SupportedVersion(
    String id,
    Pattern minecraftVersionPattern,
    String officialSourceVersion,
    boolean releaseOnly,
    InstallerStatus installerStatus,
    String installerDescription,
    Set<RuntimeTarget> targets,
    Map<RuntimeTarget, List<ComponentPatchSet>> targetCompositions
) {
    public SupportedVersion {
        targets = Set.copyOf(targets);
        targetCompositions = targetCompositions.entrySet().stream().collect(
            java.util.stream.Collectors.toUnmodifiableMap(
                Map.Entry::getKey,
                entry -> List.copyOf(entry.getValue())
            )
        );
    }

    public SupportedVersion(
        final String id,
        final Pattern minecraftVersionPattern,
        final String officialSourceVersion,
        final boolean releaseOnly,
        final Set<RuntimeTarget> targets,
        final Map<RuntimeTarget, List<ComponentPatchSet>> targetCompositions
    ) {
        this(
            id,
            minecraftVersionPattern,
            officialSourceVersion,
            releaseOnly,
            InstallerStatus.SUPPORTED,
            "",
            targets,
            targetCompositions
        );
    }

    public boolean matches(final String minecraftVersion) {
        return this.minecraftVersionPattern.matcher(minecraftVersion).matches();
    }

    public String sourceVersionFor(final String requestedVersion) {
        return this.officialSourceVersion == null || this.officialSourceVersion.isBlank()
            ? requestedVersion
            : this.officialSourceVersion;
    }

    public List<ComponentPatchSet> compositionFor(final RuntimeTarget target) {
        List<ComponentPatchSet> composition = this.targetCompositions.get(target);
        if (composition == null) {
            throw new UnsupportedVersionException("No Sculk composition is configured for " + this.id + " " + target.id());
        }
        return composition;
    }

    public record ComponentPatchSet(RuntimeComponent component, Path patchSet) {
        public ComponentPatchSet {
            if (component.target() == null) {
                throw new IllegalArgumentException("Runtime component target must not be null");
            }
            patchSet = patchSet.normalize();
        }
    }
}
