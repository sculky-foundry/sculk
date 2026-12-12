package io.sculk.patcher.overlay;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeComponent;
import io.sculk.patcher.adapter.ExactMinecraftAdapter;
import io.sculk.patcher.adapter.OverlayABI;
import io.sculk.patcher.adapter.RenderCapabilities;
import io.sculk.patcher.adapter.RendererAPI;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

final class MinecraftOverlayStubCatalog {
    void write(final Path root, final ExactMinecraftAdapter adapter) {
        this.write(
            root,
            adapter.identity().component(),
            adapter.render(),
            adapter.overlayAbi()
        );
    }

    void write(
        final Path root,
        final RuntimeComponent component,
        final RenderCapabilities render,
        final OverlayABI overlayAbi
    ) {
        switch (component) {
            case CLIENT_FRONTEND -> this.writeClientStubs(root, render, overlayAbi);
            case INTEGRATED_LOGICAL_SERVER, DEDICATED_LOGICAL_SERVER -> {
                if (render.rendererApi() != RendererAPI.NONE || !overlayAbi.isNone()) {
                    throw new PatcherException(
                        "Logical-server overlay stubs reject client render and overlay ABI facts"
                    );
                }
                this.writeLogicalServerStubs(root);
            }
        }
    }

    private void writeClientStubs(
        final Path root,
        final RenderCapabilities render,
        final OverlayABI overlayAbi
    ) {
        String renderPipelinePackage = switch (render.rendererApi()) {
            case BLAZE3D_PIPELINE -> "com.mojang.blaze3d.pipeline";
            case RENDERPEARL, RENDERPEARL_MINECRAFT_PIPELINE -> "com.mojang.renderpearl.api.pipeline";
            case NONE, UNKNOWN -> throw new PatcherException(
                "Client overlay stubs require an exact known renderer API, found "
                    + render.rendererApi().id()
            );
        };
        if (overlayAbi.isNone()) {
            throw new PatcherException("Client overlay stubs require explicit overlay ABI facts");
        }
        String renderPipelinePath = renderPipelinePackage.replace('.', '/');
        boolean minecraftPipeline = render.rendererApi() == RendererAPI.RENDERPEARL_MINECRAFT_PIPELINE;
        String pipelinePackage = minecraftPipeline ? "com.mojang.blaze3d.pipeline" : renderPipelinePackage;
        String polygonModePackage = switch (render.rendererApi()) {
            case BLAZE3D_PIPELINE -> "com.mojang.blaze3d.platform";
            case RENDERPEARL, RENDERPEARL_MINECRAFT_PIPELINE -> renderPipelinePackage;
            case NONE, UNKNOWN -> throw new IllegalStateException("Renderer API already validated");
        };
        String vertexFormatPackage = switch (render.rendererApi()) {
            case BLAZE3D_PIPELINE -> "com.mojang.blaze3d.vertex";
            case RENDERPEARL -> "com.mojang.renderpearl.api.vertex";
            case RENDERPEARL_MINECRAFT_PIPELINE -> "com.mojang.blaze3d.vertex";
            case NONE, UNKNOWN -> throw new IllegalStateException("Renderer API already validated");
        };
        String primitiveTopologyPackage = switch (render.rendererApi()) {
            case BLAZE3D_PIPELINE -> "com.mojang.blaze3d";
            case RENDERPEARL, RENDERPEARL_MINECRAFT_PIPELINE -> renderPipelinePackage;
            case NONE, UNKNOWN -> throw new IllegalStateException("Renderer API already validated");
        };
        write(root, "com/mojang/serialization/Codec.java", """
            package com.mojang.serialization;
            public interface Codec<T> {
                static Codec<Double> doubleRange(double minimum, double maximum) {
                    return new Codec<>() { };
                }
            }
            """);
        write(root, "net/minecraft/server/packs/VanillaPackResourcesBuilder.java", """
            package net.minecraft.server.packs;

            public class VanillaPackResourcesBuilder {
                public VanillaPackResourcesBuilder exposeNamespace(String... namespaces) { return this; }
            }
            """);
        write(root, "net/minecraft/network/chat/FontDescription.java", """
            package net.minecraft.network.chat;
            import net.minecraft.resources.Identifier;
            public interface FontDescription {
                record Resource(Identifier id) implements FontDescription { }
            }
            """);
        write(root, "net/minecraft/network/chat/Style.java", """
            package net.minecraft.network.chat;
            public final class Style {
                public static final Style EMPTY = new Style();
                public Style withFont(FontDescription font) { return this; }
                public Style withUnderlined(Boolean underlined) { return this; }
            }
            """);
        write(root, "net/minecraft/network/chat/Component.java", """
            package net.minecraft.network.chat;
            import net.minecraft.util.FormattedCharSequence;
            import java.util.List;
            public interface Component extends FormattedText {
                static MutableComponent empty() { return new MutableComponent(); }
                static MutableComponent literal(String value) { return new MutableComponent(); }
                static MutableComponent translatable(String key) { return new MutableComponent(); }
                static MutableComponent translatable(String key, Object... arguments) { return new MutableComponent(); }
                MutableComponent copy();
                default List<Component> toFlatList() { return List.of(); }
                default FormattedCharSequence getVisualOrderText() { return null; }
            }
            """);
        write(root, "net/minecraft/ChatFormatting.java", """
            package net.minecraft;
            public enum ChatFormatting { BOLD, UNDERLINE }
            """);
        write(root, "net/minecraft/network/chat/FormattedText.java", """
            package net.minecraft.network.chat;
            import java.util.Optional;
            public interface FormattedText {
                %s
            }
            """.formatted(minecraftPipeline ? """
                interface StyledContentConsumer<T> {
                    Optional<T> accept(Style style, String text);
                }
                default <T> Optional<T> visitUnbounded(StyledContentConsumer<T> consumer, Style style) {
                    return Optional.empty();
                }
                """ : ""));
        write(root, "net/minecraft/util/FormattedCharSequence.java", """
            package net.minecraft.util;
            public interface FormattedCharSequence {
                boolean accept(FormattedCharSink sink);
            }
            """);
        write(root, "net/minecraft/util/FormattedCharSink.java", """
            package net.minecraft.util;
            import net.minecraft.network.chat.Style;
            public interface FormattedCharSink {
                boolean accept(int index, Style style, int codePoint);
            }
            """);
        write(root, "net/minecraft/network/chat/MutableComponent.java", """
            package net.minecraft.network.chat;
            import java.util.function.UnaryOperator;
            public final class MutableComponent implements Component {
                public MutableComponent copy() { return this; }
                public MutableComponent append(String value) { return this; }
                public MutableComponent append(Component value) { return this; }
                public MutableComponent setStyle(Style style) { return this; }
                public MutableComponent withColor(int color) { return this; }
                public MutableComponent withStyle(UnaryOperator<Style> operator) { return this; }
            }
            """);
        write(root, "net/minecraft/client/OptionInstance.java", """
            package net.minecraft.client;
            import com.mojang.serialization.Codec;
            import java.util.Optional;
            import net.minecraft.client.gui.components.Tooltip;
            import net.minecraft.network.chat.Component;
            public final class OptionInstance<T> {
                private T value;
                public interface ValueUpdateListener<T> {
                    void valueChanged(T value);
                }
                public interface TooltipSupplier<T> {
                    Tooltip apply(T value);
                }
                public interface CaptionBasedToString<T> {
                    Component toString(Component caption, T value);
                }
                public interface ValueSet<T> {
                    Optional<T> validateValue(T value);
                    Codec<T> codec();
                }
                public interface SliderableValueSet<T> extends ValueSet<T> {
                    double toSliderValue(T value);
                    T fromSliderValue(double value);
                }
                public static final class IntRange implements SliderableValueSet<Integer> {
                    private final int minInclusive;
                    private final int maxInclusive;
                    public IntRange(int minInclusive, int maxInclusive) {
                        this.minInclusive = minInclusive;
                        this.maxInclusive = maxInclusive;
                    }
                    public Optional<Integer> validateValue(Integer value) {
                        return value >= minInclusive && value <= maxInclusive
                            ? Optional.of(value)
                            : Optional.empty();
                    }
                    public Codec<Integer> codec() { return null; }
                    public double toSliderValue(Integer value) {
                        return (double) (value - minInclusive) / (maxInclusive - minInclusive);
                    }
                    public Integer fromSliderValue(double value) {
                        return minInclusive + (int) Math.round(value * (maxInclusive - minInclusive));
                    }
                }
                public OptionInstance(
                    String caption,
                    TooltipSupplier<T> tooltip,
                    CaptionBasedToString<T> formatter,
                    ValueSet<T> values,
                    T initialValue,
                    ValueUpdateListener<? super T> listener
                ) {
                    this.value = initialValue;
                }
                private OptionInstance() {
                }
                public static OptionInstance<Boolean> createBoolean(
                    String caption,
                    boolean initialValue,
                    ValueUpdateListener<? super Boolean> listener
                ) {
                    OptionInstance<Boolean> option = new OptionInstance<>();
                    option.value = initialValue;
                    return option;
                }
                public static OptionInstance<Boolean> createBoolean(
                    String caption,
                    TooltipSupplier<Boolean> tooltip,
                    CaptionBasedToString<Boolean> formatter,
                    boolean initialValue,
                    ValueUpdateListener<? super Boolean> listener
                ) {
                    OptionInstance<Boolean> option = new OptionInstance<>();
                    option.value = initialValue;
                    return option;
                }
                public static <T> TooltipSupplier<T> noTooltip() { return value -> null; }
                public static <T> TooltipSupplier<T> cachedConstantTooltip(Component text) {
                    Tooltip tooltip = Tooltip.create(text);
                    return value -> tooltip;
                }
                public T get() { return value; }
                public void set(T value) { this.value = value; }
            }
            """.replace("ValueUpdateListener<? super", overlayAbi.meshQueue()
                == OverlayABI.MeshQueue.COMPILE_TASK_DYNAMIC_QUEUE
                    ? "java.util.function.Consumer<? super"
                    : "ValueUpdateListener<? super"));
        write(root, "net/minecraft/client/Options.java", """
            package net.minecraft.client;
            import net.minecraft.network.chat.Component;
            public final class Options {
                public static Component genericValueLabel(Component caption, int value) { return caption; }
                public static Component genericValueLabel(Component caption, Component value) { return caption; }
                public int getEffectiveRenderDistance() { return 0; }
            }
            """);
        write(root, "net/minecraft/client/gui/ActiveTextCollector.java", """
            package net.minecraft.client.gui;
            import net.minecraft.network.chat.Component;
            public interface ActiveTextCollector {
                public static final class Parameters { }
                default void accept(
                    TextAlignment alignment,
                    int x,
                    int y,
                    Parameters parameters,
                    Component component
                ) { }
                default void accept(
                    TextAlignment alignment,
                    int x,
                    int y,
                    Component component
                ) { }
            }
            """);
        write(root, "net/minecraft/client/gui/TextAlignment.java", """
            package net.minecraft.client.gui;
            public enum TextAlignment { LEFT, CENTER, RIGHT }
            """);
        write(root, "net/minecraft/client/gui/components/tabs/Tab.java", """
            package net.minecraft.client.gui.components.tabs;
            import net.minecraft.network.chat.Component;
            public interface Tab {
                Component getTabTitle();
            }
            """);
        write(root, "net/minecraft/client/gui/GuiGraphicsExtractor.java", """
            package net.minecraft.client.gui;
            import %s.RenderPipeline;
            import net.minecraft.client.gui.components.AbstractWidget;
            import net.minecraft.network.chat.Component;
            import net.minecraft.resources.Identifier;
            import net.minecraft.world.item.ItemStack;
            public final class GuiGraphicsExtractor {
                public enum HoveredTextEffects { NONE }
                public int guiWidth() { return 0; }
                public int guiHeight() { return 0; }
                public void fill(int x1, int y1, int x2, int y2, int color) { }
                public void blit(
                    RenderPipeline pipeline,
                    Identifier texture,
                    int x,
                    int y,
                    float u,
                    float v,
                    int width,
                    int height,
                    int sourceWidth,
                    int sourceHeight,
                    int textureWidth,
                    int textureHeight,
                    int color
                ) { }
                public void blitSprite(
                    RenderPipeline pipeline,
                    Identifier texture,
                    int x,
                    int y,
                    int width,
                    int height,
                    int color
                ) { }
                public ActiveTextCollector textRendererForWidget(AbstractWidget widget, HoveredTextEffects effects) {
                    return null;
                }
                public void text(Font font, Component text, int x, int y, int color) { }
                public void text(Font font, Component text, int x, int y, int color, boolean dropShadow) { }
                public void text(Font font, String text, int x, int y, int color) { }
                public void textWithBackdrop(Font font, Component text, int x, int y, int width, int color) { }
                public void setTooltipForNextFrame(Font font, Component text, int x, int y) { }
                public void centeredText(Font font, Component text, int x, int y, int color) { }
            }
            """.formatted(pipelinePackage));
        write(root, pipelinePackage.replace('.', '/') + "/RenderPipeline.java", """
            package %s;
            import %s.*;
            import java.util.List;
            import java.util.Optional;
            import net.minecraft.client.renderer.ShaderDefines;
            import net.minecraft.resources.Identifier;
            public final class RenderPipeline {
                public static final class Snippet { }
                public static final class Builder {
                    public Builder withLocation(Identifier location) { return this; }
                    public Builder withFragmentShader(Identifier shader) { return this; }
                    public Builder withVertexShader(Identifier shader) { return this; }
                    public Builder withShaderDefine(String name) { return this; }
                    public Builder withBindGroupLayout(BindGroupLayout layout) { return this; }
                    public Builder withPolygonMode(%s.PolygonMode mode) { return this; }
                    public Builder withCull(boolean cull) { return this; }
                    public Builder withColorTargetState(int index, ColorTargetState state) { return this; }
                    public Builder withColorTargetState(ColorTargetState state) { return this; }
                    public Builder withDepthStencilState(Optional<DepthStencilState> state) { return this; }
                    public Builder withVertexBinding(int index, %s.VertexFormat format) { return this; }
                    public Builder withPrimitiveTopology(%s.PrimitiveTopology topology) { return this; }
                    public RenderPipeline build() { return new RenderPipeline(); }
                }
                public static Builder builder(Snippet... snippets) { return new Builder(); }
                public Identifier getVertexShader() { return new Identifier(); }
                public Identifier getFragmentShader() { return new Identifier(); }
                public ShaderDefines getShaderDefines() { return ShaderDefines.EMPTY; }
                public List<BindGroupLayout> getBindGroupLayouts() { return List.of(); }
                public ColorTargetState[] getColorTargetStates() { return new ColorTargetState[0]; }
                public DepthStencilState getDepthStencilState() { return new DepthStencilState(); }
                public %s.PolygonMode getPolygonMode() { return new %s.PolygonMode(); }
                public boolean isCull() { return false; }
                public %s.VertexFormat[] getVertexFormatBindings() { return new %s.VertexFormat[0]; }
                public %s.PrimitiveTopology getPrimitiveTopology() { return new %s.PrimitiveTopology(); }
            }
            """.formatted(
                pipelinePackage,
                renderPipelinePackage,
                polygonModePackage,
                vertexFormatPackage,
                primitiveTopologyPackage,
                polygonModePackage,
                polygonModePackage,
                vertexFormatPackage,
                vertexFormatPackage,
                primitiveTopologyPackage,
                primitiveTopologyPackage
            ));
        write(root, renderPipelinePath + "/BindGroupLayout.java", """
            package %s;
            public final class BindGroupLayout {
                public static final class Builder {
                    public Builder withSampler(String name) { return this; }
                    public BindGroupLayout build() { return new BindGroupLayout(); }
                }
                public static Builder builder() { return new Builder(); }
            }
            """.formatted(renderPipelinePackage));
        write(root, renderPipelinePath + "/ColorTargetState.java", """
            package %s;
            public final class ColorTargetState {
                public static final ColorTargetState DEFAULT = new ColorTargetState();
                public ColorTargetState() { }
                public ColorTargetState(BlendFunction blendFunction) { }
            }
            """.formatted(renderPipelinePackage));
        write(root, renderPipelinePath + "/BlendFunction.java", """
            package %s;
            public final class BlendFunction {
                public static final BlendFunction TRANSLUCENT_PREMULTIPLIED_ALPHA = new BlendFunction();
            }
            """.formatted(renderPipelinePackage));
        write(root, renderPipelinePath + "/DepthStencilState.java", """
            package %s;
            public final class DepthStencilState { }
            """.formatted(renderPipelinePackage));
        write(root, polygonModePackage.replace('.', '/') + "/PolygonMode.java", """
            package %s;
            public final class PolygonMode { }
            """.formatted(polygonModePackage));
        write(root, vertexFormatPackage.replace('.', '/') + "/VertexFormat.java", """
            package %s;
            public final class VertexFormat { }
            """.formatted(vertexFormatPackage));
        write(root, primitiveTopologyPackage.replace('.', '/') + "/PrimitiveTopology.java", """
            package %s;
            public final class PrimitiveTopology {
                public static final PrimitiveTopology TRIANGLES = new PrimitiveTopology();
            }
            """.formatted(primitiveTopologyPackage));
        write(root, "com/mojang/renderpearl/api/GpuFormat.java", """
            package com.mojang.renderpearl.api;
            public final class GpuFormat {
                public static final GpuFormat RGBA8_UNORM = new GpuFormat();
            }
            """);
        write(root, "com/mojang/renderpearl/api/buffers/GpuBufferSlice.java", """
            package com.mojang.renderpearl.api.buffers;
            public final class GpuBufferSlice { }
            """);
        write(root, "com/mojang/renderpearl/api/textures/FilterMode.java", """
            package com.mojang.renderpearl.api.textures;
            public enum FilterMode { NEAREST, LINEAR }
            """);
        write(root, "com/mojang/renderpearl/api/textures/GpuSampler.java", """
            package com.mojang.renderpearl.api.textures;
            public class GpuSampler { }
            """);
        write(root, "com/mojang/renderpearl/api/textures/GpuTextureView.java", """
            package com.mojang.renderpearl.api.textures;
            public class GpuTextureView { }
            """);
        write(root, "com/mojang/renderpearl/api/textures/GpuTexture.java", """
            package com.mojang.renderpearl.api.textures;
            import com.mojang.renderpearl.api.GpuFormat;
            public class GpuTexture {
                public GpuFormat getFormat() { return null; }
            }
            """);
        write(root, "com/mojang/renderpearl/api/pipeline/CompiledRenderPipeline.java", """
            package com.mojang.renderpearl.api.pipeline;
            public interface CompiledRenderPipeline { }
            """);
        if (minecraftPipeline) {
            write(root, "com/mojang/renderpearl/api/pipeline/RenderPassLayout.java", """
                package com.mojang.renderpearl.api.pipeline;
                public final class RenderPassLayout {
                    public Subpass subpass(int index) { return null; }
                    public static final class Subpass { }
                }
                """);
            write(root, "net/minecraft/client/renderer/RenderPassLayouts.java", """
                package net.minecraft.client.renderer;
                import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
                public final class RenderPassLayouts {
                    public static final RenderPassLayout COLOR_ONLY = new RenderPassLayout();
                }
                """);
        }
        String subpassParameter = minecraftPipeline
            ? ", com.mojang.renderpearl.api.pipeline.RenderPassLayout.Subpass subpass" : "";
        write(root, "com/mojang/renderpearl/api/device/DeviceInfo.java", """
            package com.mojang.renderpearl.api.device;
            public final class DeviceInfo {
                public boolean isZZeroToOne() { return false; }
            }
            """);
        write(root, "com/mojang/renderpearl/api/device/GpuDevice.java", """
            package com.mojang.renderpearl.api.device;
            import com.mojang.renderpearl.api.commands.CommandEncoder;
            public final class GpuDevice {
                public CommandEncoder createCommandEncoder() { return null; }
                public DeviceInfo getDeviceInfo() { return null; }
            }
            """);
        write(root, "com/mojang/renderpearl/api/commands/RenderPass.java", """
            package com.mojang.renderpearl.api.commands;
            import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
            import com.mojang.renderpearl.api.textures.GpuSampler;
            import com.mojang.renderpearl.api.textures.GpuTextureView;
            public final class RenderPass implements AutoCloseable {
                public void setPipeline(CompiledRenderPipeline pipeline) { }
                public void setUniform(String name, GpuTextureView texture, GpuSampler sampler) { }
                public void draw(int vertexCount, int instanceCount, int firstVertex, int firstInstance) { }
                public void close() { }
            }
            """);
        write(root, "com/mojang/renderpearl/api/commands/CommandEncoder.java", """
            package com.mojang.renderpearl.api.commands;
            import com.mojang.renderpearl.api.textures.GpuTexture;
            import com.mojang.renderpearl.api.textures.GpuTextureView;
            import java.util.Optional;
            import java.util.function.Supplier;
            import org.joml.Vector4fc;
            public final class CommandEncoder {
                public RenderPass createRenderPass(
                    Supplier<String> label,
                    GpuTextureView colorTexture,
                    Optional<Vector4fc> clearColor
                ) { return null; }
                public void clearColorAndDepthTextures(GpuTexture color, Vector4fc clearColor, GpuTexture depth, double clearDepth) { }
                public void copyTextureToTexture(
                    GpuTexture source,
                    GpuTexture destination,
                    int sourceMip,
                    int sourceX,
                    int sourceY,
                    int destinationMip,
                    int destinationX,
                    int width,
                    int height
                ) { }
                public void submit() { }
            }
            """);
        write(root, "com/mojang/blaze3d/systems/SamplerCache.java", """
            package com.mojang.blaze3d.systems;
            import com.mojang.renderpearl.api.textures.FilterMode;
            import com.mojang.renderpearl.api.textures.GpuSampler;
            public final class SamplerCache {
                public GpuSampler getClampToEdge(FilterMode mode) { return null; }
            }
            """);
        write(root, "com/mojang/blaze3d/systems/RenderSystem.java", """
            package com.mojang.blaze3d.systems;
            import com.mojang.renderpearl.api.commands.RenderPass;
            import com.mojang.renderpearl.api.device.GpuDevice;
            import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
            import %s.RenderPipeline;
            public final class RenderSystem {
                public static void assertOnRenderThread() { }
                public static GpuDevice getDevice() { return null; }
                public static SamplerCache getSamplerCache() { return null; }
                public static CompiledRenderPipeline getCompiledPipeline(RenderPipeline pipeline%s) { return null; }
                public static void bindDefaultUniforms(RenderPass pass) { }
            }
            """.formatted(pipelinePackage, subpassParameter));
        write(root, "com/mojang/blaze3d/pipeline/RenderTarget.java", """
            package com.mojang.blaze3d.pipeline;
            import com.mojang.renderpearl.api.textures.GpuTexture;
            import com.mojang.renderpearl.api.textures.GpuTextureView;
            public class RenderTarget {
                public int width;
                public int height;
                public void destroyBuffers() { }
                public GpuTexture getColorTexture() { return null; }
                public GpuTextureView getColorTextureView() { return null; }
                public GpuTextureView getDepthTextureView() { return null; }
                public boolean hasDepth() { return false; }
            }
            """);
        write(root, "com/mojang/blaze3d/pipeline/TextureTarget.java", """
            package com.mojang.blaze3d.pipeline;
            import com.mojang.renderpearl.api.GpuFormat;
            public final class TextureTarget extends RenderTarget {
                public TextureTarget(String label, int width, int height, GpuFormat colorFormat, GpuFormat depthFormat) { }
            }
            """);
        write(root, "com/mojang/blaze3d/resource/GraphicsResourceAllocator.java", """
            package com.mojang.blaze3d.resource;
            public interface GraphicsResourceAllocator { }
            """);
        write(root, "org/joml/Matrix4fc.java", """
            package org.joml;
            public interface Matrix4fc { }
            """);
        write(root, "org/joml/Vector4fc.java", """
            package org.joml;
            public interface Vector4fc { }
            """);
        write(root, "org/joml/Vector4f.java", """
            package org.joml;
            public final class Vector4f implements Vector4fc {
                public Vector4f(float x, float y, float z, float w) { }
                public float x() { return 0.0F; }
                public float y() { return 0.0F; }
                public float z() { return 0.0F; }
                public float w() { return 1.0F; }
            }
            """);
        write(root, "net/minecraft/client/Screenshot.java", """
            package net.minecraft.client;
            import com.mojang.blaze3d.pipeline.RenderTarget;
            import com.mojang.blaze3d.platform.NativeImage;
            import java.util.function.Consumer;
            public final class Screenshot {
                public static void takeScreenshot(RenderTarget target, Consumer<NativeImage> callback) { }
            }
            """);
        write(root, "net/minecraft/client/DeltaTracker.java", """
            package net.minecraft.client;
            public interface DeltaTracker { }
            """);
        write(root, "net/minecraft/client/renderer/state/level/CameraRenderState.java", """
            package net.minecraft.client.renderer.state.level;
            public final class CameraRenderState { }
            """);
        write(root, "net/minecraft/client/renderer/BindGroupLayouts.java", """
            package net.minecraft.client.renderer;
            import %s.BindGroupLayout;
            public final class BindGroupLayouts {
                public static final BindGroupLayout PROJECTION = new BindGroupLayout();
                public static final BindGroupLayout IN_SAMPLER = new BindGroupLayout();
            }
            """.formatted(renderPipelinePackage));
        write(root, "net/minecraft/client/renderer/GameRenderer.java", """
            package net.minecraft.client.renderer;
            import com.mojang.blaze3d.pipeline.RenderTarget;
            public final class GameRenderer {
                public RenderTarget mainRenderTarget() { return null; }
            }
            """);
        if (render.rendererApi() == RendererAPI.RENDERPEARL || minecraftPipeline) {
            write(root, "com/mojang/blaze3d/vertex/PoseStack.java", """
                package com.mojang.blaze3d.vertex;
                import org.joml.Matrix4f;
                public final class PoseStack {
                    public static final class Pose {
                        public Matrix4f pose() { return new Matrix4f(); }
                    }
                    public Pose last() { return new Pose(); }
                }
                """);
            write(root, "net/minecraft/world/phys/shapes/Shapes.java", """
                package net.minecraft.world.phys.shapes;
                public final class Shapes {
                    public interface DoubleLineConsumer {
                        void consume(double x0, double y0, double z0, double x1, double y1, double z1);
                    }
                }
                """);
            write(root, "net/minecraft/world/phys/shapes/VoxelShape.java", """
                package net.minecraft.world.phys.shapes;
                public final class VoxelShape {
                    public void forAllEdges(Shapes.DoubleLineConsumer consumer) { }
                }
                """);
            write(root, "net/minecraft/client/renderer/rendertype/RenderType.java", """
                package net.minecraft.client.renderer.rendertype;
                public final class RenderType { }
                """);
            write(root, "net/minecraft/client/renderer/SubmitNodeCollector.java", """
                package net.minecraft.client.renderer;
                import com.mojang.blaze3d.vertex.PoseStack;
                import net.minecraft.client.renderer.rendertype.RenderType;
                import net.minecraft.world.phys.shapes.VoxelShape;
                public interface SubmitNodeCollector {
                    void submitShapeOutline(
                        PoseStack pose,
                        VoxelShape shape,
                        RenderType renderType,
                        int color,
                        float lineWidth,
                        boolean translucent
                    );
                }
                """);
            write(root, "net/minecraft/client/renderer/LevelRenderer.java", """
                package net.minecraft.client.renderer;
                import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
                import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
                import net.minecraft.client.renderer.state.level.CameraRenderState;
                import org.joml.Vector4f;
                public class LevelRenderer {
                    public void resize(int width, int height) { }
                    public void render(
                        GraphicsResourceAllocator allocator,
                        boolean renderBlockOutline,
                        CameraRenderState camera,
                        GpuBufferSlice fogBuffer,
                        %s
                    ) { }
                }
                """.formatted(minecraftPipeline ? "boolean renderFlag" : "Vector4f clearColor, boolean firstRenderFlag, boolean secondRenderFlag"));
            write(root, "net/minecraft/client/renderer/ProjectionMatrixBuffer.java", """
                package net.minecraft.client.renderer;
                import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
                import org.joml.Matrix4f;
                public class ProjectionMatrixBuffer {
                    public GpuBufferSlice getBuffer(Matrix4f projection) { return null; }
                }
                """);
        } else {
            write(root, "net/minecraft/client/renderer/LevelRenderer.java", """
                package net.minecraft.client.renderer;
                import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
                import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
                import net.minecraft.client.DeltaTracker;
                import net.minecraft.client.renderer.state.level.CameraRenderState;
                import org.joml.Matrix4fc;
                import org.joml.Vector4f;
                public class LevelRenderer {
                    public void resize(int width, int height) { }
                    public void render(
                        GraphicsResourceAllocator allocator,
                        DeltaTracker deltaTracker,
                        boolean renderBlockOutline,
                        CameraRenderState camera,
                        Matrix4fc projectionMatrix,
                        GpuBufferSlice fogBuffer,
                        Vector4f clearColor,
                        boolean renderSky
                    ) { }
                }
                """);
        }
        // Exact 26.3 temporal resolve ABI. These overwrite the smaller baseline stubs above so
        // overlay compilation validates the same public contracts exposed by the runtime.
        write(root, "com/mojang/renderpearl/api/textures/GpuSampler.java", """
            package com.mojang.renderpearl.api.textures;
            public interface GpuSampler { }
            """);
        write(root, "com/mojang/renderpearl/api/textures/GpuTextureView.java", """
            package com.mojang.renderpearl.api.textures;
            public interface GpuTextureView { }
            """);
        write(root, "com/mojang/renderpearl/api/textures/GpuTexture.java", """
            package com.mojang.renderpearl.api.textures;
            import com.mojang.renderpearl.api.GpuFormat;
            public interface GpuTexture {
                GpuFormat getFormat();
            }
            """);
        write(root, renderPipelinePath + "/BindGroupLayout.java", """
            package %s;
            public final class BindGroupLayout {
                public static final class Builder {
                    public Builder withUniform(String name, UniformType type) { return this; }
                    public BindGroupLayout build() { return new BindGroupLayout(); }
                }
                public static Builder builder() { return new Builder(); }
            }
            """.formatted(renderPipelinePackage));
        write(root, renderPipelinePath + "/UniformType.java", """
            package %s;
            public enum UniformType { COMBINED_IMAGE_SAMPLER, UNIFORM_BUFFER, TEXEL_BUFFER }
            """.formatted(renderPipelinePackage));
        write(root, "com/mojang/renderpearl/api/buffers/GpuBuffer.java", """
            package com.mojang.renderpearl.api.buffers;
            public interface GpuBuffer {
                public static final int USAGE_COPY_DST = 8;
                public static final int USAGE_UNIFORM = 128;
                GpuBufferSlice slice();
                void close();
            }
            """);
        write(root, "com/mojang/renderpearl/api/device/GpuDevice.java", """
            package com.mojang.renderpearl.api.device;
            import com.mojang.renderpearl.api.buffers.GpuBuffer;
            import com.mojang.renderpearl.api.commands.CommandEncoder;
            import java.nio.ByteBuffer;
            import java.util.function.Supplier;
            public interface GpuDevice {
                CommandEncoder createCommandEncoder();
                GpuBuffer createBuffer(Supplier<String> label, int usage, ByteBuffer data);
                DeviceInfo getDeviceInfo();
            }
            """);
        write(root, "com/mojang/renderpearl/api/device/DeviceInfo.java", """
            package com.mojang.renderpearl.api.device;
            public final class DeviceInfo {
                public boolean isZZeroToOne() { return false; }
            }
            """);
        write(root, "com/mojang/renderpearl/api/commands/RenderPass.java", """
            package com.mojang.renderpearl.api.commands;
            import com.mojang.renderpearl.api.buffers.GpuBuffer;
            import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
            import com.mojang.renderpearl.api.textures.GpuSampler;
            import com.mojang.renderpearl.api.textures.GpuTextureView;
            public interface RenderPass extends AutoCloseable {
                %s
                void setPipeline(CompiledRenderPipeline pipeline);
                void setUniform(String name, GpuBuffer buffer);
                void setUniform(String name, GpuTextureView texture, GpuSampler sampler);
                void draw(int vertexCount, int instanceCount, int firstVertex, int firstInstance);
                void close();
            }
            """.formatted(minecraftPipeline
                ? "com.mojang.renderpearl.api.pipeline.RenderPassLayout.Subpass activeSubpass();" : ""));
        write(root, "com/mojang/renderpearl/api/commands/CommandEncoder.java", """
            package com.mojang.renderpearl.api.commands;
            import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
            import com.mojang.renderpearl.api.textures.GpuTexture;
            import com.mojang.renderpearl.api.textures.GpuTextureView;
            import java.nio.ByteBuffer;
            import java.util.Optional;
            import java.util.function.Supplier;
            import org.joml.Vector4fc;
            public interface CommandEncoder {
                RenderPass createRenderPass(Supplier<String> label, %sGpuTextureView color, Optional<Vector4fc> clear);
                void clearColorAndDepthTextures(GpuTexture color, Vector4fc clearColor, GpuTexture depth, double clearDepth);
                void copyTextureToTexture(GpuTexture source, GpuTexture destination, int mipLevel, int sourceX, int sourceY, int destinationX, int destinationY, int width, int height);
                void writeToBuffer(GpuBufferSlice destination, ByteBuffer data);
                void submit();
            }
            """.formatted(minecraftPipeline ? "com.mojang.renderpearl.api.pipeline.RenderPassLayout layout, " : ""));
        write(root, "com/mojang/blaze3d/pipeline/RenderTarget.java", """
            package com.mojang.blaze3d.pipeline;
            import com.mojang.renderpearl.api.textures.GpuTexture;
            import com.mojang.renderpearl.api.textures.GpuTextureView;
            public class RenderTarget {
                public int width;
                public int height;
                public void destroyBuffers() { }
                public GpuTexture getColorTexture() { return null; }
                public GpuTextureView getColorTextureView() { return null; }
                public GpuTexture getDepthTexture() { return null; }
                public GpuTextureView getDepthTextureView() { return null; }
                public boolean hasDepth() { return false; }
            }
            """);
        write(root, "org/joml/Matrix4fc.java", """
            package org.joml;
            import java.nio.ByteBuffer;
            public interface Matrix4fc {
                default ByteBuffer get(int index, ByteBuffer destination) { return destination; }
                default float m20() { return 0.0F; }
                default float m21() { return 0.0F; }
            }
            """);
        write(root, "org/joml/Matrix4f.java", """
            package org.joml;
            public class Matrix4f implements Matrix4fc {
                public Matrix4f() { }
                public Matrix4f(Matrix4fc source) { }
                public Matrix4f set(Matrix4fc source) { return this; }
                public Matrix4f mul(Matrix4fc right) { return this; }
                public Matrix4f translate(float x, float y, float z) { return this; }
                public Matrix4f invert() { return this; }
                public float m20() { return 0.0F; }
                public float m21() { return 0.0F; }
                public Matrix4f m20(float value) { return this; }
                public Matrix4f m21(float value) { return this; }
                public Vector4f transform(Vector4f vector) { return vector; }
            }
            """);
        write(root, "net/minecraft/world/phys/Vec3.java", """
            package net.minecraft.world.phys;
            public final class Vec3 {
                public double x;
                public double y;
                public double z;
            }
            """);
        write(root, "net/minecraft/client/renderer/state/level/CameraRenderState.java", """
            package net.minecraft.client.renderer.state.level;
            import net.minecraft.world.phys.Vec3;
            import org.joml.Matrix4f;
            public final class CameraRenderState {
                public Vec3 pos;
                public Matrix4f projectionMatrix;
                public net.minecraft.client.renderer.fog.FogData fogData;
                public Matrix4f viewRotationMatrix;
            }
            """);
        write(root, "net/minecraft/client/renderer/fog/FogData.java", """
            package net.minecraft.client.renderer.fog;
            public final class FogData {
                public org.joml.Vector4f color;
            }
            """);
        write(root, "net/minecraft/client/renderer/ShaderDefines.java", """
            package net.minecraft.client.renderer;
            public final class ShaderDefines {
                public static final ShaderDefines EMPTY = new ShaderDefines();
                public boolean isEmpty() { return true; }
            }
            """);
        write(root, "net/minecraft/client/renderer/DynamicUniformStorage.java", """
            package net.minecraft.client.renderer;
            public class DynamicUniformStorage<T extends DynamicUniformStorage.DynamicUniform> {
                public interface DynamicUniform { }
                public DynamicUniformStorage(String label, int blockSize, int initialCapacity) { }
            }
            """);
        write(root, "net/minecraft/client/renderer/state/OptionsRenderState.java", """
            package net.minecraft.client.renderer.state;
            import net.minecraft.client.TextureFilteringMethod;
            public final class OptionsRenderState {
                public TextureFilteringMethod textureFiltering;
                public int renderDistance;
                public double chunkSectionFadeInTime;
            }
            """);
        write(root, "net/minecraft/client/TextureFilteringMethod.java", """
            package net.minecraft.client;
            public enum TextureFilteringMethod {
                NONE,
                RGSS,
                ANISOTROPIC
            }
            """);
        write(root, "net/minecraft/resources/Identifier.java", """
            package net.minecraft.resources;
            public final class Identifier {
                public static Identifier fromNamespaceAndPath(String namespace, String path) { return new Identifier(); }
                public static Identifier withDefaultNamespace(String path) { return new Identifier(); }
            }
            """);
        write(root, "net/minecraft/util/Util.java", """
            package net.minecraft.util;
            public final class Util {
                public static long getMillis() { return 0L; }
            }
            """);
        write(root, "net/minecraft/network/PacketListener.java", """
            package net.minecraft.network;
            public interface PacketListener { }
            """);
        write(root, "net/minecraft/network/PacketProcessor.java", """
            package net.minecraft.network;
            public interface PacketProcessor { }
            """);
        write(root, "net/minecraft/network/FriendlyByteBuf.java", """
            package net.minecraft.network;
            public class FriendlyByteBuf {
                public int readableBytes() { return 0; }
                public boolean isReadable() { return false; }
                public int readerIndex() { return 0; }
                public FriendlyByteBuf readerIndex(int index) { return this; }
            }
            """);
        write(root, "net/minecraft/network/protocol/Packet.java", """
            package net.minecraft.network.protocol;
            import net.minecraft.network.PacketListener;
            public interface Packet<T extends PacketListener> { }
            """);
        write(root, "net/minecraft/network/protocol/PacketUtils.java", """
            package net.minecraft.network.protocol;
            import net.minecraft.network.PacketListener;
            import net.minecraft.network.PacketProcessor;
            public final class PacketUtils {
                public static <T extends PacketListener> void ensureRunningOnSameThread(
                    Packet<T> packet,
                    T listener,
                    PacketProcessor processor
                ) { }
            }
            """);
        write(root, "net/minecraft/core/RegistryAccess.java", """
            package net.minecraft.core;
            public class RegistryAccess {
                public static final class Frozen extends RegistryAccess { }
            }
            """);
        write(root, "net/minecraft/world/level/chunk/PalettedContainerFactory.java", """
            package net.minecraft.world.level.chunk;
            import net.minecraft.core.RegistryAccess;
            public final class PalettedContainerFactory {
                public static PalettedContainerFactory create(RegistryAccess access) {
                    return new PalettedContainerFactory();
                }
            }
            """);
        write(root, "net/minecraft/world/level/chunk/LevelChunkSection.java", """
            package net.minecraft.world.level.chunk;
            import net.minecraft.network.FriendlyByteBuf;
            public class LevelChunkSection {
                public LevelChunkSection(PalettedContainerFactory factory) { }
                public void read(FriendlyByteBuf buffer) { }
            }
            """);
        write(root, "net/minecraft/world/level/chunk/LevelChunk.java", """
            package net.minecraft.world.level.chunk;
            public class LevelChunk {
                public void clearAllBlockEntities() { }
                public LevelChunkSection[] getSections() { return new LevelChunkSection[0]; }
            }
            """);
        write(root, "net/minecraft/world/level/levelgen/Heightmap.java", """
            package net.minecraft.world.level.levelgen;
            public final class Heightmap {
                public enum Types { }
            }
            """);
        write(root, "net/minecraft/network/protocol/game/ClientboundLevelChunkPacketData.java", """
            package net.minecraft.network.protocol.game;
            import net.minecraft.network.FriendlyByteBuf;
            public class ClientboundLevelChunkPacketData {
                public interface BlockEntityTagOutput { }
                public FriendlyByteBuf getReadBuffer() { return new FriendlyByteBuf(); }
            }
            """);
        String chunkDataAccessor = switch (overlayAbi.chunkPacketAccessor()) {
            case GET_CHUNK_DATA -> "getChunkData";
            case CHUNK_DATA -> "chunkData";
            case NONE -> throw new PatcherException(
                "Client overlay stubs require an exact chunk packet accessor ABI"
            );
        };
        write(root, "net/minecraft/network/protocol/game/ClientboundLevelChunkWithLightPacket.java", """
            package net.minecraft.network.protocol.game;
            import net.minecraft.network.PacketListener;
            import net.minecraft.network.protocol.Packet;
            public final class ClientboundLevelChunkWithLightPacket implements Packet<PacketListener> {
                public ClientboundLevelChunkPacketData %s() {
                    return new ClientboundLevelChunkPacketData();
                }
            }
            """.formatted(chunkDataAccessor));
        write(root, "net/minecraft/client/multiplayer/ClientPacketListener.java", """
            package net.minecraft.client.multiplayer;
            import net.minecraft.core.RegistryAccess;
            import net.minecraft.network.PacketListener;
            public class ClientPacketListener implements PacketListener {
                private final String serverBrand;
                public ClientPacketListener() { this("vanilla"); }
                public ClientPacketListener(String serverBrand) { this.serverBrand = serverBrand; }
                public RegistryAccess.Frozen registryAccess() { return new RegistryAccess.Frozen(); }
                public String serverBrand() { return this.serverBrand; }
            }
            """);
        write(root, "net/minecraft/client/multiplayer/ClientChunkCache.java", """
            package net.minecraft.client.multiplayer;
            import java.util.Map;
            import java.util.function.Consumer;
            import net.minecraft.network.FriendlyByteBuf;
            import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
            import net.minecraft.world.level.chunk.LevelChunk;
            import net.minecraft.world.level.levelgen.Heightmap;
            public class ClientChunkCache {
                public LevelChunk replaceWithPacketData(
                    int chunkX,
                    int chunkZ,
                    FriendlyByteBuf buffer,
                    Map<Heightmap.Types, long[]> heightmaps,
                    Consumer<ClientboundLevelChunkPacketData.BlockEntityTagOutput> blockEntities
                ) { return null; }
                public LevelChunk replaceWithPacketData(
                    int chunkX,
                    int chunkZ,
                    ClientboundLevelChunkPacketData data
                ) { return null; }
            }
            """);
        write(root, "net/minecraft/core/Position.java", """
            package net.minecraft.core;
            public interface Position { }
            """);
        write(root, "net/minecraft/core/BlockPos.java", """
            package net.minecraft.core;
            public class BlockPos {
                public double distToCenterSqr(Position position) { return 0.0D; }
            }
            """);
        write(root, "net/minecraft/world/phys/Vec3.java", """
            package net.minecraft.world.phys;
            import net.minecraft.core.Position;
            public class Vec3 implements Position {
                public final double x = 0.0D;
                public final double y = 0.0D;
                public final double z = 0.0D;
            }
            """);
        switch (overlayAbi.meshQueue()) {
            case COMPILE_TASK_DYNAMIC_QUEUE -> {
                write(root, "net/minecraft/client/renderer/chunk/SectionRenderDispatcher.java", """
                    package net.minecraft.client.renderer.chunk;
                    import java.util.concurrent.atomic.AtomicBoolean;
                    import net.minecraft.core.BlockPos;
                    public class SectionRenderDispatcher {
                        public static class RenderSection {
                            public abstract static class CompileTask {
                                protected final AtomicBoolean isCancelled = new AtomicBoolean();
                                public boolean isRecompile() { return false; }
                                public BlockPos getRenderOrigin() { return new BlockPos(); }
                                public abstract void cancel();
                            }
                        }
                    }
                    """);
                write(root, "net/minecraft/client/renderer/chunk/CompileTaskDynamicQueue.java", """
                    package net.minecraft.client.renderer.chunk;
                    import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection.CompileTask;
                    import net.minecraft.world.phys.Vec3;
                    public class CompileTaskDynamicQueue {
                        public void add(CompileTask task) { }
                        public CompileTask poll(Vec3 cameraPosition) { return null; }
                        public int size() { return 0; }
                        public void clear() { }
                    }
                    """);
            }
            case SECTION_TASK_DYNAMIC_QUEUE, SECTION_TASK_BOOLEAN_CANCELLATION_QUEUE -> {
                write(root, "net/minecraft/client/renderer/chunk/SectionRenderDispatcher.java", """
                    package net.minecraft.client.renderer.chunk;
                    import java.util.concurrent.atomic.AtomicBoolean;
                    import net.minecraft.core.BlockPos;
                    public class SectionRenderDispatcher {
                        public static class RenderSection {
                            public abstract static class SectionTask {
                                %s
                                public boolean isRecompile() { return false; }
                                public BlockPos getRenderOrigin() { return new BlockPos(); }
                                public abstract void cancel();
                            }
                        }
                    }
                    """.formatted(overlayAbi.meshQueue() == OverlayABI.MeshQueue.SECTION_TASK_BOOLEAN_CANCELLATION_QUEUE
                        ? "protected volatile boolean isCancelled;"
                        : "protected final AtomicBoolean isCancelled = new AtomicBoolean();"));
                write(root, "net/minecraft/client/renderer/chunk/SectionTaskDynamicQueue.java", """
                    package net.minecraft.client.renderer.chunk;
                    import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection.SectionTask;
                    import net.minecraft.world.phys.Vec3;
                    public class SectionTaskDynamicQueue {
                        public void add(SectionTask task) { }
                        public SectionTask poll(Vec3 cameraPosition) { return null; }
                        public int size() { return 0; }
                        public void clear() { }
                    }
                    """);
            }
            case NONE -> throw new PatcherException(
                "Client overlay stubs require an exact mesh queue ABI"
            );
        }
        String registryPackage = minecraftPipeline ? "net.minecraft.client.renderer.pipeline" : "net.minecraft.client.renderer";
        write(root, registryPackage.replace('.', '/') + "/RenderPipelines.java", """
            package %s;
            import %s.RenderPipeline;
            public final class RenderPipelines {
                public static final RenderPipeline GUI_TEXTURED = new RenderPipeline();
                public static final RenderPipeline MOJANG_LOGO = new RenderPipeline();
            }
            """.formatted(registryPackage, pipelinePackage));
        if (minecraftPipeline) {
            write(root, "net/minecraft/client/gui/GuiPipeline.java", """
                package net.minecraft.client.gui;
                public final class GuiPipeline {
                    public static final GuiPipeline TEXTURED = new GuiPipeline();
                }
                """);
        }
        write(root, "net/minecraft/client/renderer/texture/ReloadableTexture.java", """
            package net.minecraft.client.renderer.texture;
            import java.io.IOException;
            import net.minecraft.resources.Identifier;
            import net.minecraft.server.packs.resources.ResourceManager;
            public abstract class ReloadableTexture {
                protected ReloadableTexture(Identifier location) { }
                public abstract TextureContents loadContents(ResourceManager resourceManager) throws IOException;
            }
            """);
        write(root, "net/minecraft/client/renderer/texture/SimpleTexture.java", """
            package net.minecraft.client.renderer.texture;
            import java.io.IOException;
            import net.minecraft.resources.Identifier;
            import net.minecraft.server.packs.resources.ResourceManager;
            public final class SimpleTexture extends ReloadableTexture {
                public SimpleTexture(Identifier location) { super(location); }
                public TextureContents loadContents(ResourceManager resourceManager) throws IOException { return null; }
            }
            """);
        write(root, "net/minecraft/client/renderer/texture/TextureContents.java", """
            package net.minecraft.client.renderer.texture;
            import com.mojang.blaze3d.platform.NativeImage;
            import net.minecraft.client.resources.metadata.texture.TextureMetadataSection;
            public final class TextureContents {
                public TextureContents(NativeImage image, TextureMetadataSection metadata) { }
            }
            """);
        write(root, "net/minecraft/client/renderer/texture/MipmapStrategy.java", """
            package net.minecraft.client.renderer.texture;
            public enum MipmapStrategy { MEAN }
            """);
        write(root, "com/mojang/blaze3d/platform/NativeImage.java", """
            package com.mojang.blaze3d.platform;
            import java.io.IOException;
            import java.io.InputStream;
            public final class NativeImage implements AutoCloseable {
                public static NativeImage read(InputStream input) throws IOException { return new NativeImage(); }
                public int getPixel(int x, int y) { return 0; }
                public void close() { }
            }
            """);
        write(root, "com/mojang/blaze3d/platform/IconSet.java", """
            package com.mojang.blaze3d.platform;
            public final class IconSet {
                public static final IconSet RELEASE = new IconSet();
            }
            """);
        switch (overlayAbi.windowIconResources()) {
            case PACK_METADATA_RESOURCES -> write(
                root,
                "com/mojang/blaze3d/platform/Window.java",
                """
                    package com.mojang.blaze3d.platform;
                    import java.io.IOException;
                    import net.minecraft.server.packs.PackMetadataResources;
                    public final class Window {
                        public void setIcon(PackMetadataResources resources, IconSet iconSet) throws IOException { }
                    }
                    """
            );
            case PACK_RESOURCES -> write(
                root,
                "com/mojang/blaze3d/platform/Window.java",
                """
                    package com.mojang.blaze3d.platform;
                    import java.io.IOException;
                    import net.minecraft.server.packs.PackResources;
                    public final class Window {
                        public void setIcon(PackResources resources, IconSet iconSet) throws IOException { }
                    }
                    """
            );
            case NONE -> throw new PatcherException(
                "Client overlay stubs require an exact window icon resources ABI"
            );
        }
        write(root, "net/minecraft/client/resources/metadata/texture/TextureMetadataSection.java", """
            package net.minecraft.client.resources.metadata.texture;
            import net.minecraft.client.renderer.texture.MipmapStrategy;
            public final class TextureMetadataSection {
                public TextureMetadataSection(boolean blur, boolean clamp, MipmapStrategy strategy, float lodBias) { }
            }
            """);
        write(root, "net/minecraft/client/renderer/texture/TextureManager.java", """
            package net.minecraft.client.renderer.texture;
            import net.minecraft.resources.Identifier;
            public final class TextureManager {
                public void registerAndLoad(Identifier location, ReloadableTexture texture) { }
            }
            """);
        write(root, "net/minecraft/server/packs/resources/ReloadInstance.java", """
            package net.minecraft.server.packs.resources;
            public interface ReloadInstance {
                boolean isDone();
            }
            """);
        write(root, "net/minecraft/server/packs/resources/ResourceManager.java", """
            package net.minecraft.server.packs.resources;
            public interface ResourceManager { }
            """);
        write(root, "net/minecraft/server/packs/resources/IoSupplier.java", """
            package net.minecraft.server.packs.resources;
            import java.io.IOException;
            @FunctionalInterface
            public interface IoSupplier<T> {
                T get() throws IOException;
            }
            """);
        write(root, "net/minecraft/server/packs/resources/ResourceProvider.java", """
            package net.minecraft.server.packs.resources;
            import java.io.IOException;
            import java.io.InputStream;
            import net.minecraft.resources.Identifier;
            public interface ResourceProvider {
                InputStream open(Identifier location) throws IOException;
            }
            """);
        write(root, "net/minecraft/server/packs/VanillaPackResources.java", """
            package net.minecraft.server.packs;
            import net.minecraft.server.packs.resources.ResourceProvider;
            public final class VanillaPackResources {
                public ResourceProvider asProvider() { return null; }
            }
            """);
        write(root, "net/minecraft/server/packs/PackType.java", """
            package net.minecraft.server.packs;
            public enum PackType { CLIENT_RESOURCES, SERVER_DATA }
            """);
        write(root, "net/minecraft/server/packs/PackLocationInfo.java", """
            package net.minecraft.server.packs;
            public final class PackLocationInfo { }
            """);
        write(root, "net/minecraft/server/packs/metadata/MetadataSectionType.java", """
            package net.minecraft.server.packs.metadata;
            public interface MetadataSectionType<T> { }
            """);
        switch (overlayAbi.windowIconResources()) {
            case PACK_METADATA_RESOURCES -> write(
                root,
                "net/minecraft/server/packs/PackMetadataResources.java",
                """
                    package net.minecraft.server.packs;
                    import java.io.IOException;
                    import java.io.InputStream;
                    import net.minecraft.server.packs.metadata.MetadataSectionType;
                    import net.minecraft.server.packs.resources.IoSupplier;
                    public interface PackMetadataResources extends AutoCloseable {
                        IoSupplier<InputStream> getRootResource(String... elements);
                        <T> T getMetadataSection(MetadataSectionType<T> type) throws IOException;
                        PackLocationInfo location();
                        void close();
                    }
                    """
            );
            case PACK_RESOURCES -> write(
                root,
                "net/minecraft/server/packs/PackResources.java",
                """
                    package net.minecraft.server.packs;
                    import java.io.IOException;
                    import java.io.InputStream;
                    import java.util.Set;
                    import net.minecraft.resources.Identifier;
                    import net.minecraft.server.packs.metadata.MetadataSectionType;
                    import net.minecraft.server.packs.resources.IoSupplier;
                    public interface PackResources extends AutoCloseable {
                        IoSupplier<InputStream> getRootResource(String... elements);
                        IoSupplier<InputStream> getResource(PackType type, Identifier location);
                        void listResources(PackType type, String namespace, String path, ResourceOutput output);
                        Set<String> getNamespaces(PackType type);
                        <T> T getMetadataSection(MetadataSectionType<T> type) throws IOException;
                        PackLocationInfo location();
                        void close();
                        interface ResourceOutput { }
                    }
                    """
            );
            case NONE -> throw new IllegalStateException("Window icon resources ABI already validated");
        }
        write(root, "net/minecraft/client/gui/components/Renderable.java", """
            package net.minecraft.client.gui.components;
            import net.minecraft.client.gui.GuiGraphicsExtractor;
            public interface Renderable {
                void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick);
            }
            """);
        write(root, "net/minecraft/client/gui/screens/Overlay.java", """
            package net.minecraft.client.gui.screens;
            import net.minecraft.client.gui.components.Renderable;
            public abstract class Overlay implements Renderable {
                public void tick() { }
            }
            """);
        write(root, "net/minecraft/client/gui/screens/Screen.java", """
            package net.minecraft.client.gui.screens;
            import java.util.List;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.components.events.ContainerEventHandler;
            import net.minecraft.client.gui.components.events.GuiEventListener;
            import net.minecraft.network.chat.Component;
            import net.minecraft.world.item.ItemStack;
            public abstract class Screen implements ContainerEventHandler {
                private GuiEventListener focused;
                public abstract List<? extends GuiEventListener> children();
                public Component getTitle() { return Component.literal(""); }
                public GuiEventListener getFocused() { return this.focused; }
                public void setFocused(GuiEventListener child) {
                    if (this.focused == child) { return; }
                    if (this.focused != null) { this.focused.setFocused(false); }
                    if (child != null) { child.setFocused(true); }
                    this.focused = child;
                }
                public void setFocused(boolean focused) {
                    if (!focused) { this.setFocused((GuiEventListener) null); }
                }
                public boolean isFocused() { return this.focused != null; }
                public void clearFocus() { this.setFocused((GuiEventListener) null); }
                public static List<Component> getTooltipFromItem(Minecraft minecraft, ItemStack itemStack) {
                    return List.of();
                }
            }
            """);
        write(root, "net/minecraft/client/gui/screens/inventory/InventoryScreen.java", """
            package net.minecraft.client.gui.screens.inventory;
            import net.minecraft.client.gui.screens.Screen;
            public abstract class InventoryScreen extends Screen { }
            """);
        write(root, "net/minecraft/client/gui/screens/options/VideoSettingsScreen.java", """
            package net.minecraft.client.gui.screens.options;
            import net.minecraft.client.gui.screens.Screen;
            public abstract class VideoSettingsScreen extends Screen { }
            """);
        write(root, "net/minecraft/client/gui/components/events/GuiEventListener.java", """
            package net.minecraft.client.gui.components.events;
            import net.minecraft.client.input.MouseButtonEvent;
            public interface GuiEventListener {
                void setFocused(boolean focused);
                boolean isFocused();
                default boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) { return false; }
                default boolean shouldTakeFocusAfterInteraction() { return true; }
                default boolean keyPressed(int key) { return false; }
                default boolean controllerActivate() { return false; }
                default void mouseMoved(double x, double y) { }
            }
            """);
        write(root, "net/minecraft/client/gui/components/events/ContainerEventHandler.java", """
            package net.minecraft.client.gui.components.events;
            import java.util.List;
            import net.minecraft.client.input.MouseButtonEvent;
            public interface ContainerEventHandler extends GuiEventListener {
                List<? extends GuiEventListener> children();
                GuiEventListener getFocused();
                void setFocused(GuiEventListener child);
                default boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
                    for (GuiEventListener child : this.children()) {
                        if (child.mouseClicked(event, doubleClick)) {
                            if (child.shouldTakeFocusAfterInteraction()) {
                                this.setFocused(child);
                            }
                            return true;
                        }
                    }
                    return false;
                }
                @Override
                default boolean keyPressed(int key) {
                    GuiEventListener child = this.getFocused();
                    return child != null && child.keyPressed(key);
                }
                @Override
                default boolean controllerActivate() {
                    GuiEventListener child = this.getFocused();
                    return child != null && child.controllerActivate();
                }
                @Override
                default void mouseMoved(double x, double y) {
                    for (GuiEventListener child : this.children()) {
                        child.mouseMoved(x, y);
                    }
                }
            }
            """);
        write(root, "net/minecraft/client/input/MouseButtonEvent.java", """
            package net.minecraft.client.input;
            public final class MouseButtonEvent {
            }
            """);
        if (render.rendererApi() == RendererAPI.BLAZE3D_PIPELINE) {
            this.writeBlaze3DRenderStubs(root, overlayAbi);
        }
        switch (overlayAbi.screenAccess()) {
            case MINECRAFT_SCREEN_FIELD -> write(
                root,
                "net/minecraft/client/Minecraft.java",
                """
                    package net.minecraft.client;
                    import java.io.File;
                    import net.minecraft.client.gui.screens.Overlay;
                    import net.minecraft.client.gui.screens.Screen;
                    import net.minecraft.client.renderer.GameRenderer;
                    import net.minecraft.server.packs.VanillaPackResources;
                    public final class Minecraft {
                        private static final Minecraft INSTANCE = new Minecraft();
                        public final File gameDirectory = null;
                        public final Options options = null;
                        public final net.minecraft.client.gui.Font font = null;
                        public final GameRenderer gameRenderer = null;
                        public Screen screen;
                        public com.mojang.blaze3d.pipeline.RenderTarget getMainRenderTarget() { return null; }
                        public static Minecraft getInstance() { return INSTANCE; }
                        public VanillaPackResources getVanillaPackResources() { return null; }
                        public void setOverlay(Overlay overlay) { }
                        public void setScreen(Screen screen) { this.screen = screen; }
                    }
                    """
            );
            case GUI_SCREEN_METHOD -> {
                write(root, "net/minecraft/client/Minecraft.java", """
                    package net.minecraft.client;
                    import java.io.File;
                    import net.minecraft.client.gui.Gui;
                    import net.minecraft.client.renderer.GameRenderer;
                    import net.minecraft.server.packs.VanillaPackResources;
                    public final class Minecraft {
                        private static final Minecraft INSTANCE = new Minecraft();
                        public final File gameDirectory = null;
                        public final Options options = null;
                        public final net.minecraft.client.gui.Font font = null;
                        public final GameRenderer gameRenderer = null;
                        public final Gui gui = new Gui();
                        public static Minecraft getInstance() { return INSTANCE; }
                        public VanillaPackResources getVanillaPackResources() { return null; }
                    }
                    """);
                write(root, "net/minecraft/client/gui/Gui.java", """
                    package net.minecraft.client.gui;
                    import net.minecraft.client.gui.screens.Overlay;
                    import net.minecraft.client.gui.screens.Screen;
                    public final class Gui {
                        private Screen screen;
                        public Screen screen() { return this.screen; }
                        public void setOverlay(Overlay overlay) { }
                        public void setScreen(Screen screen) { this.screen = screen; }
                    }
                    """);
            }
            case NONE -> throw new PatcherException(
                "Client overlay stubs require an exact screen access ABI"
            );
        }
        if (minecraftPipeline) {
            write(root, "net/minecraft/client/gui/components/tabs/MenuTabBar.java", """
                package net.minecraft.client.gui.components.tabs;
                public final class MenuTabBar {
                    public static class MenuTabButton extends net.minecraft.client.gui.components.AbstractWidget { }
                }
                """);
            write(root, "net/minecraft/client/gui/screens/friends/FriendsOverlayTabButton.java", """
                package net.minecraft.client.gui.screens.friends;
                public class FriendsOverlayTabButton extends net.minecraft.client.gui.components.AbstractWidget { }
                """);
        }
        write(root, "net/minecraft/client/gui/components/AbstractWidget.java", """
            package net.minecraft.client.gui.components;
            import net.minecraft.network.chat.Component;
            public abstract class AbstractWidget {
                public Component getMessage() { return null; }
            }
            """);
        write(root, "net/minecraft/client/gui/components/MultiLineTextWidget.java", """
            package net.minecraft.client.gui.components;
            public class MultiLineTextWidget extends AbstractWidget { }
            """);
        write(root, "net/minecraft/client/gui/components/AbstractButton.java", """
            package net.minecraft.client.gui.components;
            public abstract class AbstractButton extends AbstractWidget { }
            """);
        write(root, "net/minecraft/client/gui/components/AbstractSliderButton.java", """
            package net.minecraft.client.gui.components;
            public abstract class AbstractSliderButton extends AbstractWidget { }
            """);
        write(root, "net/minecraft/client/gui/components/EditBox.java", """
            package net.minecraft.client.gui.components;
            import net.minecraft.network.chat.Component;
            public class EditBox {
                public void setHint(Component hint) { }
            }
            """);
        write(root, "net/minecraft/advancements/DisplayInfo.java", """
            package net.minecraft.advancements;
            import net.minecraft.network.chat.Component;
            public class DisplayInfo {
                public Component title() { return Component.empty(); }
                public Component description() { return Component.empty(); }
                public Component getTitle() { return Component.empty(); }
                public Component getDescription() { return Component.empty(); }
            }
            """);
        write(root, "net/minecraft/client/gui/Font.java", """
            package net.minecraft.client.gui;
            import net.minecraft.network.chat.FormattedText;
            import net.minecraft.util.FormattedCharSequence;
            public class Font {
                public int width(String text) { return 0; }
                public int width(FormattedText text) { return 0; }
                public int width(FormattedCharSequence text) { return 0; }
                public java.util.List<FormattedCharSequence> split(FormattedText text, int width) {
                    return java.util.List.of();
                }
            }
            """);
        write(root, "net/minecraft/client/gui/layouts/HeaderAndFooterLayout.java", """
            package net.minecraft.client.gui.layouts;
            import net.minecraft.client.gui.Font;
            import net.minecraft.network.chat.Component;
            public class HeaderAndFooterLayout {
                public void addTitleHeader(Component title, Font font) { }
            }
            """);
        write(root, "net/minecraft/client/gui/components/FocusableTextWidget.java", """
            package net.minecraft.client.gui.components;
            import net.minecraft.client.gui.Font;
            import net.minecraft.network.chat.Component;
            public class FocusableTextWidget {
                public static Builder builder(Component title, Font font) { return new Builder(); }
                public static Builder builder(Component title, Font font, int lineSpacing) { return new Builder(); }
                public static class Builder { }
            }
            """);
        write(root, "net/minecraft/client/gui/components/StringWidget.java", """
            package net.minecraft.client.gui.components;
            import net.minecraft.client.gui.Font;
            import net.minecraft.network.chat.Component;
            public class StringWidget extends AbstractWidget {
                public StringWidget(Component title, Font font) { }
            }
            """);
        write(root, "net/minecraft/client/gui/components/OptionsList.java", """
            package net.minecraft.client.gui.components;
            import net.minecraft.client.OptionInstance;
            public final class OptionsList {
                public void addSmall(OptionInstance<?>... options) { }
            }
            """);
        write(root, "net/minecraft/client/gui/components/Tooltip.java", """
            package net.minecraft.client.gui.components;
            import net.minecraft.network.chat.Component;
            public final class Tooltip {
                public static Tooltip create(Component label) { return new Tooltip(); }
                %s
            }
            """.formatted(minecraftPipeline
                ? "public static Tooltip create(Component label, Component narration) { return new Tooltip(); }"
                : ""));
        if (minecraftPipeline) {
            write(root, "net/minecraft/world/item/CreativeModeTab.java", """
                package net.minecraft.world.item;
                import net.minecraft.network.chat.Component;
                public final class CreativeModeTab {
                    public Component getDisplayName() { return null; }
                }
                """);
        }
        write(root, "net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            public final class ItemStack { }
            """);
        write(root, "net/minecraft/WorldVersion.java", """
            package net.minecraft;
            public interface WorldVersion { String name(); }
            """);
        write(root, "net/minecraft/SharedConstants.java", """
            package net.minecraft;
            public final class SharedConstants {
                public static WorldVersion getCurrentVersion() { return null; }
            }
            """);
    }

    private void writeBlaze3DRenderStubs(final Path root, final OverlayABI overlayAbi) {
        write(root, "net/minecraft/util/ARGB.java", """
            package net.minecraft.util;
            public final class ARGB {
                public static int colorFromFloat(float a, float r, float g, float b) { return 0; }
            }
            """);
        write(root, "com/mojang/blaze3d/pipeline" + "/RenderPipeline.java", """
            package %s;
            import java.util.List;
            import java.util.Optional;
            import net.minecraft.client.renderer.ShaderDefines;
            import net.minecraft.resources.Identifier;
            public final class RenderPipeline {
                public static final class Snippet { }
                public static final class Builder {
                    public Builder withUniform(String name, com.mojang.blaze3d.shaders.UniformType type) { return this; }
                    public Builder withSampler(String name) { return this; }
                    public Builder withVertexFormat(com.mojang.blaze3d.vertex.VertexFormat format, com.mojang.blaze3d.vertex.VertexFormat.Mode mode) { return this; }
                    public Builder withLocation(Identifier location) { return this; }
                    public Builder withFragmentShader(Identifier shader) { return this; }
                    public Builder withVertexShader(Identifier shader) { return this; }
                    public Builder withShaderDefine(String name) { return this; }
                    public Builder withBindGroupLayout(BindGroupLayout layout) { return this; }
                    public Builder withPolygonMode(%s.PolygonMode mode) { return this; }
                    public Builder withCull(boolean cull) { return this; }
                    public Builder withColorTargetState(int index, ColorTargetState state) { return this; }
                    public Builder withColorTargetState(ColorTargetState state) { return this; }
                    public Builder withDepthStencilState(Optional<DepthStencilState> state) { return this; }
                    public Builder withVertexBinding(int index, %s.VertexFormat format) { return this; }
                    public Builder withPrimitiveTopology(%s.PrimitiveTopology topology) { return this; }
                    public RenderPipeline build() { return new RenderPipeline(); }
                }
                public static Builder builder(Snippet... snippets) { return new Builder(); }
                public Identifier getVertexShader() { return new Identifier(); }
                public Identifier getFragmentShader() { return new Identifier(); }
                public ShaderDefines getShaderDefines() { return ShaderDefines.EMPTY; }
                public List<BindGroupLayout> getBindGroupLayouts() { return List.of(); }
                public ColorTargetState[] getColorTargetStates() { return new ColorTargetState[0]; }
                public DepthStencilState getDepthStencilState() { return new DepthStencilState(); }
                public %s.PolygonMode getPolygonMode() { return new %s.PolygonMode(); }
                public boolean isCull() { return false; }
                public %s.VertexFormat[] getVertexFormatBindings() { return new %s.VertexFormat[0]; }
                public %s.PrimitiveTopology getPrimitiveTopology() { return new %s.PrimitiveTopology(); }
            }
            """.formatted(
                "com.mojang.blaze3d.pipeline",
                "com.mojang.blaze3d.platform",
                "com.mojang.blaze3d.vertex",
                "com.mojang.blaze3d",
                "com.mojang.blaze3d.platform",
                "com.mojang.blaze3d.platform",
                "com.mojang.blaze3d.vertex",
                "com.mojang.blaze3d.vertex",
                "com.mojang.blaze3d",
                "com.mojang.blaze3d"
            ));
        boolean legacy = overlayAbi.meshQueue() == OverlayABI.MeshQueue.COMPILE_TASK_DYNAMIC_QUEUE;
        write(root, "com/mojang/blaze3d/vertex/PoseStack.java", """
            package com.mojang.blaze3d.vertex;
            import org.joml.Matrix4f;
            public final class PoseStack {
                public static final class Pose {
                    public Matrix4f pose() { return new Matrix4f(); }
                }
                public void pushPose() { }
                public void popPose() { }
                public void translate(double x, double y, double z) { }
                public Pose last() { return new Pose(); }
            }
            """);
        write(root, "net/minecraft/world/phys/shapes/Shapes.java", """
            package net.minecraft.world.phys.shapes;
            public final class Shapes {
                public interface DoubleLineConsumer {
                    void consume(double x0, double y0, double z0, double x1, double y1, double z1);
                }
            }
            """);
        write(root, "net/minecraft/world/phys/shapes/VoxelShape.java", """
            package net.minecraft.world.phys.shapes;
            public final class VoxelShape {
                public void forAllEdges(Shapes.DoubleLineConsumer consumer) { }
            }
            """);
        write(root, "net/minecraft/client/renderer/rendertype/RenderType.java", """
            package net.minecraft.client.renderer.rendertype;
            public final class RenderType { }
            """);
        write(root, "net/minecraft/client/renderer/SubmitNodeCollector.java", """
            package net.minecraft.client.renderer;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.renderer.rendertype.RenderType;
            import net.minecraft.world.phys.shapes.VoxelShape;
            public interface SubmitNodeCollector {
                void submitShapeOutline(
                    PoseStack pose,
                    VoxelShape shape,
                    RenderType renderType,
                    int color,
                    float lineWidth,
                    boolean translucent
                );
            }
            """);
        write(root, "com/mojang/blaze3d/buffers/GpuBufferSlice.java", """
            package com.mojang.blaze3d.buffers;
            public final class GpuBufferSlice { }
            """);
        write(root, "com/mojang/blaze3d/buffers/GpuBuffer.java", """
            package com.mojang.blaze3d.buffers;
            public abstract class GpuBuffer {
             public static final int USAGE_COPY_DST = 8, USAGE_UNIFORM = 128;
             public abstract GpuBufferSlice slice();
             public abstract void close();
            }
            """);
        write(root, "com/mojang/blaze3d/textures/FilterMode.java", """
            package com.mojang.blaze3d.textures;
            public enum FilterMode { NEAREST, LINEAR }
            """);
        write(root, "com/mojang/blaze3d/textures/GpuSampler.java", """
            package com.mojang.blaze3d.textures;
            public abstract class GpuSampler { }
            """);
        write(root, "com/mojang/blaze3d/textures/GpuTextureView.java", """
            package com.mojang.blaze3d.textures;
            public abstract class GpuTextureView { }
            """);
        write(root, "com/mojang/blaze3d/systems/DeviceInfo.java", """
            package com.mojang.blaze3d.systems;
            public final class DeviceInfo { public boolean isZZeroToOne() { return false; } }
            """);
        write(root, "com/mojang/blaze3d/pipeline/CompiledRenderPipeline.java", """
            package com.mojang.blaze3d.pipeline;
            public interface CompiledRenderPipeline { boolean isValid(); }
            """);
        write(root, "com/mojang/blaze3d/shaders/UniformType.java", """
            package com.mojang.blaze3d.shaders;
            public enum UniformType { UNIFORM_BUFFER, TEXEL_BUFFER }
            """);
        write(root, "com/mojang/blaze3d/vertex/VertexFormat.java", """
            package com.mojang.blaze3d.vertex;
            public final class VertexFormat { public enum Mode { TRIANGLES } }
            """);
        write(root, "com/mojang/blaze3d/vertex/DefaultVertexFormat.java", """
            package com.mojang.blaze3d.vertex;
            public final class DefaultVertexFormat { public static final VertexFormat EMPTY = new VertexFormat(); }
            """);
        write(root, "com/mojang/blaze3d/vertex/VertexConsumer.java", """
            package com.mojang.blaze3d.vertex;
            public interface VertexConsumer { }
            """);
        write(root, "com/mojang/blaze3d/GpuFormat.java", """
            package com.mojang.blaze3d;
            public enum GpuFormat { RGBA8_UNORM }
            """);
        write(root, "com/mojang/blaze3d/textures/TextureFormat.java", """
            package com.mojang.blaze3d.textures;
            public enum TextureFormat { RGBA8, DEPTH32 }
            """);
        write(root, "com/mojang/blaze3d/systems/GpuDevice.java", """
            package com.mojang.blaze3d.systems;
            import java.nio.ByteBuffer;
            import java.util.function.Supplier;
            import com.mojang.blaze3d.buffers.GpuBuffer;
            import com.mojang.blaze3d.pipeline.*;
            public final class GpuDevice {
             public CommandEncoder createCommandEncoder() { return null; }
             public GpuBuffer createBuffer(Supplier<String> label, int usage, ByteBuffer data) { return null; }
             public CompiledRenderPipeline precompilePipeline(RenderPipeline pipeline) { return null; }
             public DeviceInfo getDeviceInfo() { return null; }
             public boolean isZZeroToOne() { return false; }
            }
            """);
        write(root, "com/mojang/blaze3d/systems/RenderSystem.java", """
            package com.mojang.blaze3d.systems;
            import com.mojang.blaze3d.pipeline.*;
            public final class RenderSystem {
             public static void assertOnRenderThread() { }
             public static GpuDevice getDevice() { return null; }
             public static SamplerCache getSamplerCache() { return null; }
             public static void bindDefaultUniforms(RenderPass pass) { }
            }
            """);
        write(root, "com/mojang/blaze3d/systems/SamplerCache.java", """
            package com.mojang.blaze3d.systems;
            import com.mojang.blaze3d.textures.*;
            public final class SamplerCache { public GpuSampler getClampToEdge(FilterMode mode) { return null; } }
            """);
        write(root, "com/mojang/blaze3d/pipeline/RenderTarget.java", """
            package com.mojang.blaze3d.pipeline;
            import com.mojang.blaze3d.textures.*;
            public class RenderTarget {
             public int width, height;
             public void destroyBuffers() { }
             public GpuTexture getColorTexture() { return null; }
             public GpuTexture getDepthTexture() { return null; }
             public GpuTextureView getColorTextureView() { return null; }
             public GpuTextureView getDepthTextureView() { return null; }
            }
            """);
        write(root, "com/mojang/blaze3d/textures/GpuTexture.java", """
            package com.mojang.blaze3d.textures;
            public abstract class GpuTexture {
                public abstract %s getFormat();
            }
            """.formatted(legacy ? "TextureFormat" : "com.mojang.blaze3d.GpuFormat"));
        write(root, "com/mojang/blaze3d/pipeline/TextureTarget.java", """
            package com.mojang.blaze3d.pipeline;
            public final class TextureTarget extends RenderTarget {
                public TextureTarget(String name, int width, int height, boolean depth%s) { }
            }
            """.formatted(legacy ? "" : ", com.mojang.blaze3d.GpuFormat format"));
        write(root, "com/mojang/blaze3d/systems/RenderPass.java", """
            package com.mojang.blaze3d.systems;
            import com.mojang.blaze3d.pipeline.RenderPipeline;
            import com.mojang.blaze3d.buffers.GpuBuffer;
            import com.mojang.blaze3d.textures.*;
            public final class RenderPass implements AutoCloseable {
                public void setPipeline(RenderPipeline pipeline) { }
                public void bindTexture(String name, GpuTextureView view, GpuSampler sampler) { }
                public void setUniform(String name, GpuBuffer buffer) { }
                public void draw(%s) { }
                public void close() { }
            }
            """.formatted(legacy ? "int firstVertex, int count" : "int count, int instances, int firstVertex, int firstInstance"));
        write(root, "com/mojang/blaze3d/systems/CommandEncoder.java", """
            package com.mojang.blaze3d.systems;
            import com.mojang.blaze3d.buffers.GpuBufferSlice;
            import com.mojang.blaze3d.textures.*;
            import java.nio.ByteBuffer;
            import java.util.function.Supplier;
            public final class CommandEncoder {
                public RenderPass createRenderPass(Supplier<String> name, GpuTextureView view, %s clear) { return null; }
                public void clearColorAndDepthTextures(GpuTexture color, %s clear, GpuTexture depth, double value) { }
                public void copyTextureToTexture(GpuTexture from, GpuTexture to, int mip, int sx, int sy, int dx, int dy, int width, int height) { }
                public void writeToBuffer(GpuBufferSlice slice, ByteBuffer data) { }
                %s
            }
            """.formatted(legacy ? "java.util.OptionalInt" : "java.util.Optional<org.joml.Vector4fc>",
                legacy ? "int" : "org.joml.Vector4fc",
                legacy ? "" : "public void submit() { }"));
        write(root, "net/minecraft/client/renderer/ProjectionMatrixBuffer.java", """
            package net.minecraft.client.renderer;
            public class ProjectionMatrixBuffer {
             public com.mojang.blaze3d.buffers.GpuBufferSlice getBuffer(org.joml.Matrix4f projection) { return null; }
            }
            """);
        write(root, "net/minecraft/client/renderer/ShapeRenderer.java", """
            package net.minecraft.client.renderer;
            public final class ShapeRenderer {
             public static void renderShape(com.mojang.blaze3d.vertex.PoseStack pose,
              com.mojang.blaze3d.vertex.VertexConsumer consumer, net.minecraft.world.phys.shapes.VoxelShape shape,
              double x, double y, double z, int color, float width) { }
            }
            """);
        write(root, "net/minecraft/client/renderer/chunk/ChunkSectionsToRender.java", """
            package net.minecraft.client.renderer.chunk;
            public class ChunkSectionsToRender { }
            """);
        write(root, "net/minecraft/client/renderer/LevelRenderer.java", """
            package net.minecraft.client.renderer;
            import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
            import com.mojang.blaze3d.buffers.GpuBufferSlice;
            import net.minecraft.client.DeltaTracker;
            import net.minecraft.client.renderer.state.level.CameraRenderState;
            import org.joml.Matrix4fc;
            import org.joml.Vector4f;
            public class LevelRenderer {
                public void resize(int width, int height) { }
                public void %s(GraphicsResourceAllocator allocator, DeltaTracker tracker,
                    boolean outline, CameraRenderState camera, Matrix4fc view,
                    GpuBufferSlice fog, Vector4f clear, boolean first%s) { }
            }
            """.formatted(legacy ? "renderLevel" : "render",
                legacy ? ", net.minecraft.client.renderer.chunk.ChunkSectionsToRender sections" : ""));
        write(root, "com/mojang/blaze3d/pipeline/BindGroupLayout.java", """
            package com.mojang.blaze3d.pipeline;
            import com.mojang.blaze3d.shaders.UniformType;
            public final class BindGroupLayout {
                public static Builder builder() { return new Builder(); }
                public static class Builder {
                    public Builder withUniform(String name, UniformType type) { return this; }
                    public Builder withSampler(String name) { return this; }
                    public BindGroupLayout build() { return new BindGroupLayout(); }
                }
            }
            """);
    }

    private void writeLogicalServerStubs(final Path root) {
        write(root, "net/minecraft/network/chat/Component.java", """
            package net.minecraft.network.chat;
            public interface Component {
                static MutableComponent empty() { return new MutableComponent(); }
                static MutableComponent translatable(String key, Object... arguments) {
                    return new MutableComponent();
                }
            }
            """);
        write(root, "net/minecraft/network/chat/MutableComponent.java", """
            package net.minecraft.network.chat;
            public final class MutableComponent implements Component {
                public MutableComponent append(String value) { return this; }
                public MutableComponent append(Component value) { return this; }
            }
            """);
        write(root, "it/unimi/dsi/fastutil/longs/LongSet.java", """
            package it.unimi.dsi.fastutil.longs;
            public interface LongSet {
                int size();
                long[] toLongArray();
                boolean remove(long value);
            }
            """);
        write(root, "net/minecraft/util/Mth.java", """
            package net.minecraft.util;
            public final class Mth {
                public static int floor(float value) { return (int) Math.floor(value); }
            }
            """);
        write(root, "net/minecraft/world/level/ChunkPos.java", """
            package net.minecraft.world.level;
            public record ChunkPos(int x, int z) {
                public long pack() { return (x & 0xFFFFFFFFL) | ((z & 0xFFFFFFFFL) << 32); }
            }
            """);
        write(root, "net/minecraft/world/level/chunk/LevelChunk.java", """
            package net.minecraft.world.level.chunk;
            import net.minecraft.world.level.ChunkPos;
            public class LevelChunk {
                public ChunkPos getPos() { return null; }
                public LevelChunkSection[] getSections() { return null; }
            }
            """);
        write(root, "net/minecraft/world/level/chunk/LevelChunkSection.java", """
            package net.minecraft.world.level.chunk;
            import net.minecraft.network.FriendlyByteBuf;
            public class LevelChunkSection {
                public LevelChunkSection copy() { return null; }
                public int getSerializedSize() { return 0; }
                public void write(FriendlyByteBuf target) { }
            }
            """);
        write(root, "net/minecraft/network/FriendlyByteBuf.java", """
            package net.minecraft.network;
            import io.netty.buffer.ByteBuf;
            public class FriendlyByteBuf {
                public FriendlyByteBuf(ByteBuf delegate) { }
                public FriendlyByteBuf writeBytes(byte[] source) { return this; }
                public int writerIndex() { return 0; }
                public int capacity() { return 0; }
            }
            """);
        write(root, "io/netty/buffer/ByteBuf.java", """
            package io.netty.buffer;
            public class ByteBuf {
                public ByteBuf clear() { return this; }
            }
            """);
        write(root, "io/netty/buffer/Unpooled.java", """
            package io.netty.buffer;
            public final class Unpooled {
                public static ByteBuf wrappedBuffer(byte[] bytes) { return null; }
            }
            """);
        write(root, "net/minecraft/server/level/ChunkMap.java", """
            package net.minecraft.server.level;
            import net.minecraft.world.level.chunk.LevelChunk;
            public class ChunkMap {
                public LevelChunk getChunkToSend(long position) { return null; }
            }
            """);
    }

    private static void write(final Path root, final String relativePath, final String content) {
        Path target = root.resolve(relativePath).normalize();
        if (!target.startsWith(root.normalize())) {
            throw new PatcherException("Overlay stub path escapes its root: " + relativePath);
        }
        try {
            Files.createDirectories(target.getParent());
            Files.writeString(target, content);
        } catch (IOException exception) {
            throw new PatcherException("Failed to write overlay compiler stub " + target, exception);
        }
    }

}
