package io.sculk.patcher.manifest;

import io.sculk.patcher.PatcherException;
import java.util.Locale;

public enum InstallerStatus {
    DISCOVERED,
    SUPPORTED,
    RECOMMENDED;

    public static InstallerStatus parse(final String value) {
        try {
            return InstallerStatus.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (NullPointerException | IllegalArgumentException exception) {
            throw new PatcherException("Unsupported installer status: " + value, exception);
        }
    }

    public boolean supportedStableCandidate() {
        return this == SUPPORTED || this == RECOMMENDED;
    }

    public String id() {
        return this.name().toLowerCase(Locale.ROOT);
    }
}
