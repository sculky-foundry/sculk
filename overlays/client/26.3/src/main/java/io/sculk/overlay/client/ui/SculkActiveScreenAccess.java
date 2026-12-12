package io.sculk.overlay.client.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;

final class SculkActiveScreenAccess {
    private SculkActiveScreenAccess() {
    }

    static boolean isActive(final Screen screen) {
        return Minecraft.getInstance().gui.screen() == screen;
    }
}
