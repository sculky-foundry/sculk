package io.sculk.patcher.mojang;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeSide;
import io.sculk.patcher.io.HTTPResourceClient;
import io.sculk.patcher.json.JSONParser;
import io.sculk.patcher.json.JSONValue;
import java.io.IOException;
import java.net.URI;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

public final class MojangManifestClient implements VersionMetadataResolver {
    public static final URI VERSION_MANIFEST_V2 = URI.create("https://piston-meta.mojang.com/mc/game/version_manifest_v2.json");

    private final HTTPResourceClient httpClient;

    public MojangManifestClient(final HTTPResourceClient httpClient) {
        this.httpClient = httpClient;
    }

    public MojangVersionManifest fetchVersionManifest() throws IOException, InterruptedException {
        JSONValue.JSONObject root = JSONParser.parse(this.httpClient.getString(VERSION_MANIFEST_V2)).asObject();
        List<MojangVersionManifest.Entry> versions = root.requiredArray("versions").values().stream()
            .map(JSONValue::asObject)
            .map(object -> new MojangVersionManifest.Entry(
                object.requiredString("id"),
                object.requiredString("type"),
                URI.create(object.requiredString("url")),
                object.optional("sha1").map(JSONValue::asString).orElse("")
            ))
            .toList();
        return new MojangVersionManifest(versions);
    }

    @Override
    public MojangVersionMetadata resolve(final String versionId, final boolean experimentalMode) throws IOException, InterruptedException {
        MojangVersionManifest.Entry entry = this.fetchVersionManifest().requireVersion(versionId);
        if (!experimentalMode && !"release".equals(entry.type())) {
            throw new PatcherException("Minecraft " + versionId + " is a " + entry.type() + " version. Use --experimental to continue.");
        }

        JSONValue.JSONObject root = JSONParser.parse(this.httpClient.getString(entry.url())).asObject();
        String metadataType = root.requiredString("type");
        if (!experimentalMode && !"release".equals(metadataType)) {
            throw new PatcherException("Minecraft " + versionId + " metadata is not a release. Use --experimental to continue.");
        }

        return new MojangVersionMetadata(root.requiredString("id"), metadataType, this.readDownloads(root.requiredObject("downloads")));
    }

    private Map<RuntimeSide, DownloadDescriptor> readDownloads(final JSONValue.JSONObject downloads) {
        Map<RuntimeSide, DownloadDescriptor> descriptors = new EnumMap<>(RuntimeSide.class);
        for (RuntimeSide side : RuntimeSide.values()) {
            downloads.optional(side.id()).ifPresent(value -> descriptors.put(side, this.readDownload(value.asObject())));
        }

        return descriptors;
    }

    private DownloadDescriptor readDownload(final JSONValue.JSONObject object) {
        String sha1 = object.requiredString("sha1");
        if (sha1.isBlank()) {
            throw new PatcherException("Mojang metadata download is missing SHA-1");
        }

        return new DownloadDescriptor(
            URI.create(object.requiredString("url")),
            sha1,
            object.requiredLong("size")
        );
    }
}
