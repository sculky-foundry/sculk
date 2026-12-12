package io.sculk.patcher.adapter;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.manifest.SupportedVersions;

public final class ExactMinecraftAdapterPolicyVerifier {
    public void verify(
        final SupportedVersions supportedVersions,
        final ExactMinecraftAdapterCatalog catalog
    ) {
        for (ExactMinecraftAdapter adapter : catalog.adapters()) {
            supportedVersions.versions().stream()
                .filter(candidate -> candidate.id().equals(adapter.identity().minecraftVersion()))
                .findFirst()
                .orElseThrow(() -> new PatcherException(
                    "Exact adapter has no supported-version entry: "
                        + adapter.identity().canonicalKey()
                ));
            this.requireFeatureCapabilityAgreement(
                adapter,
                RenderFeature.WORLD_SUPERSAMPLING,
                "client.rendering.world-supersampling"
            );
            this.requireFeatureCapabilityAgreement(
                adapter,
                RenderFeature.DISTANT_RENDERING,
                "client.rendering.distant-rendering"
            );
            // A stable Mojang source does not certify experimental Sculk graphics.
            // Feature states stay explicit; stable target parity is checked separately.
        }
    }

    private void requireFeatureCapabilityAgreement(
        final ExactMinecraftAdapter adapter,
        final RenderFeature feature,
        final String capability
    ) {
        boolean active = adapter.render().state(feature).active();
        boolean declared = adapter.capabilities().contains(capability);
        if (active != declared) {
            throw new PatcherException(
                "Exact adapter render feature/capability mismatch for " + adapter.identity().canonicalKey()
                    + ": " + feature.id() + "=" + adapter.render().state(feature).id()
                    + ", capability " + capability + " declared=" + declared
            );
        }
    }
}
