package io.sculk.patcher.adapter;

import java.util.Locale;

public enum RenderFeature {
    WORLD_SUPERSAMPLING("world-supersampling"),
    DISTANT_RENDERING("distant-rendering"),
    TERRAIN_TEXTURE_SAMPLING("terrain-texture-sampling"),
    EXTENDED_DISTANCE_SECTION_FADE("extended-distance-section-fade");

    private final String id;

    RenderFeature(final String id) {
        this.id = id;
    }

    public static RenderFeature parse(final String value) {
        for (RenderFeature feature : values()) {
            if (feature.id.equals(value.toLowerCase(Locale.ROOT))) {
                return feature;
            }
        }
        throw new IllegalArgumentException("Unsupported exact-adapter render feature: " + value);
    }

    public String id() {
        return this.id;
    }
}
