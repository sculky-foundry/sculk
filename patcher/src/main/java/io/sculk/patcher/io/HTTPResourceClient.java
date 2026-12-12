package io.sculk.patcher.io;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;

public interface HTTPResourceClient {
    String getString(URI uri) throws IOException, InterruptedException;

    void downloadTo(URI uri, Path destination) throws IOException, InterruptedException;
}
