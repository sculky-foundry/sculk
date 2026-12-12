package io.sculk.overlay.client.render;

import java.util.Optional;

public enum SculkRenderFeature {
    WORLD_SUPERSAMPLING(
        "world-supersampling",
        "client.rendering.world-supersampling"
    ),
    DISTANT_RENDERING(
        "distant-rendering",
        "client.rendering.distant-rendering"
    ),
    TERRAIN_TEXTURE_SAMPLING("terrain-texture-sampling", null),
    EXTENDED_DISTANCE_SECTION_FADE("extended-distance-section-fade", null);

    private static final String METADATA_PREFIX = "renderFeature.";

    private final String metadataName;
    private final String runtimeCapabilityId;

    SculkRenderFeature(final String metadataName, final String runtimeCapabilityId) {
        this.metadataName = metadataName;
        this.runtimeCapabilityId = runtimeCapabilityId;
    }

    public String metadataName() {
        return this.metadataName;
    }

    public String metadataProperty() {
        return METADATA_PREFIX + this.metadataName;
    }

    public Optional<String> runtimeCapabilityId() {
        return Optional.ofNullable(this.runtimeCapabilityId);
    }
}
