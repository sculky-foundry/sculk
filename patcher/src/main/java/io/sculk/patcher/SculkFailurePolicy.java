package io.sculk.patcher;

import java.util.Objects;

public final class SculkFailurePolicy {
    private SculkFailurePolicy() {
    }

    public static RuntimeException propagate(
        final Throwable failure,
        final String checkedFailureMessage
    ) {
        Objects.requireNonNull(failure, "failure");
        if (failure instanceof Error error) {
            throw error;
        }
        if (failure instanceof RuntimeException runtimeException) {
            return runtimeException;
        }
        return new PatcherException(checkedFailureMessage, failure);
    }

    public static Throwable attach(
        final Throwable primary,
        final Throwable cleanupFailure
    ) {
        Objects.requireNonNull(cleanupFailure, "cleanupFailure");
        if (primary == null) {
            return cleanupFailure;
        }
        if (primary != cleanupFailure) {
            primary.addSuppressed(cleanupFailure);
        }
        return primary;
    }

    public static void restoreInterrupt(final Throwable failure) {
        if (failure instanceof InterruptedException) {
            Thread.currentThread().interrupt();
        }
    }
}
