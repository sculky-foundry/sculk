package io.sculk.overlay.integrated.runtime;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

public record SculkIntegratedServerRuntimeContext(
    String target,
    String component,
    String minecraftVersion,
    String sculkVersion,
    String patchSetId,
    Instant bootTimestamp,
    List<String> capabilities
) {
    public SculkIntegratedServerRuntimeContext {
        target = require(target, "target");
        component = require(component, "component");
        minecraftVersion = require(minecraftVersion, "minecraftVersion");
        sculkVersion = require(sculkVersion, "sculkVersion");
        patchSetId = require(patchSetId, "patchSetId");
        bootTimestamp = Objects.requireNonNull(bootTimestamp, "bootTimestamp");
        capabilities = List.copyOf(capabilities);
    }

    boolean sameMetadata(final SculkIntegratedServerRuntimeContext other) {
        return this.target.equals(other.target)
            && this.component.equals(other.component)
            && this.minecraftVersion.equals(other.minecraftVersion)
            && this.sculkVersion.equals(other.sculkVersion)
            && this.patchSetId.equals(other.patchSetId)
            && this.capabilities.equals(other.capabilities);
    }

    private static String require(final String value, final String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing Sculk integrated logical-server metadata: " + name);
        }
        return value;
    }
}
