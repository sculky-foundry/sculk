package io.sculk.overlay.client.render;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import io.sculk.overlay.client.runtime.SculkClientRuntimeBootstrap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.joml.Vector4f;
import org.joml.Matrix4fc;

public final class SculkDistantEdgeAntialiasing {
    private SculkDistantEdgeAntialiasing() {
    }

    public static void renderAndApply(
        final LevelRenderer renderer,
        final GraphicsResourceAllocator resourceAllocator,
        final DeltaTracker deltaTracker,
        final boolean renderBlockOutline,
        final CameraRenderState camera,
        final Matrix4fc viewRotationMatrix,
        final GpuBufferSlice fogBuffer,
        final Vector4f clearColor,
        final boolean firstRenderFlag,
        final net.minecraft.client.renderer.chunk.ChunkSectionsToRender chunkSections
    ) {
        SculkRenderCapabilitySet renderCapabilities = SculkClientRuntimeBootstrap.context()
            .renderCapabilities();
        if (renderCapabilities.permits(SculkRenderFeature.WORLD_SUPERSAMPLING)) {
            RenderTarget nativeTarget = Minecraft.getInstance().getMainRenderTarget();
            if (SculkWorldSupersamplingRuntime.renderAndResolve(
                nativeTarget,
                renderer,
                resourceAllocator,
                deltaTracker,
                renderBlockOutline,
                camera,
                viewRotationMatrix,
                fogBuffer,
                clearColor,
                firstRenderFlag,
                chunkSections
            )) {
                SculkDistantEdgePreviewFilterRuntime.invalidateHistory();
                return;
            }
        }
        if (!renderCapabilities.permits(SculkRenderFeature.DISTANT_RENDERING)) {
            RenderTarget nativeTarget = Minecraft.getInstance().getMainRenderTarget();
            boolean nativeOutline = SculkWorldSupersamplingRuntime.beginNativeBlockOutline(
                camera.projectionMatrix,
                camera.projectionMatrix,
                viewRotationMatrix,
                nativeTarget
            );
            boolean renderCompleted = false;
            try {
                renderer.renderLevel(
                    resourceAllocator,
                    deltaTracker,
                    renderBlockOutline,
                    camera,
                    viewRotationMatrix,
                    fogBuffer,
                    clearColor,
                    firstRenderFlag,
                    chunkSections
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
            deltaTracker,
            renderBlockOutline,
            camera,
            viewRotationMatrix,
            fogBuffer,
            clearColor,
            firstRenderFlag,
            chunkSections
        );
    }

    public static RenderTarget mainRenderTarget(final Minecraft renderer) {
        if (!SculkClientRuntimeBootstrap.context().renderCapabilities()
            .permits(SculkRenderFeature.WORLD_SUPERSAMPLING)) {
            return renderer.getMainRenderTarget();
        }
        return SculkWorldSupersamplingRuntime.mainRenderTarget(renderer);
    }

    public static void close() {
        RenderSystem.assertOnRenderThread();
        SculkWorldSupersamplingRuntime.close();
        SculkDistantEdgePreviewFilterRuntime.close();
    }
}
