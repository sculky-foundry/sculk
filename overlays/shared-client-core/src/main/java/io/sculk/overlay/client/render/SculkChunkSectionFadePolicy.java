package io.sculk.overlay.client.render;

public final class SculkChunkSectionFadePolicy {
    private static final int VANILLA_RENDER_DISTANCE_CEILING = 32;

    private SculkChunkSectionFadePolicy() {
    }

    public static double effectiveFadeInSeconds(
        final int renderDistance,
        final double configuredFadeInSeconds
    ) {
        if (!Double.isFinite(configuredFadeInSeconds) || configuredFadeInSeconds <= 0.0D) {
            return 0.0D;
        }
        if (renderDistance > VANILLA_RENDER_DISTANCE_CEILING) {
            return 0.0D;
        }
        return configuredFadeInSeconds;
    }
}
