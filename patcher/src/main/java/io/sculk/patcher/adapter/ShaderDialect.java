package io.sculk.patcher.adapter;

import java.util.Locale;

public enum ShaderDialect {
    GLSL_150("glsl-150"),
    GLSL_330("glsl-330");

    private final String id;

    ShaderDialect(final String id) {
        this.id = id;
    }

    public static ShaderDialect parse(final String value) {
        for (ShaderDialect dialect : values()) {
            if (dialect.id.equals(value.toLowerCase(Locale.ROOT))) {
                return dialect;
            }
        }
        throw new IllegalArgumentException("Unsupported exact-adapter shader dialect: " + value);
    }

    public String id() {
        return this.id;
    }
}
