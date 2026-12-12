package io.sculk.overlay.server;

import io.sculk.overlay.runtime.SculkRuntimeBootstrap;

public final class SculkServerMarker {
    public static final String NAME = "Sculk";
    public static final String VERSION = "26.1.2";
    public static final String TARGET = "server";

    private SculkServerMarker() {
    }

    public static void startupHook() {
        SculkServerStartupBootstrap.run();
    }

    public static void serverMainHook() {
        SculkRuntimeBootstrap.bootstrap();
    }
}
