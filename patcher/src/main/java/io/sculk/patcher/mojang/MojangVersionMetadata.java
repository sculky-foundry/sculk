package io.sculk.patcher.mojang;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeSide;
import java.util.Map;

public record MojangVersionMetadata(String id, String type, Map<RuntimeSide, DownloadDescriptor> downloads) {
    public MojangVersionMetadata {
        downloads = Map.copyOf(downloads);
    }

    public DownloadDescriptor requireDownload(final RuntimeSide side) {
        DownloadDescriptor descriptor = this.downloads.get(side);
        if (descriptor == null) {
            throw new PatcherException("Mojang metadata for " + this.id + " does not provide " + side.id() + " download");
        }

        return descriptor;
    }
}
