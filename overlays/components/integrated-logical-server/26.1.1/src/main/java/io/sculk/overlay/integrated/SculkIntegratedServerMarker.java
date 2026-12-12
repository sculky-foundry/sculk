package io.sculk.overlay.integrated;

import io.sculk.overlay.integrated.runtime.SculkIntegratedServerRuntimeBootstrap;

public final class SculkIntegratedServerMarker {
    public static final String NAME = "Sculk";
    public static final String VERSION = "26.1.1";
    public static final String TARGET = "client";
    public static final String COMPONENT = "integrated-logical-server";

    private SculkIntegratedServerMarker() {
    }

    public static void integratedServerLifecycleHook() {
        SculkIntegratedServerRuntimeBootstrap.startParallelRuntime();
    }
}
