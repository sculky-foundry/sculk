package io.sculk.overlay.client.runtime;

import io.sculk.overlay.client.render.SculkRenderCapabilitySet;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

public record SculkClientRuntimeContext(
    String side,
    String minecraftVersion,
    String sculkVersion,
    String patchSetId,
    Instant bootTimestamp,
    List<String> capabilities,
    SculkRenderCapabilitySet renderCapabilities
) {
    public SculkClientRuntimeContext {
        side = require(side, "side");
        minecraftVersion = require(minecraftVersion, "minecraftVersion");
        sculkVersion = require(sculkVersion, "sculkVersion");
        patchSetId = require(patchSetId, "patchSetId");
        bootTimestamp = Objects.requireNonNull(bootTimestamp, "bootTimestamp");
        capabilities = List.copyOf(capabilities);
        renderCapabilities = Objects.requireNonNull(renderCapabilities, "renderCapabilities");
    }

    boolean sameMetadata(final SculkClientRuntimeContext other) {
        return this.side.equals(other.side)
            && this.minecraftVersion.equals(other.minecraftVersion)
            && this.sculkVersion.equals(other.sculkVersion)
            && this.patchSetId.equals(other.patchSetId)
            && this.capabilities.equals(other.capabilities)
            && this.renderCapabilities.equals(other.renderCapabilities);
    }

    private static String require(final String value, final String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing Sculk client runtime metadata: " + name);
        }

        return value;
    }
}
