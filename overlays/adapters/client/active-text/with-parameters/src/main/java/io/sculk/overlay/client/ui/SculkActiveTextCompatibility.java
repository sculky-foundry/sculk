package io.sculk.overlay.client.ui;

import net.minecraft.client.gui.ActiveTextCollector;
import net.minecraft.client.gui.TextAlignment;
import net.minecraft.network.chat.Component;

public final class SculkActiveTextCompatibility {
    private SculkActiveTextCompatibility() {
    }

    public static void menuText(
        final ActiveTextCollector collector,
        final TextAlignment alignment,
        final int x,
        final int y,
        final Component label
    ) {
        collector.accept(alignment, x, y, SculkMenuTypography.withMenuFont(label));
    }

    public static void menuText(
        final ActiveTextCollector collector,
        final TextAlignment alignment,
        final int x,
        final int y,
        final ActiveTextCollector.Parameters parameters,
        final Component label
    ) {
        collector.accept(alignment, x, y, parameters, SculkMenuTypography.withMenuFont(label));
    }
}
