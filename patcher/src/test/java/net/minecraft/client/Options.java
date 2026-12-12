package net.minecraft.client;

import net.minecraft.network.chat.Component;

public final class Options {
    private Options() {
    }

    public static Component genericValueLabel(final Component caption, final int value) {
        return Component.literal(caption + ": " + value);
    }

    public static Component genericValueLabel(final Component caption, final Component value) {
        return Component.literal(caption + ": " + value);
    }
}
