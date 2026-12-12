package io.sculk.patcher.adapter;

import java.util.Locale;

public enum RendererAPI {
    BLAZE3D_PIPELINE("blaze3d-pipeline"),
    RENDERPEARL("renderpearl"),
    RENDERPEARL_MINECRAFT_PIPELINE("renderpearl-minecraft-pipeline"),
    NONE("none"),
    UNKNOWN("unknown");

    private final String id;

    RendererAPI(final String id) {
        this.id = id;
    }

    public static RendererAPI parse(final String value) {
        for (RendererAPI api : values()) {
            if (api.id.equals(value.toLowerCase(Locale.ROOT))) {
                return api;
            }
        }
        throw new IllegalArgumentException("Unsupported exact-adapter renderer API: " + value);
    }

    public String id() {
        return this.id;
    }
}
