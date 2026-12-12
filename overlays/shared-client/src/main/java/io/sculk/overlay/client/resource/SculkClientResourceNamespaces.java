package io.sculk.overlay.client.resource;

import java.util.Arrays;
import net.minecraft.server.packs.VanillaPackResourcesBuilder;

/** Exposes Sculk-owned client resources from the patched vanilla archive. */
public final class SculkClientResourceNamespaces {
    private static final String SCULK_NAMESPACE = "sculk";

    private SculkClientResourceNamespaces() {
    }

    public static VanillaPackResourcesBuilder exposeSculkNamespace(
        final VanillaPackResourcesBuilder builder,
        final String[] vanillaNamespaces
    ) {
        String[] namespaces = Arrays.copyOf(
            vanillaNamespaces,
            vanillaNamespaces.length + 1
        );
        namespaces[vanillaNamespaces.length] = SCULK_NAMESPACE;
        return builder.exposeNamespace(namespaces);
    }
}
