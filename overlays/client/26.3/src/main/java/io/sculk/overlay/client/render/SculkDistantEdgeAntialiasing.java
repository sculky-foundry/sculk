package io.sculk.overlay.client.render;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import io.sculk.overlay.client.runtime.SculkClientRuntimeBootstrap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.joml.Vector4f;

public final class SculkDistantEdgeAntialiasing {
    private SculkDistantEdgeAntialiasing() {
    }

    public static void renderAndApply(
        final LevelRenderer renderer,
        final GraphicsResourceAllocator resourceAllocator,
        final boolean renderBlockOutline,
        final CameraRenderState camera,
        final GpuBufferSlice fogBuffer,
        final Vector4f clearColor,
        final boolean firstRenderFlag,
        final boolean secondRenderFlag
    ) {
        SculkRenderCapabilitySet renderCapabilities = SculkClientRuntimeBootstrap.context()
            .renderCapabilities();
        if (renderCapabilities.permits(SculkRenderFeature.WORLD_SUPERSAMPLING)) {
            RenderTarget nativeTarget = Minecraft.getInstance().gameRenderer.mainRenderTarget();
            if (SculkWorldSupersamplingRuntime.renderAndResolve(
                nativeTarget,
                renderer,
                resourceAllocator,
                renderBlockOutline,
                camera,
                fogBuffer,
                clearColor,
                firstRenderFlag,
                secondRenderFlag
            )) {
                SculkDistantEdgePreviewFilterRuntime.invalidateHistory();
                return;
            }
        }
        if (!renderCapabilities.permits(SculkRenderFeature.DISTANT_RENDERING)) {
            RenderTarget nativeTarget = Minecraft.getInstance().gameRenderer.mainRenderTarget();
            boolean nativeOutline = SculkWorldSupersamplingRuntime.beginNativeBlockOutline(
                camera.projectionMatrix,
                camera.projectionMatrix,
                camera.viewRotationMatrix,
                nativeTarget
            );
            boolean renderCompleted = false;
            try {
                renderer.render(
                    resourceAllocator,
                    renderBlockOutline,
                    camera,
                    fogBuffer,
                    clearColor,
                    firstRenderFlag,
                    secondRenderFlag
                );
                renderCompleted = true;
            } finally {
                if (nativeOutline) {
                    if (renderCompleted) {
                        SculkWorldSupersamplingRuntime.finishNativeBlockOutline(nativeTarget);
                    } else {
                        SculkWorldSupersamplingRuntime.cancelNativeBlockOutline();
                    }
                }
            }
            return;
        }
        SculkDistantEdgePreviewFilterRuntime.renderAndApply(
            renderer,
            resourceAllocator,
            renderBlockOutline,
            camera,
            fogBuffer,
            clearColor,
            firstRenderFlag,
            secondRenderFlag
        );
    }

    public static RenderTarget mainRenderTarget(final GameRenderer renderer) {
        if (!SculkClientRuntimeBootstrap.context().renderCapabilities()
            .permits(SculkRenderFeature.WORLD_SUPERSAMPLING)) {
            return renderer.mainRenderTarget();
        }
        return SculkWorldSupersamplingRuntime.mainRenderTarget(renderer);
    }

    public static void close() {
        RenderSystem.assertOnRenderThread();
        SculkWorldSupersamplingRuntime.close();
        SculkDistantEdgePreviewFilterRuntime.close();
    }
}
