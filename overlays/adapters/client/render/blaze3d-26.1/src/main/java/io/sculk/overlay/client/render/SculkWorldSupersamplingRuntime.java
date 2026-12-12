package io.sculk.overlay.client.render;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.shaders.UniformType;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.textures.FilterMode;
import io.sculk.overlay.client.diagnostics.SculkClientDiagnostics;
import io.sculk.overlay.client.runtime.SculkClientRuntimeBootstrap;
import java.util.OptionalInt;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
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
    private static final Identifier SCREEN_QUAD_SHADER_ID = Identifier.fromNamespaceAndPath(
        "minecraft",
        "core/screenquad"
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
        final DeltaTracker deltaTracker,
        final boolean renderBlockOutline,
        final CameraRenderState camera,
        final Matrix4fc viewRotationMatrix,
        final GpuBufferSlice fogBuffer,
        final Vector4f clearColor,
        final boolean firstRenderFlag,
        final net.minecraft.client.renderer.chunk.ChunkSectionsToRender chunkSections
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
                if (!RenderSystem.getDevice().precompilePipeline(pipeline()).isValid()) {
                    throw new IllegalStateException("Sculk render pipeline could not be compiled");
                }
                ensureSupersampleTarget(nativeTarget, scalePercent);
                clearSupersampleTarget(clearColor);
                resizeWorldRenderer(renderer, supersampleTarget.width, supersampleTarget.height);
                Matrix4f outlineProjection = finalProjectionFor(
                    camera.projectionMatrix,
                    camera.projectionMatrix
                );
                SculkBlockOutlineSupersamplingRenderer.beginFrame(
                    outlineProjection,
                    outlineProjection,
                    viewRotationMatrix,
                    supersampleTarget.width,
                    supersampleTarget.height,
                    nativeTarget.width,
                    nativeTarget.height
                );
                supersamplingActive = true;
                outlineCaptureActive = true;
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

    public static RenderTarget mainRenderTarget(final Minecraft renderer) {
        if (!SculkClientRuntimeBootstrap.context().renderCapabilities()
            .permits(SculkRenderFeature.WORLD_SUPERSAMPLING)) {
            return renderer.getMainRenderTarget();
        }
        return supersamplingActive ? supersampleTarget : renderer.getMainRenderTarget();
    }

    public static GpuBufferSlice captureFinalWorldProjection(
        final ProjectionMatrixBuffer buffer,
        final Matrix4f projection
    ) {
        finalWorldProjection = new Matrix4f(projection);
        return buffer.getBuffer(projection);
    }

    public static void submitBlockOutline(
        final PoseStack pose,
        final com.mojang.blaze3d.vertex.VertexConsumer consumer,
        final VoxelShape shape,
        final double x,
        final double y,
        final double z,
        final int color,
        final float lineWidth
    ) {
        if (outlineCaptureActive) {
            pose.pushPose();
            try {
                pose.translate(x, y, z);
                if (SculkBlockOutlineSupersamplingRenderer.capture(pose, shape, color, lineWidth)) {
                    return;
                }
            } finally {
                pose.popPose();
            }
        }
        net.minecraft.client.renderer.ShapeRenderer.renderShape(pose, consumer, shape, x, y, z, color, lineWidth);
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
        if (nativeTarget.getDepthTexture() == null || nativeTarget.width <= 0 || nativeTarget.height <= 0) {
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
            true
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
            net.minecraft.util.ARGB.colorFromFloat(clearColor.w(), clearColor.x(), clearColor.y(), clearColor.z()),
            supersampleTarget.getDepthTexture(),
            1.0
        );
    }

    private static void resolveSupersampleTarget(final RenderTarget nativeTarget) {
        CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
        try (RenderPass pass = encoder.createRenderPass(
            () -> "Sculk world supersampling resolve",
            nativeTarget.getColorTextureView(),
            OptionalInt.empty()
        )) {
            pass.setPipeline(pipeline());
            RenderSystem.bindDefaultUniforms(pass);
            pass.bindTexture(
                "InSampler",
                supersampleTarget.getColorTextureView(),
                RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR)
            );
            pass.draw(0, 3);
        }
    }

    private static RenderPipeline pipeline() {
        if (pipeline == null) {
            pipeline = RenderPipeline.builder()
                .withLocation(PIPELINE_ID)
                .withVertexShader(SCREEN_QUAD_SHADER_ID)
                .withFragmentShader(FRAGMENT_SHADER_ID)
                .withUniform("Projection", UniformType.UNIFORM_BUFFER)
                .withSampler("InSampler")
                .withColorTargetState(ColorTargetState.DEFAULT)
                .withVertexFormat(DefaultVertexFormat.EMPTY, VertexFormat.Mode.TRIANGLES)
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
