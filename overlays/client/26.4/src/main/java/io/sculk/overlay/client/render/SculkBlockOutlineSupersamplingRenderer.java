package io.sculk.overlay.client.render;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.FilterMode;
import io.sculk.overlay.client.diagnostics.SculkClientDiagnostics;
import io.sculk.overlay.client.runtime.SculkClientRuntimeBootstrap;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.RenderPassLayouts;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector4f;

final class SculkBlockOutlineSupersamplingRenderer {
    private static final float MINIMUM_LINE_WIDTH = 2.0F;
    private static final int MAX_SEGMENTS = 256;
    private static final int SEGMENT_FLOATS = 11;
    private static final int HEADER_VECTORS = 4;
    private static final int UNIFORM_SIZE = (HEADER_VECTORS + MAX_SEGMENTS * 3) * 16;
    private static final float MINIMUM_CLIP_W = 0.01F;
    private static final double EDGE_EPSILON = 0.000001;
    private static final Identifier SCREEN_TRIANGLE_SHADER_ID = Identifier.fromNamespaceAndPath(
        "minecraft",
        "core/screentriangle"
    );
    private static final Identifier PIPELINE_ID = Identifier.fromNamespaceAndPath(
        "sculk",
        "pipeline/block_outline_vector"
    );
    private static final Identifier SHADER_ID = Identifier.fromNamespaceAndPath(
        "minecraft",
        "core/block_outline_vector"
    );
    private static final BindGroupLayout OUTLINE_DATA = BindGroupLayout.builder()
        .withUniform("OutlineData", UniformType.UNIFORM_BUFFER)
        .build();
    private static final BindGroupLayout DEPTH_SAMPLER = BindGroupLayout.builder()
        .withUniform("DepthSampler", UniformType.COMBINED_IMAGE_SAMPLER)
        .build();
    private static final List<float[]> CAPTURED_OUTLINES = new ArrayList<>();

    private static Matrix4f viewProjection;
    private static Matrix4f viewRotation;
    private static RenderPipeline pipeline;
    private static GpuBuffer outlineBuffer;
    private static int frameWidth;
    private static int frameHeight;
    private static int nativeFrameWidth;
    private static int nativeFrameHeight;
    private static float depthUvOffsetX;
    private static float depthUvOffsetY;
    private static boolean zZeroToOne;
    private static boolean disabled;

    private SculkBlockOutlineSupersamplingRenderer() {
    }

    static void beginFrame(
        final Matrix4fc projectionMatrix,
        final Matrix4fc depthProjectionMatrix,
        final Matrix4fc viewRotationMatrix,
        final int width,
        final int height,
        final int nativeWidth,
        final int nativeHeight
    ) {
        CAPTURED_OUTLINES.clear();
        viewProjection = null;
        viewRotation = null;
        if (disabled) {
            return;
        }
        RenderSystem.assertOnRenderThread();
        try {
            zZeroToOne = RenderSystem.getDevice().getDeviceInfo().isZZeroToOne();
            RenderSystem.getCompiledPipeline(pipeline(), RenderPassLayouts.COLOR_ONLY.subpass(0));
            Matrix4f screenProjection = new Matrix4f(projectionMatrix);
            float[] depthUvOffset = projectionUvOffset(
                screenProjection,
                new Matrix4f(depthProjectionMatrix)
            );
            viewRotation = new Matrix4f(viewRotationMatrix);
            viewProjection = screenProjection.mul(viewRotation);
            frameWidth = width;
            frameHeight = height;
            nativeFrameWidth = nativeWidth;
            nativeFrameHeight = nativeHeight;
            depthUvOffsetX = depthUvOffset[0];
            depthUvOffsetY = depthUvOffset[1];
        } catch (RuntimeException exception) {
            disableAfterFailure(exception);
        }
    }

    static boolean capture(
        final PoseStack pose,
        final VoxelShape shape,
        final int color,
        final float lineWidth
    ) {
        if (viewProjection == null
            || viewRotation == null
            || frameWidth <= 0
            || frameHeight <= 0
            || nativeFrameWidth <= 0
            || nativeFrameHeight <= 0
            || lineWidth <= 0.0F) {
            return false;
        }

        try {
            Matrix4fc blockPose = pose.last().pose();
            Matrix4f transform = new Matrix4f(viewProjection).mul(blockPose);
            Vector4f camera = new Matrix4f(viewRotation)
                .mul(blockPose)
                .invert()
                .transform(new Vector4f(0.0F, 0.0F, 0.0F, 1.0F));
            float effectiveLineWidth = Math.max(lineWidth, MINIMUM_LINE_WIDTH);
            float[] segments = new float[MAX_SEGMENTS * SEGMENT_FLOATS];
            List<double[]> shapeEdges = new ArrayList<>();
            shape.forAllEdges((x0, y0, z0, x1, y1, z1) -> {
                if (shapeEdges.size() < MAX_SEGMENTS) {
                    shapeEdges.add(new double[] {x0, y0, z0, x1, y1, z1});
                }
            });
            double[] bounds = edgeBounds(shapeEdges);
            int count = 0;
            for (double[] edge : shapeEdges) {
                if (!isCameraFacingEdge(edge, bounds, camera)) {
                    continue;
                }
                float[] projected = projectSegment(
                    transform,
                    edge[0], edge[1], edge[2], edge[3], edge[4], edge[5]
                );
                if (projected == null || !intersectsFrame(projected, effectiveLineWidth)) {
                    continue;
                }
                int offset = count * SEGMENT_FLOATS;
                System.arraycopy(projected, 0, segments, offset, projected.length);
                segments[offset + 6] = effectiveLineWidth;
                segments[offset + 7] = ((color >>> 16) & 0xFF) / 255.0F;
                segments[offset + 8] = ((color >>> 8) & 0xFF) / 255.0F;
                segments[offset + 9] = (color & 0xFF) / 255.0F;
                segments[offset + 10] = ((color >>> 24) & 0xFF) / 255.0F;
                count++;
            }
            if (count == 0) {
                return false;
            }
            CAPTURED_OUTLINES.add(Arrays.copyOf(segments, count * SEGMENT_FLOATS));
            return true;
        } catch (RuntimeException exception) {
            return false;
        }
    }

    static void render(final RenderTarget nativeTarget, final RenderTarget depthTarget) {
        if (CAPTURED_OUTLINES.isEmpty()) {
            return;
        }
        RenderSystem.assertOnRenderThread();
        try {
            if (nativeTarget.width != nativeFrameWidth
                || nativeTarget.height != nativeFrameHeight
                || depthTarget.width != frameWidth
                || depthTarget.height != frameHeight) {
                throw new IllegalStateException("Block outline vector targets changed before rendering");
            }
            CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
            for (float[] outline : CAPTURED_OUTLINES) {
                int[] rectangle = outlineRectangle(outline);
                if (rectangle == null) {
                    continue;
                }
                encoder.writeToBuffer(outlineBuffer().slice(), outlineData(rectangle, outline));
                try (RenderPass pass = encoder.createRenderPass(
                    () -> "Sculk analytic block outline",
                    RenderPassLayouts.COLOR_ONLY,
                    nativeTarget.getColorTextureView(),
                    Optional.empty()
                )) {
                    pass.setPipeline(RenderSystem.getCompiledPipeline(pipeline(), pass.activeSubpass()));
                    RenderSystem.bindDefaultUniforms(pass);
                    pass.setUniform("OutlineData", outlineBuffer);
                    pass.setUniform(
                        "DepthSampler",
                        depthTarget.getDepthTextureView(),
                        RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST)
                    );
                    pass.draw(3, 1, 0, 0);
                }
            }
            encoder.submit();
        } catch (RuntimeException exception) {
            disableAfterFailure(exception);
        }
    }

    static void endFrame() {
        CAPTURED_OUTLINES.clear();
        viewProjection = null;
        viewRotation = null;
        frameWidth = 0;
        frameHeight = 0;
        nativeFrameWidth = 0;
        nativeFrameHeight = 0;
        depthUvOffsetX = 0.0F;
        depthUvOffsetY = 0.0F;
    }

    private static double[] edgeBounds(final List<double[]> edges) {
        double[] bounds = {
            Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY,
            Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY
        };
        for (double[] edge : edges) {
            for (int point = 0; point < 2; point++) {
                int offset = point * 3;
                for (int axis = 0; axis < 3; axis++) {
                    bounds[axis] = Math.min(bounds[axis], edge[offset + axis]);
                    bounds[axis + 3] = Math.max(bounds[axis + 3], edge[offset + axis]);
                }
            }
        }
        return bounds;
    }

    private static boolean isCameraFacingEdge(
        final double[] edge,
        final double[] bounds,
        final Vector4f camera
    ) {
        if (bounds[0] == Double.POSITIVE_INFINITY) {
            return false;
        }
        float inverseW = camera.w() == 0.0F ? 1.0F : 1.0F / camera.w();
        double[] cameraPosition = {
            camera.x() * inverseW,
            camera.y() * inverseW,
            camera.z() * inverseW
        };
        boolean outerBoundary = false;
        for (int axis = 0; axis < 3; axis++) {
            if (Math.abs(edge[axis] - edge[axis + 3]) > EDGE_EPSILON) {
                continue;
            }
            double coordinate = edge[axis];
            boolean minimumBoundary = Math.abs(coordinate - bounds[axis]) <= EDGE_EPSILON;
            boolean maximumBoundary = Math.abs(coordinate - bounds[axis + 3]) <= EDGE_EPSILON;
            outerBoundary |= minimumBoundary || maximumBoundary;
            if ((minimumBoundary && cameraPosition[axis] < bounds[axis] - EDGE_EPSILON)
                || (maximumBoundary && cameraPosition[axis] > bounds[axis + 3] + EDGE_EPSILON)) {
                return true;
            }
        }
        return !outerBoundary;
    }

    static void close() {
        disabled = false;
        endFrame();
        releaseResources();
    }

    private static void disableAfterFailure(final RuntimeException exception) {
        disabled = true;
        endFrame();
        releaseResources();
        SculkClientDiagnostics.errorRateLimited(
            "BLOCK_OUTLINE_VECTOR_RENDER_FAILED",
            "block-outline-vector",
            SculkClientRuntimeBootstrap.context().minecraftVersion(),
            "client",
            "render",
            "Analytic selected-block outline was disabled; vanilla outline rendering remains available",
            exception
        );
    }

    private static void releaseResources() {
        if (outlineBuffer != null) {
            outlineBuffer.close();
            outlineBuffer = null;
        }
        pipeline = null;
    }

    private static float[] projectSegment(
        final Matrix4f transform,
        final double x0,
        final double y0,
        final double z0,
        final double x1,
        final double y1,
        final double z1
    ) {
        Vector4f start = transform.transform(new Vector4f((float) x0, (float) y0, (float) z0, 1.0F));
        Vector4f end = transform.transform(new Vector4f((float) x1, (float) y1, (float) z1, 1.0F));
        if (start.w() <= MINIMUM_CLIP_W && end.w() <= MINIMUM_CLIP_W) {
            return null;
        }
        if (start.w() <= MINIMUM_CLIP_W) {
            start = clipToMinimumW(start, end);
        } else if (end.w() <= MINIMUM_CLIP_W) {
            end = clipToMinimumW(end, start);
        }

        float[] result = {
            (start.x() / start.w() * 0.5F + 0.5F) * nativeFrameWidth,
            (start.y() / start.w() * 0.5F + 0.5F) * nativeFrameHeight,
            rawDepth(start.z() / start.w()),
            (end.x() / end.w() * 0.5F + 0.5F) * nativeFrameWidth,
            (end.y() / end.w() * 0.5F + 0.5F) * nativeFrameHeight,
            rawDepth(end.z() / end.w())
        };
        for (float value : result) {
            if (!Float.isFinite(value)) {
                return null;
            }
        }
        return result;
    }

    private static float[] projectionUvOffset(
        final Matrix4f screenProjection,
        final Matrix4f depthProjection
    ) {
        float offsetX = (screenProjection.m20() - depthProjection.m20()) * 0.5F;
        float offsetY = (screenProjection.m21() - depthProjection.m21()) * 0.5F;
        if (!Float.isFinite(offsetX) || !Float.isFinite(offsetY)) {
            throw new IllegalStateException("Block outline projection produced a non-finite depth offset");
        }
        return new float[] {offsetX, offsetY};
    }

    private static Vector4f clipToMinimumW(final Vector4f behind, final Vector4f visible) {
        float amount = (MINIMUM_CLIP_W - behind.w()) / (visible.w() - behind.w());
        return new Vector4f(
            behind.x() + (visible.x() - behind.x()) * amount,
            behind.y() + (visible.y() - behind.y()) * amount,
            behind.z() + (visible.z() - behind.z()) * amount,
            MINIMUM_CLIP_W
        );
    }

    private static float rawDepth(final float normalizedDepth) {
        return zZeroToOne ? normalizedDepth : normalizedDepth * 0.5F + 0.5F;
    }

    private static boolean intersectsFrame(final float[] segment, final float width) {
        float margin = width * 0.5F + 2.0F;
        return Math.max(segment[0], segment[3]) + margin >= 0.0F
            && Math.min(segment[0], segment[3]) - margin <= nativeFrameWidth
            && Math.max(segment[1], segment[4]) + margin >= 0.0F
            && Math.min(segment[1], segment[4]) - margin <= nativeFrameHeight;
    }

    private static int[] outlineRectangle(final float[] outline) {
        float minimumX = Float.POSITIVE_INFINITY;
        float minimumY = Float.POSITIVE_INFINITY;
        float maximumX = Float.NEGATIVE_INFINITY;
        float maximumY = Float.NEGATIVE_INFINITY;
        for (int offset = 0; offset < outline.length; offset += SEGMENT_FLOATS) {
            float margin = outline[offset + 6] * 0.5F + 2.0F;
            minimumX = Math.min(minimumX, Math.min(outline[offset], outline[offset + 3]) - margin);
            minimumY = Math.min(minimumY, Math.min(outline[offset + 1], outline[offset + 4]) - margin);
            maximumX = Math.max(maximumX, Math.max(outline[offset], outline[offset + 3]) + margin);
            maximumY = Math.max(maximumY, Math.max(outline[offset + 1], outline[offset + 4]) + margin);
        }
        int x0 = Math.max(0, (int) Math.floor(minimumX));
        int y0 = Math.max(0, (int) Math.floor(minimumY));
        int x1 = Math.min(nativeFrameWidth, (int) Math.ceil(maximumX));
        int y1 = Math.min(nativeFrameHeight, (int) Math.ceil(maximumY));
        return x1 > x0 && y1 > y0 ? new int[] {x0, y0, x1 - x0, y1 - y0} : null;
    }

    private static GpuBuffer outlineBuffer() {
        if (outlineBuffer == null) {
            outlineBuffer = RenderSystem.getDevice().createBuffer(
                () -> "Sculk analytic block outline data",
                GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST,
                ByteBuffer.allocateDirect(UNIFORM_SIZE).order(ByteOrder.nativeOrder())
            );
        }
        return outlineBuffer;
    }

    private static ByteBuffer outlineData(final int[] rectangle, final float[] outline) {
        ByteBuffer data = ByteBuffer.allocateDirect(UNIFORM_SIZE).order(ByteOrder.nativeOrder());
        data.putFloat(nativeFrameWidth).putFloat(nativeFrameHeight).putFloat(frameWidth).putFloat(frameHeight);
        data.putFloat(rectangle[0]).putFloat(rectangle[1]).putFloat(rectangle[2]).putFloat(rectangle[3]);
        int segmentCount = outline.length / SEGMENT_FLOATS;
        data.putFloat(segmentCount)
            .putFloat(0.0F)
            .putFloat(0.0F)
            .putFloat(0.0F);
        data.putFloat(depthUvOffsetX).putFloat(depthUvOffsetY).putFloat(0.0F).putFloat(0.0F);
        for (int segment = 0; segment < MAX_SEGMENTS; segment++) {
            int offset = segment * SEGMENT_FLOATS;
            if (segment < segmentCount) {
                data.putFloat(outline[offset]);
                data.putFloat(outline[offset + 1]);
                data.putFloat(outline[offset + 2]);
                data.putFloat(outline[offset + 6]);
            } else {
                putZeroVector(data);
            }
        }
        for (int segment = 0; segment < MAX_SEGMENTS; segment++) {
            int offset = segment * SEGMENT_FLOATS;
            if (segment < segmentCount) {
                data.putFloat(outline[offset + 3]);
                data.putFloat(outline[offset + 4]);
                data.putFloat(outline[offset + 5]);
                data.putFloat(0.0F);
            } else {
                putZeroVector(data);
            }
        }
        for (int segment = 0; segment < MAX_SEGMENTS; segment++) {
            int offset = segment * SEGMENT_FLOATS;
            if (segment < segmentCount) {
                data.putFloat(outline[offset + 7]);
                data.putFloat(outline[offset + 8]);
                data.putFloat(outline[offset + 9]);
                data.putFloat(outline[offset + 10]);
            } else {
                putZeroVector(data);
            }
        }
        data.flip();
        return data;
    }

    private static void putZeroVector(final ByteBuffer data) {
        data.putFloat(0.0F).putFloat(0.0F).putFloat(0.0F).putFloat(0.0F);
    }

    private static RenderPipeline pipeline() {
        if (pipeline == null) {
            RenderPipeline.Builder builder = RenderPipeline.builder()
                .withLocation(PIPELINE_ID)
                .withVertexShader(SCREEN_TRIANGLE_SHADER_ID)
                .withFragmentShader(SHADER_ID)
                .withShaderDefine("SCULK_REVERSE_DEPTH")
                .withBindGroupLayout(BindGroupLayouts.PROJECTION)
                .withBindGroupLayout(OUTLINE_DATA)
                .withBindGroupLayout(DEPTH_SAMPLER)
                .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT_PREMULTIPLIED_ALPHA))
                .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
                .withCull(false);
            if (zZeroToOne) {
                builder.withShaderDefine("SCULK_Z_ZERO_TO_ONE");
            }
            pipeline = builder.build();
        }
        return pipeline;
    }
}
