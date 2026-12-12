package io.sculk.patcher.server;

import java.io.IOException;

@FunctionalInterface
interface ServerInstallTransactionObserver {
    ServerInstallTransactionObserver NONE = stage -> { };

    void after(ServerInstallTransactionStage stage) throws IOException;
}
