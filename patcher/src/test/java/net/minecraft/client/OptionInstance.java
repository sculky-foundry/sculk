package net.minecraft.client;

import com.mojang.serialization.Codec;
import java.util.Optional;

public final class OptionInstance {
    private OptionInstance() {
    }

    public interface ValueSet<T> {
        Optional<T> validateValue(T value);

        Codec<T> codec();
    }

    public interface SliderableValueSet<T> extends ValueSet<T> {
        double toSliderValue(T value);

        T fromSliderValue(double value);
    }
}
