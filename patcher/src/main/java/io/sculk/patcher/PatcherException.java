package io.sculk.patcher;

public class PatcherException extends RuntimeException {
    public PatcherException(final String message) {
        super(message);
    }

    public PatcherException(final String message, final Throwable cause) {
        super(message, cause);
    }
}
