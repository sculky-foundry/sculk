package io.sculk.patcher;

import java.util.Locale;

public enum RuntimeSide {
    CLIENT,
    SERVER;

    public static RuntimeSide parse(final String value) {
        return switch (value.toLowerCase(Locale.ROOT)) {
            case "client" -> CLIENT;
            case "server" -> SERVER;
            default -> throw new IllegalArgumentException("Unsupported runtime side: " + value);
        };
    }

    public String id() {
        return this.name().toLowerCase(Locale.ROOT);
    }
}
