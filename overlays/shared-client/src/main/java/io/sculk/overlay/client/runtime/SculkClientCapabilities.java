package io.sculk.overlay.client.runtime;

import io.sculk.overlay.client.render.SculkRenderFeature;

public final class SculkClientCapabilities {
    public static final String RUNTIME_BOOTSTRAP = "runtime.bootstrap";
    public static final String PATCHER_VERIFIED = "patcher.verified";
    public static final String CLIENT_PROFILE = "client.profile";
    public static final String CLIENT_IDENTITY = "client.identity";
    public static final String MAXIMUM_BRIGHTNESS = "client.settings.maximum-brightness";
    public static final String ROUNDED_AUDIO = "client.settings.rounded-audio";
    public static final String NAVIGATION_FOCUS = "client.ui.navigation-focus";
    public static final String ANISOTROPIC_FILTERING_16X = "client.rendering.anisotropic-filtering-16x";
    public static final String WORLD_SUPERSAMPLING = SculkRenderFeature.WORLD_SUPERSAMPLING
        .runtimeCapabilityId()
        .orElseThrow();
    public static final String DISTANT_RENDERING = SculkRenderFeature.DISTANT_RENDERING
        .runtimeCapabilityId()
        .orElseThrow();
    public static final String DETACHED_SECTION_DECODE = "client.chunk-loading.detached-section-decode";
    public static final String STARTUP_BRANDING = "client.startup.branding";

    private SculkClientCapabilities() {
    }
}
