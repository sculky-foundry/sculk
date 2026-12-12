package io.sculk.patcher.adapter;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeComponent;
import io.sculk.patcher.RuntimeSide;
import io.sculk.patcher.RuntimeTarget;

public record ExactMinecraftAdapterIdentity(
    String minecraftVersion,
    String officialSourceVersion,
    RuntimeTarget target,
    RuntimeComponent component,
    RuntimeSide side
) implements Comparable<ExactMinecraftAdapterIdentity> {
    public ExactMinecraftAdapterIdentity {
        if (minecraftVersion == null || minecraftVersion.isBlank()) {
            throw new PatcherException("Exact adapter Minecraft version must not be blank");
        }
        if (officialSourceVersion == null || officialSourceVersion.isBlank()) {
            throw new PatcherException("Exact adapter official source version must not be blank");
        }
        if (component.target() != target) {
            throw new PatcherException(
                "Exact adapter component " + component.id() + " does not belong to target " + target.id()
            );
        }
        if (target.mojangSide() != side) {
            throw new PatcherException(
                "Exact adapter side " + side.id() + " does not match target " + target.id()
            );
        }
    }

    public String canonicalKey() {
        return this.minecraftVersion + "|" + this.officialSourceVersion + "|" + this.target.id()
            + "|" + this.component.id() + "|" + this.side.id();
    }

    @Override
    public int compareTo(final ExactMinecraftAdapterIdentity other) {
        return this.canonicalKey().compareTo(other.canonicalKey());
    }
}
