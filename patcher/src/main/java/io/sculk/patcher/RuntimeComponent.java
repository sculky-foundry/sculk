package io.sculk.patcher;

import java.util.List;
import java.util.Locale;

public enum RuntimeComponent {
    CLIENT_FRONTEND("client-frontend", RuntimeTarget.CLIENT),
    INTEGRATED_LOGICAL_SERVER("integrated-logical-server", RuntimeTarget.CLIENT),
    DEDICATED_LOGICAL_SERVER("dedicated-logical-server", RuntimeTarget.SERVER);

    private final String id;
    private final RuntimeTarget target;

    RuntimeComponent(final String id, final RuntimeTarget target) {
        this.id = id;
        this.target = target;
    }

    public static RuntimeComponent parse(final String value) {
        return switch (value.toLowerCase(Locale.ROOT)) {
            case "client-frontend" -> CLIENT_FRONTEND;
            case "integrated-logical-server" -> INTEGRATED_LOGICAL_SERVER;
            case "dedicated-logical-server" -> DEDICATED_LOGICAL_SERVER;
            default -> throw new IllegalArgumentException("Unsupported Sculk runtime component: " + value);
        };
    }

    public static List<RuntimeComponent> requiredFor(final RuntimeTarget target) {
        return switch (target) {
            case CLIENT -> List.of(CLIENT_FRONTEND, INTEGRATED_LOGICAL_SERVER);
            case SERVER -> List.of(DEDICATED_LOGICAL_SERVER);
        };
    }

    public String id() {
        return this.id;
    }

    public RuntimeTarget target() {
        return this.target;
    }
}
