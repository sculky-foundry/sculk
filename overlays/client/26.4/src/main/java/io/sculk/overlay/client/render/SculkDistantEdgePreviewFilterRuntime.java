package io.sculk.overlay.client.render;

import io.sculk.overlay.client.diagnostics.SculkClientDiagnostics;
import io.sculk.overlay.client.runtime.SculkClientRuntimeBootstrap;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTexture;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderPassLayouts;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.resources.Identifier;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector4f;

public final class SculkDistantEdgePreviewFilterRuntime {
    private static final int MINIMUM_FILTER_RENDER_DISTANCE = 16;
    private static final double CAMERA_CUT_DISTANCE_SQUARED = 256.0;
    private static final int TEMPORAL_UNIFORM_SIZE = 80;
    private static final int JITTER_SAMPLE_COUNT = 8;
    private static final Identifier PIPELINE_ID = Identifier.fromNamespaceAndPath(
        "sculk",
        "pipeline/distant_edge_antialias"
    );
    private static final Identifier FRAGMENT_SHADER_ID = Identifier.fromNamespaceAndPath(
        "minecraft",
        "core/distant_edge_antialias"
    );
    private static final Identifier SCREEN_TRIANGLE_SHADER_ID = Identifier.fromNamespaceAndPath(
        "minecraft",
        "core/screentriangle"
    );
    private static final BindGroupLayout SAMPLERS = BindGroupLayout.builder()
        .withUniform("InSampler", UniformType.COMBINED_IMAGE_SAMPLER)
        .withUniform("DepthSampler", UniformType.COMBINED_IMAGE_SAMPLER)
        .withUniform("HistorySampler", UniformType.COMBINED_IMAGE_SAMPLER)
        .withUniform("HistoryDepthSampler", UniformType.COMBINED_IMAGE_SAMPLER)
        .build();
    private static final BindGroupLayout TEMPORAL_UNIFORM = BindGroupLayout.builder()
        .withUniform("TemporalData", UniformType.UNIFORM_BUFFER)
        .build();

    private static RenderPipeline pipeline;
    private static GpuBuffer temporalBuffer;
    private static RenderTarget scratchTarget;
    private static RenderTarget historyReadTarget;
    private static RenderTarget historyWriteTarget;
    private static boolean historyValid;
    private static LevelRenderer previousRenderer;
    private static final Matrix4f previousProjection = new Matrix4f();
    private static final Matrix4f previousViewRotation = new Matrix4f();
    private static double previousCameraX;
    private static double previousCameraY;
    private static double previousCameraZ;
    private static boolean previousCameraValid;
    private static int jitterIndex;
    private static RenderTarget proofInputTarget;
    private static RenderTarget proofShaderTarget;
    private static RenderTarget proofReadbackTarget;
    private static SculkDistantEdgeGPUProofGate gpuProof;
    private static boolean disabled;

    private SculkDistantEdgePreviewFilterRuntime() {
    }

    public static void renderAndApply(
        final LevelRenderer renderer,
        final GraphicsResourceAllocator resourceAllocator,
        final boolean renderBlockOutline,
        final CameraRenderState camera,
        final GpuBufferSlice fogBuffer,
        final boolean renderFlag
    ) {
        Minecraft minecraft = Minecraft.getInstance();
        RenderTarget nativeTarget = minecraft.gameRenderer.mainRenderTarget();
        RenderTarget jitterTarget = nativeTarget;
        Matrix4f originalProjection = new Matrix4f(camera.projectionMatrix);
        Matrix4f jitteredProjection = temporalJitterReady()
            ? jitteredProjection(originalProjection, jitterTarget.width, jitterTarget.height)
            : new Matrix4f(originalProjection);
        boolean nativeOutline = SculkWorldSupersamplingRuntime.beginNativeBlockOutline(
            originalProjection,
            jitteredProjection,
            camera.viewRotationMatrix,
            nativeTarget
        );
        camera.projectionMatrix.set(jitteredProjection);
        boolean renderCompleted = false;
        try {
            try {
                renderer.render(
                    resourceAllocator,
                    renderBlockOutline,
                    camera,
                    fogBuffer,
                    renderFlag
                );
            } finally {
                camera.projectionMatrix.set(originalProjection);
            }

            if (!disabled && minecraft.options.getEffectiveRenderDistance() >= MINIMUM_FILTER_RENDER_DISTANCE) {
                if (gpuProof == null) {
                    startGPUProof();
                }
                if (!disabled) {
                    apply(minecraft.gameRenderer.mainRenderTarget(), renderer, camera, jitteredProjection);
                }
            }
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
    }

    public static void invalidateHistory() {
        historyValid = false;
    }

    private static void startGPUProof() {
        RenderSystem.assertOnRenderThread();
        gpuProof = SculkDistantEdgeGPUProofGate.pending();
        try {
            proofInputTarget = new TextureTarget(
                "Sculk distant edge GPU proof input",
                1,
                1,
                GpuFormat.RGBA8_UNORM,
                null
            );
            proofShaderTarget = new TextureTarget(
                "Sculk distant edge GPU proof shader output",
                1,
                1,
                GpuFormat.RGBA8_UNORM,
                null
            );
            proofReadbackTarget = new TextureTarget(
                "Sculk distant edge GPU proof readback",
                1,
                1,
                GpuFormat.RGBA8_UNORM,
                null
            );

            CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
            clear(encoder, proofInputTarget, new Vector4f(0.0F, 1.0F, 0.0F, 1.0F));
            clear(encoder, proofReadbackTarget, new Vector4f(1.0F, 0.0F, 1.0F, 1.0F));
            try (RenderPass pass = encoder.createRenderPass(
                () -> "Sculk distant edge GPU proof shader",
                RenderPassLayouts.COLOR_ONLY,
                proofShaderTarget.getColorTextureView(),
                Optional.of(new Vector4f(1.0F, 0.0F, 1.0F, 1.0F))
            )) {
            pass.setPipeline(RenderSystem.getCompiledPipeline(pipeline(), pass.activeSubpass()));
            RenderSystem.bindDefaultUniforms(pass);
            pass.setUniform("TemporalData", temporalBuffer());
                pass.setUniform(
                    "InSampler",
                    proofInputTarget.getColorTextureView(),
                    RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR)
                );
            pass.setUniform(
                "DepthSampler",
                proofInputTarget.getColorTextureView(),
                RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST)
            );
            pass.setUniform(
                "HistorySampler",
                proofInputTarget.getColorTextureView(),
                RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR)
            );
            pass.setUniform(
                "HistoryDepthSampler",
                proofInputTarget.getColorTextureView(),
                RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST)
            );
            pass.draw(3, 1, 0, 0);
            }
            encoder.copyTextureToTexture(
                proofShaderTarget.getColorTexture(),
                proofReadbackTarget.getColorTexture(),
                0,
                0,
                0,
                0,
                0,
                1,
                1
            );
            encoder.submit();
            Screenshot.takeScreenshot(proofReadbackTarget, SculkDistantEdgePreviewFilterRuntime::completeGPUProof);
        } catch (RuntimeException exception) {
            gpuProof = SculkDistantEdgeGPUProofGate.fromReadback(0xFFFF00FF);
            destroyProofTargets();
            SculkClientDiagnostics.errorRateLimited(
                "DISTANT_EDGE_GPU_PROOF_START_FAILED",
                "distant-edge-aa",
                SculkClientRuntimeBootstrap.context().minecraftVersion(),
                "client",
                "gpu-proof",
                "Distant-edge GPU proof could not be started; no success announcement was emitted",
                exception
            );
        }
    }

    private static void clear(
        final CommandEncoder encoder,
        final RenderTarget target,
        final Vector4f color
    ) {
        try (RenderPass ignored = encoder.createRenderPass(
            () -> "Sculk distant edge GPU proof clear",
            RenderPassLayouts.COLOR_ONLY,
            target.getColorTextureView(),
            Optional.of(color)
        )) {
        }
    }

    private static void completeGPUProof(final NativeImage image) {
        try (image) {
            SculkDistantEdgeGPUProofGate result = SculkDistantEdgeGPUProofGate.fromReadback(image.getPixel(0, 0));
            gpuProof = result;
            if (result.permitsActive()) {
                SculkClientDiagnostics.exactInfoOnce(
                    "DISTANT_EDGE_GPU_PROOF_PASSED",
                    "[Sculk] Distant terrain edge antialiasing is active after a passed GPU draw/copy readback."
                );
            } else {
                SculkClientDiagnostics.errorRateLimited(
                    "DISTANT_EDGE_GPU_PROOF_FAILED",
                    "distant-edge-aa",
                    SculkClientRuntimeBootstrap.context().minecraftVersion(),
                    "client",
                    "gpu-proof",
                    "Distant-edge GPU proof readback did not match the expected pixel",
                    null,
                    "expectedArgb",
                    String.format("0x%08X", result.expectedPixelArgb()),
                    "actualArgb",
                    String.format("0x%08X", result.actualPixelArgb())
                );
            }
        } catch (RuntimeException exception) {
            gpuProof = SculkDistantEdgeGPUProofGate.fromReadback(0xFFFF00FF);
            SculkClientDiagnostics.errorRateLimited(
                "DISTANT_EDGE_GPU_PROOF_READBACK_FAILED",
                "distant-edge-aa",
                SculkClientRuntimeBootstrap.context().minecraftVersion(),
                "client",
                "gpu-proof",
                "Distant-edge GPU proof readback failed; no success announcement was emitted",
                exception
            );
        } finally {
            destroyProofTargets();
        }
    }

    private static void apply(
        final RenderTarget mainTarget,
        final LevelRenderer renderer,
        final CameraRenderState camera,
        final Matrix4fc projectionMatrix
    ) {
        RenderSystem.assertOnRenderThread();
        if (!mainTarget.hasDepth() || mainTarget.width <= 0 || mainTarget.height <= 0) {
            return;
        }

        try {
            ensureScratchTarget(mainTarget);
            ensureHistoryTargets(mainTarget);
            Matrix4f reprojection = updateTemporalState(renderer, camera, projectionMatrix);
            boolean useHistory = historyValid;
            CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
            encoder.writeToBuffer(temporalBuffer().slice(), temporalData(reprojection, useHistory));
            if (!historyValid) {
                copyTexture(encoder, mainTarget.getColorTexture(), historyReadTarget.getColorTexture(), mainTarget);
                copyTexture(encoder, mainTarget.getDepthTexture(), historyReadTarget.getDepthTexture(), mainTarget);
            }
            try (RenderPass pass = encoder.createRenderPass(
                () -> "Sculk distant edge antialiasing",
                RenderPassLayouts.COLOR_ONLY,
                scratchTarget.getColorTextureView(),
                Optional.empty()
            )) {
                pass.setPipeline(RenderSystem.getCompiledPipeline(pipeline(), pass.activeSubpass()));
                RenderSystem.bindDefaultUniforms(pass);
                pass.setUniform(
                    "InSampler",
                    mainTarget.getColorTextureView(),
                    RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR)
                );
                pass.setUniform(
                    "DepthSampler",
                    mainTarget.getDepthTextureView(),
                    RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST)
                );
                pass.setUniform(
                    "HistorySampler",
                    historyReadTarget.getColorTextureView(),
                    RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR)
                );
                pass.setUniform(
                    "HistoryDepthSampler",
                    historyReadTarget.getDepthTextureView(),
                    RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST)
                );
                pass.setUniform("TemporalData", temporalBuffer);
                pass.draw(3, 1, 0, 0);
            }
            encoder.copyTextureToTexture(
                scratchTarget.getColorTexture(),
                mainTarget.getColorTexture(),
                0,
                0,
                0,
                0,
                0,
                mainTarget.width,
                mainTarget.height
            );
            encoder.copyTextureToTexture(
                scratchTarget.getColorTexture(),
                historyWriteTarget.getColorTexture(),
                0,
                0,
                0,
                0,
                0,
                mainTarget.width,
                mainTarget.height
            );
            copyTexture(encoder, mainTarget.getDepthTexture(), historyWriteTarget.getDepthTexture(), mainTarget);
            encoder.submit();
            RenderTarget previousHistory = historyReadTarget;
            historyReadTarget = historyWriteTarget;
            historyWriteTarget = previousHistory;
            historyValid = true;
        } catch (RuntimeException exception) {
            disabled = true;
            destroyScratchTarget();
            destroyHistoryTargets();
            destroyTemporalBuffer();
            SculkClientDiagnostics.errorRateLimited(
                "DISTANT_EDGE_RENDER_FAILED",
                "distant-edge-aa",
                SculkClientRuntimeBootstrap.context().minecraftVersion(),
                "client",
                "render",
                "Extended-distance edge antialiasing was disabled after a render failure",
                exception
            );
        }
    }

    private static RenderPipeline pipeline() {
        if (pipeline == null) {
            RenderPipeline.Builder builder = RenderPipeline.builder()
                .withLocation(PIPELINE_ID)
                .withVertexShader(SCREEN_TRIANGLE_SHADER_ID)
                .withFragmentShader(FRAGMENT_SHADER_ID)
                .withBindGroupLayout(BindGroupLayouts.PROJECTION)
                .withBindGroupLayout(TEMPORAL_UNIFORM)
                .withBindGroupLayout(SAMPLERS)
                .withColorTargetState(ColorTargetState.DEFAULT)
                .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
                .withCull(false);
            if (RenderSystem.getDevice().getDeviceInfo().isZZeroToOne()) {
                builder.withShaderDefine("SCULK_Z_ZERO_TO_ONE");
            }
            pipeline = builder.build();
        }
        return pipeline;
    }

    private static void ensureScratchTarget(final RenderTarget mainTarget) {
        GpuTexture source = mainTarget.getColorTexture();
        if (scratchTarget != null
            && scratchTarget.width == mainTarget.width
            && scratchTarget.height == mainTarget.height
            && scratchTarget.getColorTexture().getFormat() == source.getFormat()) {
            return;
        }
        destroyScratchTarget();
        scratchTarget = new TextureTarget(
            "Sculk distant edge antialiasing",
            mainTarget.width,
            mainTarget.height,
            source.getFormat(),
            null
        );
    }

    private static void ensureHistoryTargets(final RenderTarget mainTarget) {
        GpuTexture color = mainTarget.getColorTexture();
        GpuTexture depth = mainTarget.getDepthTexture();
        if (historyReadTarget != null
            && historyWriteTarget != null
            && historyReadTarget.width == mainTarget.width
            && historyReadTarget.height == mainTarget.height
            && historyReadTarget.getColorTexture().getFormat() == color.getFormat()
            && historyReadTarget.getDepthTexture().getFormat() == depth.getFormat()
            && historyWriteTarget.width == mainTarget.width
            && historyWriteTarget.height == mainTarget.height
            && historyWriteTarget.getColorTexture().getFormat() == color.getFormat()
            && historyWriteTarget.getDepthTexture().getFormat() == depth.getFormat()) {
            return;
        }

        destroyHistoryTargets();
        historyReadTarget = new TextureTarget(
            "Sculk distant edge history read",
            mainTarget.width,
            mainTarget.height,
            color.getFormat(),
            depth.getFormat()
        );
        historyWriteTarget = new TextureTarget(
            "Sculk distant edge history write",
            mainTarget.width,
            mainTarget.height,
            color.getFormat(),
            depth.getFormat()
        );
        historyValid = false;
    }

    private static void copyTexture(
        final CommandEncoder encoder,
        final GpuTexture source,
        final GpuTexture destination,
        final RenderTarget dimensions
    ) {
        encoder.copyTextureToTexture(
            source,
            destination,
            0,
            0,
            0,
            0,
            0,
            dimensions.width,
            dimensions.height
        );
    }

    private static void destroyHistoryTargets() {
        if (historyReadTarget != null) {
            historyReadTarget.destroyBuffers();
            historyReadTarget = null;
        }
        if (historyWriteTarget != null) {
            historyWriteTarget.destroyBuffers();
            historyWriteTarget = null;
        }
        historyValid = false;
    }

    private static boolean temporalJitterReady() {
        Minecraft minecraft = Minecraft.getInstance();
        return !disabled
            && gpuProof != null
            && gpuProof.permitsActive()
            && minecraft.options.getEffectiveRenderDistance() >= MINIMUM_FILTER_RENDER_DISTANCE;
    }

    private static Matrix4f jitteredProjection(
        final Matrix4fc projection,
        final int width,
        final int height
    ) {
        Matrix4f jittered = new Matrix4f(projection);
        if (width <= 0 || height <= 0) {
            return jittered;
        }

        int sample = jitterIndex % JITTER_SAMPLE_COUNT + 1;
        float offsetX = (halton(sample, 2) - 0.5F) * 2.0F / width;
        float offsetY = (halton(sample, 3) - 0.5F) * 2.0F / height;
        jitterIndex = (jitterIndex + 1) % JITTER_SAMPLE_COUNT;
        jittered.m20(jittered.m20() - offsetX);
        jittered.m21(jittered.m21() - offsetY);
        return jittered;
    }

    private static float halton(final int index, final int base) {
        float result = 0.0F;
        float fraction = 1.0F;
        int value = index;
        while (value > 0) {
            fraction /= base;
            result += fraction * (value % base);
            value /= base;
        }
        return result;
    }

    private static Matrix4f updateTemporalState(
        final LevelRenderer renderer,
        final CameraRenderState camera,
        final Matrix4fc projectionMatrix
    ) {
        boolean reset = !previousCameraValid || previousRenderer != renderer;
        double deltaX = camera.pos.x - previousCameraX;
        double deltaY = camera.pos.y - previousCameraY;
        double deltaZ = camera.pos.z - previousCameraZ;
        if (!reset) {
            reset = deltaX * deltaX + deltaY * deltaY + deltaZ * deltaZ > CAMERA_CUT_DISTANCE_SQUARED;
        }

        Matrix4f reprojection = new Matrix4f();
        if (!reset) {
            reprojection
                .set(previousProjection)
                .mul(previousViewRotation)
                .translate((float) deltaX, (float) deltaY, (float) deltaZ)
                .mul(new Matrix4f(camera.viewRotationMatrix).invert())
                .mul(new Matrix4f(projectionMatrix).invert());
        } else {
            historyValid = false;
            if (previousCameraValid) {
                jitterIndex = 0;
            }
        }

        previousRenderer = renderer;
        previousProjection.set(projectionMatrix);
        previousViewRotation.set(camera.viewRotationMatrix);
        previousCameraX = camera.pos.x;
        previousCameraY = camera.pos.y;
        previousCameraZ = camera.pos.z;
        previousCameraValid = true;
        return reprojection;
    }

    private static GpuBuffer temporalBuffer() {
        if (temporalBuffer == null) {
            temporalBuffer = RenderSystem.getDevice().createBuffer(
                () -> "Sculk distant edge temporal data",
                GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST,
                temporalData(new Matrix4f(), false)
            );
        }
        return temporalBuffer;
    }

    private static ByteBuffer temporalData(final Matrix4fc reprojection, final boolean useHistory) {
        ByteBuffer data = ByteBuffer.allocateDirect(TEMPORAL_UNIFORM_SIZE).order(ByteOrder.nativeOrder());
        reprojection.get(0, data);
        data.putFloat(64, useHistory ? 1.0F : 0.0F);
        data.putFloat(68, 0.0F);
        data.putFloat(72, 0.0F);
        data.putFloat(76, 0.0F);
        data.position(0);
        data.limit(TEMPORAL_UNIFORM_SIZE);
        return data;
    }

    private static void destroyTemporalBuffer() {
        if (temporalBuffer != null) {
            temporalBuffer.close();
            temporalBuffer = null;
        }
        previousRenderer = null;
        previousCameraValid = false;
        jitterIndex = 0;
    }

    public static void close() {
        RenderSystem.assertOnRenderThread();
        destroyScratchTarget();
        destroyHistoryTargets();
        destroyTemporalBuffer();
        destroyProofTargets();
        pipeline = null;
    }

    private static void destroyScratchTarget() {
        if (scratchTarget != null) {
            scratchTarget.destroyBuffers();
            scratchTarget = null;
        }
    }

    private static void destroyProofTargets() {
        if (proofInputTarget != null) {
            proofInputTarget.destroyBuffers();
            proofInputTarget = null;
        }
        if (proofShaderTarget != null) {
            proofShaderTarget.destroyBuffers();
            proofShaderTarget = null;
        }
        if (proofReadbackTarget != null) {
            proofReadbackTarget.destroyBuffers();
            proofReadbackTarget = null;
        }
    }
}
