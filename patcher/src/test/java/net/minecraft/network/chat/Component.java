package net.minecraft.network.chat;

public interface Component {
    public static MutableComponent empty() {
        return null;
    }

    public static MutableComponent literal(final String value) {
        return null;
    }

    public static MutableComponent translatable(final String key, final Object... arguments) {
        return null;
    }
}
