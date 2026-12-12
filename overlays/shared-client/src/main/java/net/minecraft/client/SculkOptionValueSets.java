package net.minecraft.client;

import com.mojang.serialization.Codec;
import java.util.Optional;
import net.minecraft.network.chat.Component;

public final class SculkOptionValueSets {
    private static final double FULL_BRIGHT_VALUE = 1.01D;
    private static final double FULL_BRIGHT_MINIMUM = 1.005D;
    private static final double FULL_BRIGHT_SLIDER_THRESHOLD = 0.999999D;
    private static final double VANILLA_BRIGHT_SLIDER_VALUE = 0.99D;
    private static final float FULL_BRIGHT_EFFECTIVE_VALUE = 16.0F;

    private static final OptionInstance.SliderableValueSet<Double> ROUNDED_SOUND_VALUE_SET = new RoundedSoundValueSet();
    private static final OptionInstance.SliderableValueSet<Double> FULL_BRIGHT_GAMMA_VALUE_SET = new GammaFullBrightValueSet();

    private SculkOptionValueSets() {
    }

    public static OptionInstance.ValueSet<Double> roundedSoundUnitDouble() {
        return ROUNDED_SOUND_VALUE_SET;
    }

    public static OptionInstance.ValueSet<Double> fullBrightGammaUnitDouble() {
        return FULL_BRIGHT_GAMMA_VALUE_SET;
    }

    public static OptionInstance.TooltipSupplier<Double> brightnessTooltip() {
        return OptionInstance.cachedConstantTooltip(Component.translatable("sculk.options.brightness.tooltip"));
    }

    public static OptionInstance.TooltipSupplier<Integer> renderDistanceTooltip() {
        return OptionInstance.cachedConstantTooltip(Component.translatable("sculk.options.renderDistance.tooltip"));
    }

    public static OptionInstance.TooltipSupplier<Integer> simulationDistanceTooltip() {
        return OptionInstance.cachedConstantTooltip(Component.translatable("sculk.options.simulationDistance.tooltip"));
    }

    public static Component gammaValueLabel(final Component caption, final int progressValueToDisplay) {
        if (progressValueToDisplay >= 101) {
            return Options.genericValueLabel(caption, Component.literal("Maximum"));
        }

        return Options.genericValueLabel(caption, progressValueToDisplay);
    }

    public static float gammaEffectiveFloat(final Double value) {
        if (isFullBrightValue(value)) {
            return FULL_BRIGHT_EFFECTIVE_VALUE;
        }

        return value == null ? 0.0F : value.floatValue();
    }

    public static double roundAudioForTests(final double value) {
        return roundTwoPlaces(value);
    }

    public static boolean isFullBrightValueForTests(final double value) {
        return isFullBrightValue(Double.valueOf(value));
    }

    private static boolean isFullBrightValue(final Double value) {
        return value != null && value.doubleValue() >= FULL_BRIGHT_MINIMUM;
    }

    private static double clamp(final double value, final double minimum, final double maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    private static double roundTwoPlaces(final double value) {
        return Math.round(value * 100.0D) / 100.0D;
    }

    private static final class RoundedSoundValueSet implements OptionInstance.SliderableValueSet<Double> {
        @Override
        public Optional<Double> validateValue(final Double value) {
            if (value == null || value.doubleValue() < 0.0D || value.doubleValue() > 1.0D) {
                return Optional.empty();
            }

            return Optional.of(Double.valueOf(roundTwoPlaces(value.doubleValue())));
        }

        @Override
        public double toSliderValue(final Double value) {
            return clamp(value == null ? 0.0D : value.doubleValue(), 0.0D, 1.0D);
        }

        @Override
        public Double fromSliderValue(final double value) {
            return Double.valueOf(roundTwoPlaces(clamp(value, 0.0D, 1.0D)));
        }

        @Override
        public Codec<Double> codec() {
            return Codec.doubleRange(0.0D, 1.0D);
        }
    }

    private static final class GammaFullBrightValueSet implements OptionInstance.SliderableValueSet<Double> {
        @Override
        public Optional<Double> validateValue(final Double value) {
            if (value == null || value.doubleValue() < 0.0D || value.doubleValue() > FULL_BRIGHT_VALUE) {
                return Optional.empty();
            }

            if (isFullBrightValue(value)) {
                return Optional.of(Double.valueOf(FULL_BRIGHT_VALUE));
            }

            return Optional.of(value);
        }

        @Override
        public double toSliderValue(final Double value) {
            if (isFullBrightValue(value)) {
                return 1.0D;
            }

            double candidate = value == null ? 0.0D : value.doubleValue();
            return clamp(candidate, 0.0D, 1.0D) * VANILLA_BRIGHT_SLIDER_VALUE;
        }

        @Override
        public Double fromSliderValue(final double value) {
            double sliderValue = clamp(value, 0.0D, 1.0D);
            if (sliderValue >= FULL_BRIGHT_SLIDER_THRESHOLD) {
                return Double.valueOf(FULL_BRIGHT_VALUE);
            }

            return Double.valueOf(Math.min(sliderValue / VANILLA_BRIGHT_SLIDER_VALUE, 1.0D));
        }

        @Override
        public Codec<Double> codec() {
            return Codec.doubleRange(0.0D, FULL_BRIGHT_VALUE);
        }
    }
}
