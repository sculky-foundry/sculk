package io.sculk.overlay.client.render;

import java.util.Objects;

public record SculkRenderFeatureDecision(
    SculkRenderFeature feature,
    SculkRenderFeatureState state
) {
    public SculkRenderFeatureDecision {
        feature = Objects.requireNonNull(feature, "feature");
        state = Objects.requireNonNull(state, "state");
    }

    public boolean permitsUse() {
        return this.state.permitsUse();
    }

    public boolean experimental() {
        return this.state == SculkRenderFeatureState.EXPERIMENTAL;
    }

    public boolean runIfPermitted(final Runnable action) {
        Objects.requireNonNull(action, "action");
        if (!permitsUse()) {
            return false;
        }
        action.run();
        return true;
    }
}
