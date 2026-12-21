package io.sculk.overlay.client.render;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.textures.FilterMode;
import io.sculk.overlay.client.diagnostics.SculkClientDiagnostics;
import io.sculk.overlay.client.runtime.SculkClientRuntimeBootstrap;
import java.util.Optional;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderPassLayouts;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Matrix4fc;
import org.joml.Matrix4f;
import org.joml.Vector4f;

public final class SculkWorldSupersamplingRuntime {
    private static final Identifier SCREEN_TRIANGLE_SHADER_ID = Identifier.fromNamespaceAndPath(
        "minecraft",
        "core/screentriangle"
    );
    private static final Identifier PIPELINE_ID = Identifier.fromNamespaceAndPath(
        "sculk",
        "pipeline/world_supersample_resolve"
    );
    private static final Identifier FRAGMENT_SHADER_ID = Identifier.fromNamespaceAndPath(
        "minecraft",
        "core/world_supersample_resolve"
    );
    private static RenderPipeline pipeline;
    private static RenderTarget supersampleTarget;
    private static boolean supersamplingActive;
    private static boolean outlineCaptureActive;
    private static int failedScalePercent = -1;
    private static int worldRendererWidth = -1;
    private static int worldRendererHeight = -1;
    private static Matrix4f finalWorldProjection;

    private SculkWorldSupersamplingRuntime() {
    }

    public static boolean renderAndResolve(
        final RenderTarget nativeTarget,
        final LevelRenderer renderer,
        final GraphicsResourceAllocator resourceAllocator,
        final boolean renderBlockOutline,
        final CameraRenderState camera,
        final GpuBufferSlice fogBuffer,
        final boolean renderFlag
    ) {
        if (!SculkClientRuntimeBootstrap.context().renderCapabilities()
            .permits(SculkRenderFeature.WORLD_SUPERSAMPLING)) {
            return false;
        }
        if (SculkWorldSupersamplingOption.enabled()) {
            int scalePercent = SculkWorldSupersamplingOption.scalePercent();
            if (scalePercent == failedScalePercent) {
                return false;
            }
            try {
                RenderSystem.getCompiledPipeline(pipeline(), RenderPassLayouts.COLOR_ONLY.subpass(0));
                ensureSupersampleTarget(nativeTarget, scalePercent);
                clearSupersampleTarget(camera.fogData.color);
                resizeWorldRenderer(renderer, supersampleTarget.width, supersampleTarget.height);
                Matrix4f outlineProjection = finalProjectionFor(
                    camera.projectionMatrix,
                    camera.projectionMatrix
                );
                SculkBlockOutlineSupersamplingRenderer.beginFrame(
                    outlineProjection,
                    outlineProjection,
                    camera.viewRotationMatrix,
                    supersampleTarget.width,
                    supersampleTarget.height,
                    nativeTarget.width,
                    nativeTarget.height
                );
                supersamplingActive = true;
                outlineCaptureActive = true;
                try {
                    renderer.render(
                        resourceAllocator,
                        renderBlockOutline,
                        camera,
                        fogBuffer,
                        renderFlag
                    );
                    supersamplingActive = false;
                    outlineCaptureActive = false;
                    resolveSupersampleTarget(nativeTarget);
                    SculkBlockOutlineSupersamplingRenderer.render(nativeTarget, supersampleTarget);
                    return true;
                } finally {
                    supersamplingActive = false;
                    outlineCaptureActive = false;
                    SculkBlockOutlineSupersamplingRenderer.endFrame();
                }
            } catch (RuntimeException exception) {
                supersamplingActive = false;
                failedScalePercent = scalePercent;
                destroySupersampleTarget();
                SculkBlockOutlineSupersamplingRenderer.close();
                resizeWorldRenderer(renderer, nativeTarget.width, nativeTarget.height);
                SculkClientDiagnostics.errorRateLimited(
                    "WORLD_SUPERSAMPLING_RENDER_FAILED",
                    "world-supersampling",
                    SculkClientRuntimeBootstrap.context().minecraftVersion(),
                    "client",
                    "render",
                    "World supersampling failed for the selected scale; choose another value or disable and re-enable to retry",
                    exception
                );
            }
        } else {
            failedScalePercent = -1;
            destroySupersampleTarget();
            SculkBlockOutlineSupersamplingRenderer.close();
            resizeWorldRenderer(renderer, nativeTarget.width, nativeTarget.height);
        }
        return false;
    }

    public static RenderTarget mainRenderTarget(final GameRenderer renderer) {
        if (!SculkClientRuntimeBootstrap.context().renderCapabilities()
            .permits(SculkRenderFeature.WORLD_SUPERSAMPLING)) {
            return renderer.mainRenderTarget();
        }
        return supersamplingActive ? supersampleTarget : renderer.mainRenderTarget();
    }

    public static GpuBufferSlice captureFinalWorldProjection(
        final ProjectionMatrixBuffer buffer,
        final Matrix4f projection
    ) {
        finalWorldProjection = new Matrix4f(projection);
        return buffer.getBuffer(projection);
    }

    public static void submitBlockOutline(
        final SubmitNodeCollector collector,
        final PoseStack pose,
        final VoxelShape shape,
        final RenderType renderType,
        final int color,
        final float lineWidth,
        final boolean translucent
    ) {
        if (outlineCaptureActive && SculkBlockOutlineSupersamplingRenderer.capture(
            pose,
            shape,
            color,
            lineWidth
        )) {
            return;
        }
        collector.submitShapeOutline(
            pose,
            shape,
            renderType,
            color,
            lineWidth,
            translucent
        );
    }

    public static void close() {
        supersamplingActive = false;
        outlineCaptureActive = false;
        failedScalePercent = -1;
        destroySupersampleTarget();
        SculkBlockOutlineSupersamplingRenderer.close();
        finalWorldProjection = null;
        pipeline = null;
    }

    static boolean beginNativeBlockOutline(
        final Matrix4fc projectionMatrix,
        final Matrix4fc depthProjectionMatrix,
        final Matrix4fc viewRotationMatrix,
        final RenderTarget nativeTarget
    ) {
        if (!SculkWorldSupersamplingOption.enabled()) {
            return false;
        }
        SculkBlockOutlineSupersamplingRenderer.beginFrame(
            finalProjectionFor(projectionMatrix, projectionMatrix),
            finalProjectionFor(depthProjectionMatrix, projectionMatrix),
            viewRotationMatrix,
            nativeTarget.width,
            nativeTarget.height,
            nativeTarget.width,
            nativeTarget.height
        );
        outlineCaptureActive = true;
        return true;
    }

    static void finishNativeBlockOutline(final RenderTarget nativeTarget) {
        outlineCaptureActive = false;
        try {
            SculkBlockOutlineSupersamplingRenderer.render(nativeTarget, nativeTarget);
        } finally {
            SculkBlockOutlineSupersamplingRenderer.endFrame();
        }
    }

    static void cancelNativeBlockOutline() {
        outlineCaptureActive = false;
        SculkBlockOutlineSupersamplingRenderer.endFrame();
    }

    private static Matrix4f finalProjectionFor(
        final Matrix4fc requestedProjection,
        final Matrix4fc referenceProjection
    ) {
        Matrix4f result = finalWorldProjection == null
            ? new Matrix4f(referenceProjection)
            : new Matrix4f(finalWorldProjection);
        return result
            .m20(result.m20() + requestedProjection.m20() - referenceProjection.m20())
            .m21(result.m21() + requestedProjection.m21() - referenceProjection.m21());
    }

    private static void ensureSupersampleTarget(
        final RenderTarget nativeTarget,
        final int scalePercent
    ) {
        if (!nativeTarget.hasDepth() || nativeTarget.width <= 0 || nativeTarget.height <= 0) {
            throw new IllegalStateException("World supersampling requires a non-empty colour/depth target");
        }
        int width = scaledDimension(nativeTarget.width, scalePercent);
        int height = scaledDimension(nativeTarget.height, scalePercent);
        if (supersampleTarget != null
            && supersampleTarget.width == width
            && supersampleTarget.height == height
            && supersampleTarget.getColorTexture().getFormat()
                == nativeTarget.getColorTexture().getFormat()
            && supersampleTarget.getDepthTexture().getFormat()
                == nativeTarget.getDepthTexture().getFormat()) {
            return;
        }

        destroySupersampleTarget();
        supersampleTarget = new TextureTarget(
            "Sculk world supersampling " + scalePercent + "%",
            width,
            height,
            nativeTarget.getColorTexture().getFormat(),
            nativeTarget.getDepthTexture().getFormat()
        );
    }

    private static int scaledDimension(final int nativeDimension, final int scalePercent) {
        long scaled = ((long) nativeDimension * scalePercent + 99L) / 100L;
        if (scaled <= 0L || scaled > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Invalid world supersampling dimensions");
        }
        return (int) scaled;
    }

    private static void resizeWorldRenderer(
        final LevelRenderer renderer,
        final int width,
        final int height
    ) {
        if (worldRendererWidth != width || worldRendererHeight != height) {
            renderer.resize(width, height);
            worldRendererWidth = width;
            worldRendererHeight = height;
        }
    }

    private static void clearSupersampleTarget(final Vector4f clearColor) {
        CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
        encoder.clearColorAndDepthTextures(
            supersampleTarget.getColorTexture(),
            clearColor,
            supersampleTarget.getDepthTexture(),
            0.0
        );
        encoder.submit();
    }

    private static void resolveSupersampleTarget(final RenderTarget nativeTarget) {
        CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
        try (RenderPass pass = encoder.createRenderPass(
            () -> "Sculk world supersampling resolve",
            RenderPassLayouts.COLOR_ONLY,
            nativeTarget.getColorTextureView(),
            Optional.empty()
        )) {
            pass.setPipeline(RenderSystem.getCompiledPipeline(pipeline(), pass.activeSubpass()));
            RenderSystem.bindDefaultUniforms(pass);
            pass.setUniform(
                "InSampler",
                supersampleTarget.getColorTextureView(),
                RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR)
            );
            pass.draw(3, 1, 0, 0);
        }
        encoder.submit();
    }

    private static RenderPipeline pipeline() {
        if (pipeline == null) {
            pipeline = RenderPipeline.builder()
                .withLocation(PIPELINE_ID)
                .withVertexShader(SCREEN_TRIANGLE_SHADER_ID)
                .withFragmentShader(FRAGMENT_SHADER_ID)
                .withBindGroupLayout(BindGroupLayouts.PROJECTION)
                .withBindGroupLayout(BindGroupLayouts.IN_SAMPLER)
                .withColorTargetState(ColorTargetState.DEFAULT)
                .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
                .withCull(false)
                .build();
        }
        return pipeline;
    }

    private static void destroySupersampleTarget() {
        if (supersampleTarget != null) {
            supersampleTarget.destroyBuffers();
            supersampleTarget = null;
        }
    }
}
