package io.sculk.patcher.adapter;

import java.util.Locale;

public enum CapabilityState {
    SUPPORTED("supported"),
    EXPERIMENTAL("experimental"),
    UNSUPPORTED("unsupported");

    private final String id;

    CapabilityState(final String id) {
        this.id = id;
    }

    public static CapabilityState parse(final String value) {
        for (CapabilityState state : values()) {
            if (state.id.equals(value.toLowerCase(Locale.ROOT))) {
                return state;
            }
        }
        throw new IllegalArgumentException("Unsupported exact-adapter capability state: " + value);
    }

    public String id() {
        return this.id;
    }

    public boolean active() {
        return this != UNSUPPORTED;
    }
}
