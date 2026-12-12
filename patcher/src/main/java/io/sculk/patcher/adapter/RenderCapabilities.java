package io.sculk.patcher.adapter;

import io.sculk.patcher.PatcherException;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

public record RenderCapabilities(
    RendererAPI rendererApi,
    RendererBackendIdentity backendIdentity,
    List<ShaderDialect> shaderDialects,
    Map<RenderFeature, CapabilityState> features
) {
    public RenderCapabilities {
        shaderDialects = List.copyOf(shaderDialects);
        features = Map.copyOf(new EnumMap<>(features));
        if (features.size() != RenderFeature.values().length) {
            throw new PatcherException("Exact adapter must declare every Sculk render feature state");
        }
        if (rendererApi == RendererAPI.NONE) {
            if (!backendIdentity.isNone() || !shaderDialects.isEmpty()) {
                throw new PatcherException("A rendererApi of none requires backendIdentity none and no shader dialects");
            }
            if (features.values().stream().anyMatch(CapabilityState::active)) {
                throw new PatcherException("A rendererApi of none cannot expose active render features");
            }
        } else if (backendIdentity.isNone()) {
            throw new PatcherException("An active or unknown renderer API cannot use backendIdentity none");
        }
    }

    public CapabilityState state(final RenderFeature feature) {
        return this.features.get(feature);
    }
}
