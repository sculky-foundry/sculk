package io.sculk.patcher.assets;

import java.nio.file.Path;

/** A package member held in memory, never an extracted source file. */
public record AssetResource(Path archive, String entry, byte[] bytes) {
    public AssetResource {
        bytes = bytes.clone();
    }

    @Override public byte[] bytes() { return bytes.clone(); }

    @Override public String toString() { return archive + "!/" + entry; }
}
