package io.sculk.overlay.client.ui;

import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;

public final class SculkMouseFocus {
    private SculkMouseFocus() {
    }

    public static void setFocusedAfterMouseInteraction(
        final ContainerEventHandler container,
        final GuiEventListener child
    ) {
        if (container instanceof Screen screen && !SculkActiveScreenAccess.isActive(screen)) {
            return;
        }
        container.setFocused(child);
    }
}
