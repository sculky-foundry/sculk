package io.sculk.overlay.client.ui;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.network.chat.Component;

/** Applies the shared Sculk menu typography to legacy vanilla option-group headers. */
public final class SculkMenuGroupHeaderWidget extends StringWidget {
    public SculkMenuGroupHeaderWidget(final Component title, final Font font) {
        super(SculkMenuTypography.menuGroupHeaderLabel(title), font);
    }
}
