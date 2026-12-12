package io.sculk.overlay.client;

import io.sculk.overlay.client.runtime.SculkClientRuntimeBootstrap;

public final class SculkClientMarker {
    public static final String NAME = "Sculk";
    public static final String VERSION = "26.1.2";
    public static final String TARGET = "client";

    private SculkClientMarker() {
    }

    public static void startupHook() {
        SculkClientRuntimeBootstrap.bootstrap();
    }
}
