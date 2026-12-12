package io.sculk.patcher.manifest;

import io.sculk.patcher.PatcherException;

public final class UnsupportedVersionException extends PatcherException {
    public UnsupportedVersionException(final String message) {
        super(message);
    }
}
