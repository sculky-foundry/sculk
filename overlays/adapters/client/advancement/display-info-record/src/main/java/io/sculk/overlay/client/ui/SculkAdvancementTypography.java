package io.sculk.overlay.client.ui;

import net.minecraft.advancements.DisplayInfo;
import net.minecraft.network.chat.Component;

/** Exact preview DisplayInfo accessor adapter for advancement typography. */
public final class SculkAdvancementTypography {
    private SculkAdvancementTypography() {
    }

    public static Component title(final DisplayInfo display) {
        return SculkMenuTypography.withMenuFont(display.title());
    }

    public static Component description(final DisplayInfo display) {
        return SculkMenuTypography.withMenuFont(display.description());
    }
}
