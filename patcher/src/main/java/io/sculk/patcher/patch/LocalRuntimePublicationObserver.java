package io.sculk.patcher.patch;

import java.io.IOException;

@FunctionalInterface
interface LocalRuntimePublicationObserver {
    LocalRuntimePublicationObserver NONE = stage -> { };

    void after(LocalRuntimePublicationStage stage) throws IOException;
}
