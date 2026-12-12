package io.sculk.patcher.launcher;

import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.manifest.SupportedVersions;
import java.io.IOException;
import java.util.function.BooleanSupplier;

/** Cross-module test fixture; no change to the production launcher API. */
public final class LauncherFixtureFactory {
    private LauncherFixtureFactory() { }

    public static LauncherProfileInstaller create(
        SupportedVersions versions, WorkspacePathValidator validator, BooleanSupplier failPublication
    ) {
        return new LauncherProfileInstaller(versions, validator, () -> { }, stage -> {
            if (failPublication.getAsBoolean() && stage == LauncherInstallTransactionStage.PROFILE_PUBLISHED) {
                throw new IOException("controlled profile publication failure");
            }
        });
    }
}
