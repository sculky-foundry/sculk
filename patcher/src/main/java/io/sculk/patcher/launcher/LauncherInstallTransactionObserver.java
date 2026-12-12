package io.sculk.patcher.launcher;

import java.io.IOException;

@FunctionalInterface
interface LauncherInstallTransactionObserver {
    LauncherInstallTransactionObserver NONE = ignored -> { };

    void after(LauncherInstallTransactionStage stage) throws IOException;
}
