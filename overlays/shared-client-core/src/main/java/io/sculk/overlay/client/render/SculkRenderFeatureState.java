package io.sculk.overlay.client.render;

public enum SculkRenderFeatureState {
    SUPPORTED("supported"),
    EXPERIMENTAL("experimental"),
    UNSUPPORTED("unsupported");

    private final String metadataValue;

    SculkRenderFeatureState(final String metadataValue) {
        this.metadataValue = metadataValue;
    }

    public String metadataValue() {
        return this.metadataValue;
    }

    public boolean permitsUse() {
        return this != UNSUPPORTED;
    }

    public static SculkRenderFeatureState fromMetadataValue(final String value) {
        for (SculkRenderFeatureState state : values()) {
            if (state.metadataValue.equals(value)) {
                return state;
            }
        }
        throw new IllegalArgumentException("Unknown Sculk render feature state: " + value);
    }
}
