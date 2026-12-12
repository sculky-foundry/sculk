package io.sculk.patcher.mojang;

import io.sculk.patcher.PatcherException;
import java.net.URI;
import java.util.List;

public record MojangVersionManifest(List<Entry> versions) {
    public MojangVersionManifest {
        versions = List.copyOf(versions);
    }

    public Entry requireVersion(final String versionId) {
        return this.versions.stream()
            .filter(version -> version.id().equals(versionId))
            .findFirst()
            .orElseThrow(() -> new PatcherException("Mojang version manifest does not contain version: " + versionId));
    }

    public record Entry(String id, String type, URI url, String sha1) {
    }
}
