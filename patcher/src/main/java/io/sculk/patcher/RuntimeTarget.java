package io.sculk.patcher;

import java.util.Locale;

public enum RuntimeTarget {
    CLIENT("client", RuntimeSide.CLIENT),
    SERVER("server", RuntimeSide.SERVER);

    private final String id;
    private final RuntimeSide mojangSide;

    RuntimeTarget(final String id, final RuntimeSide mojangSide) {
        this.id = id;
        this.mojangSide = mojangSide;
    }

    public static RuntimeTarget parse(final String value) {
        return switch (value.toLowerCase(Locale.ROOT)) {
            case "client" -> CLIENT;
            case "server" -> SERVER;
            default -> throw new IllegalArgumentException("Unsupported Sculk runtime target: " + value);
        };
    }

    public String id() {
        return this.id;
    }

    public RuntimeSide mojangSide() {
        return this.mojangSide;
    }
}
