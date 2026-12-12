package io.sculk.overlay.runtime;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

public record SculkRuntimeContext(
    String side,
    String minecraftVersion,
    String sculkVersion,
    String patchSetId,
    Instant bootTimestamp,
    List<String> capabilities
) {
    public SculkRuntimeContext {
        requireNonBlank(side, "side");
        requireNonBlank(minecraftVersion, "minecraftVersion");
        requireNonBlank(sculkVersion, "sculkVersion");
        requireNonBlank(patchSetId, "patchSetId");
        Objects.requireNonNull(bootTimestamp, "bootTimestamp");
        capabilities = List.copyOf(capabilities);
        if (capabilities.isEmpty()) {
            throw new IllegalArgumentException("Sculk runtime capabilities must not be empty");
        }
        for (String capability : capabilities) {
            requireNonBlank(capability, "capability");
        }
    }

    boolean sameMetadata(final SculkRuntimeContext other) {
        return this.side.equals(other.side)
            && this.minecraftVersion.equals(other.minecraftVersion)
            && this.sculkVersion.equals(other.sculkVersion)
            && this.patchSetId.equals(other.patchSetId)
            && this.capabilities.equals(other.capabilities);
    }

    private static void requireNonBlank(final String value, final String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Sculk runtime " + name + " must not be blank");
        }
    }
}
