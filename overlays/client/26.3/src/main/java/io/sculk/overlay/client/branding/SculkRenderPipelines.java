package io.sculk.overlay.client.branding;

import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import net.minecraft.client.renderer.RenderPipelines;

public final class SculkRenderPipelines {
    public static final RenderPipeline SCULK_LOGO = RenderPipelines.GUI_TEXTURED;

    public static RenderPipeline sculkLogo() {
        return SCULK_LOGO;
    }

    private SculkRenderPipelines() {
    }
}
