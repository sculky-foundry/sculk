package io.sculk.patcher.release;

import io.sculk.patcher.PatcherException;
import java.util.Locale;

public enum ReleaseStatus {
    UNSUPPORTED,
    DISCOVERED,
    DOWNLOADED,
    INSPECTED,
    BUILDS,
    BOOTS,
    VALIDATED;

    public static ReleaseStatus parse(final String value) {
        try {
            return ReleaseStatus.valueOf(value.trim().replace('-', '_').toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new PatcherException("Unsupported Sculk support status: " + value, exception);
        }
    }

    public String id() {
        return this.name().toLowerCase(Locale.ROOT);
    }

    public boolean isAtLeast(final ReleaseStatus minimum) {
        return this.ordinal() >= minimum.ordinal();
    }
}
