package io.sculk.patcher.mojang;

import java.io.IOException;

public interface VersionMetadataResolver {
    MojangVersionMetadata resolve(String versionId, boolean experimentalMode) throws IOException, InterruptedException;
}
