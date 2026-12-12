package io.sculk.patcher.adapter;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.json.JSONValue;
import io.sculk.patcher.json.JSONWriter;
import io.sculk.patcher.manifest.SupportedVersion;
import io.sculk.patcher.manifest.SupportedVersions;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class MinecraftCompatibilityMatrixWriter {
    public String render(
        final SupportedVersions supportedVersions,
        final ExactMinecraftAdapterCatalog catalog
    ) {
        Map<String, Boolean> stableByVersion = new LinkedHashMap<>();
        for (SupportedVersion version : supportedVersions.versions()) {
            stableByVersion.put(version.id(), version.releaseOnly());
        }
        List<JSONValue> rows = new ArrayList<>();
        for (ExactMinecraftAdapter adapter : catalog.adapters()) {
            Boolean stable = stableByVersion.get(adapter.identity().minecraftVersion());
            if (stable == null) {
                throw new PatcherException(
                    "Exact adapter references a version absent from supported versions: "
                        + adapter.identity().minecraftVersion()
                );
            }
            Map<String, JSONValue> row = new LinkedHashMap<>();
            row.put("identity", ExactMinecraftAdapter.identityJson(adapter.identity()));
            row.put("channel", ExactMinecraftAdapter.string(stable ? "stable" : "preview"));
            row.put("adapterFingerprintSha256", ExactMinecraftAdapter.string(adapter.fingerprintSha256()));
            row.put("artifact", ExactMinecraftAdapter.artifactJson(adapter.artifact()));
            row.put("capabilities", ExactMinecraftAdapter.strings(adapter.capabilities()));
            row.put("render", ExactMinecraftAdapter.renderJson(adapter.render()));
            row.put("overlayAbi", ExactMinecraftAdapter.overlayAbiJson(adapter.overlayAbi()));
            row.put("overlaySourceRoots", ExactMinecraftAdapter.strings(adapter.overlaySourceRoots().stream()
                .map(path -> path.toString().replace('\\', '/'))
                .toList()));
            row.put("resolvedPatchContractSha256", ExactMinecraftAdapter.string(
                adapter.resolvedPatchContractSha256()
            ));
            row.put("patchContractSummary", ExactMinecraftAdapter.patchContractSummaryJson(
                adapter.patchContractSummary()
            ));
            rows.add(new JSONValue.JSONObject(row));
        }
        Map<String, JSONValue> root = new LinkedHashMap<>();
        root.put("schemaVersion", new JSONValue.JSONNumber("1"));
        root.put("generatedFrom", ExactMinecraftAdapter.string("exact-minecraft-adapters"));
        root.put("adapters", new JSONValue.JSONArray(rows));
        return JSONWriter.write(new JSONValue.JSONObject(root));
    }

    public void write(
        final Path output,
        final SupportedVersions supportedVersions,
        final ExactMinecraftAdapterCatalog catalog
    ) {
        try {
            Files.createDirectories(output.toAbsolutePath().normalize().getParent());
            Files.writeString(
                output,
                this.render(supportedVersions, catalog),
                StandardCharsets.UTF_8
            );
        } catch (IOException exception) {
            throw new PatcherException("Failed to write Minecraft compatibility matrix " + output, exception);
        }
    }
}
