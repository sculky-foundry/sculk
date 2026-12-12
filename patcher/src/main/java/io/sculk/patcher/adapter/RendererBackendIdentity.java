package io.sculk.patcher.adapter;

import io.sculk.patcher.PatcherException;
import java.util.Locale;

public record RendererBackendIdentity(String id) {
    public static final RendererBackendIdentity UNKNOWN = new RendererBackendIdentity("unknown");
    public static final RendererBackendIdentity NONE = new RendererBackendIdentity("none");

    public RendererBackendIdentity {
        id = id.toLowerCase(Locale.ROOT);
        if (!id.equals("unknown") && !id.equals("none") && !id.matches("known:[a-z0-9][a-z0-9._-]{0,63}")) {
            throw new PatcherException(
                "Renderer backend identity must be unknown, none, or a conservative known:<stable-id> value: " + id
            );
        }
    }

    public static RendererBackendIdentity parse(final String value) {
        return new RendererBackendIdentity(value);
    }

    public boolean isNone() {
        return this.id.equals("none");
    }
}
