package io.sculk.overlay.client.branding;

import net.minecraft.client.gui.GuiPipeline;

public final class SculkRenderPipelines {
    public static final GuiPipeline SCULK_LOGO = GuiPipeline.TEXTURED;

    public static GuiPipeline sculkLogo() {
        return SCULK_LOGO;
    }

    private SculkRenderPipelines() {
    }
}
