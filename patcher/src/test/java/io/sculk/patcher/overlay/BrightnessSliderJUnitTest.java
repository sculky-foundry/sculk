package io.sculk.patcher.overlay;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class BrightnessSliderJUnitTest {
    @TempDir Path root;

    @Test
    void sliderCanSelectNinetyNineBrightAndMaximumIndependently() throws Exception {
        var fixtures = Map.of(
            "com/mojang/serialization/Codec.java", """
                package com.mojang.serialization;
                public interface Codec<T> {
                    static Codec<Double> doubleRange(double min, double max) { return null; }
                }
                """,
            "net/minecraft/client/OptionInstance.java", """
                package net.minecraft.client;
                import com.mojang.serialization.Codec;
                import java.util.Optional;
                import net.minecraft.network.chat.Component;
                public final class OptionInstance {
                    public interface TooltipSupplier<T> { Component apply(T value); }
                    public static <T> TooltipSupplier<T> cachedConstantTooltip(Component text) {
                        return value -> text;
                    }
                    public interface ValueSet<T> {
                        Optional<T> validateValue(T value);
                        Codec<T> codec();
                    }
                    public interface SliderableValueSet<T> extends ValueSet<T> {
                        double toSliderValue(T value);
                        T fromSliderValue(double position);
                    }
                }
                """,
            "net/minecraft/client/Options.java", """
                package net.minecraft.client;
                import net.minecraft.network.chat.Component;
                public final class Options {
                    public static Component genericValueLabel(Component caption, int value) {
                        return Component.literal(Integer.toString(value));
                    }
                    public static Component genericValueLabel(Component caption, Component value) { return value; }
                }
                """,
            "net/minecraft/network/chat/Component.java", """
                package net.minecraft.network.chat;
                public record Component(String text) {
                    public static Component literal(String value) { return new Component(value); }
                    public static Component translatable(String key) { return new Component(key); }
                }
                """
        );
        Path classes = Files.createDirectory(this.root.resolve("classes"));
        List<String> arguments = new ArrayList<>(List.of("-d", classes.toString(), Path.of(
            "overlays/shared-client/src/main/java/net/minecraft/client/SculkOptionValueSets.java").toString()));
        for (var fixture : fixtures.entrySet()) {
            Path file = this.root.resolve(fixture.getKey());
            Files.createDirectories(file.getParent());
            Files.writeString(file, fixture.getValue());
            arguments.add(file.toString());
        }
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, arguments.toArray(String[]::new)));

        try (var loader = new URLClassLoader(new URL[] { classes.toUri().toURL() }, ClassLoader.getPlatformClassLoader())) {
            Class<?> helper = loader.loadClass("net.minecraft.client.SculkOptionValueSets");
            Class<?> valueSet = loader.loadClass("net.minecraft.client.OptionInstance$SliderableValueSet");
            Class<?> component = loader.loadClass("net.minecraft.network.chat.Component");
            var toSlider = valueSet.getMethod("toSliderValue", Object.class);
            var fromSlider = valueSet.getMethod("fromSliderValue", double.class);
            var label = helper.getMethod("gammaValueLabel", component, int.class);
            var renderGamma = helper.getMethod("gammaEffectiveFloat", Double.class);
            var text = component.getMethod("text");
            Object slider = helper.getMethod("fullBrightGammaUnitDouble").invoke(null);

            double ninetyNine = (double) fromSlider.invoke(slider, toSlider.invoke(slider, 0.99D));
            double bright = (double) fromSlider.invoke(slider, toSlider.invoke(slider, 1.0D));
            double maximum = (double) fromSlider.invoke(slider, 1.0D);
            assertEquals(0.99D, ninetyNine, 1e-12);
            assertEquals(1.0D, bright);
            assertEquals(1.01D, maximum);
            assertEquals("99", text.invoke(label.invoke(null, null, (int) (ninetyNine * 100.0D))));
            assertEquals("Maximum", text.invoke(label.invoke(null, null, (int) (maximum * 100.0D))));
            assertEquals(0.99F, (float) renderGamma.invoke(null, ninetyNine));
            assertEquals(16.0F, (float) renderGamma.invoke(null, maximum));

            Class<?> tooltipSupplier = loader.loadClass("net.minecraft.client.OptionInstance$TooltipSupplier");
            Object tooltip = helper.getMethod("brightnessTooltip").invoke(null);
            assertEquals("sculk.options.brightness.tooltip",
                text.invoke(tooltipSupplier.getMethod("apply", Object.class).invoke(tooltip, maximum)));
        }
    }
}
