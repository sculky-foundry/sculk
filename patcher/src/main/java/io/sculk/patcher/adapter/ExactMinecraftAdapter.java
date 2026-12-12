package io.sculk.patcher.adapter;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeComponent;
import io.sculk.patcher.json.JSONValue;
import io.sculk.patcher.json.JSONWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

public record ExactMinecraftAdapter(
    ExactMinecraftAdapterIdentity identity,
    ExactMinecraftAdapterArtifact artifact,
    List<String> capabilities,
    RenderCapabilities render,
    OverlayABI overlayAbi,
    List<Path> overlaySourceRoots,
    String resolvedPatchContractSha256,
    ResolvedPatchContractSummary patchContractSummary
) {
    public ExactMinecraftAdapter {
        capabilities = List.copyOf(capabilities);
        if (capabilities.isEmpty() || capabilities.stream().anyMatch(String::isBlank)
            || new LinkedHashSet<>(capabilities).size() != capabilities.size()) {
            throw new PatcherException("Exact adapter capabilities must be unique and non-blank");
        }
        overlaySourceRoots = List.copyOf(overlaySourceRoots);
        if (overlaySourceRoots.isEmpty() || new LinkedHashSet<>(overlaySourceRoots).size() != overlaySourceRoots.size()) {
            throw new PatcherException("Exact adapter overlay source roots must be non-empty and unique");
        }
        if (!resolvedPatchContractSha256.matches("[0-9a-f]{64}")) {
            throw new PatcherException("Exact adapter resolved patch-contract SHA-256 is invalid");
        }
        if (identity.component() != RuntimeComponent.CLIENT_FRONTEND) {
            if (render.rendererApi() != RendererAPI.NONE || !overlayAbi.isNone()) {
                throw new PatcherException(
                    "Logical-server exact adapters cannot declare client renderer or overlay ABI capabilities"
                );
            }
        }
    }

    public String fingerprintSha256() {
        return ResolvedPatchContractFingerprint.sha256(
            JSONWriter.writeCompact(this.fingerprintJson()).getBytes(StandardCharsets.UTF_8)
        );
    }

    JSONValue.JSONObject fingerprintJson() {
        Map<String, JSONValue> root = new LinkedHashMap<>();
        root.put("identity", identityJson(this.identity));
        root.put("artifact", artifactJson(this.artifact));
        root.put("capabilities", strings(this.capabilities.stream().sorted().toList()));
        root.put("render", renderJson(this.render));
        root.put("overlayAbi", overlayAbiJson(this.overlayAbi));
        root.put("overlaySourceRoots", strings(this.overlaySourceRoots.stream()
            .map(path -> path.toString().replace('\\', '/'))
            .toList()));
        root.put("resolvedPatchContractSha256", string(this.resolvedPatchContractSha256));
        root.put("patchContractSummary", patchContractSummaryJson(this.patchContractSummary));
        return new JSONValue.JSONObject(root);
    }

    static JSONValue.JSONObject identityJson(final ExactMinecraftAdapterIdentity identity) {
        Map<String, JSONValue> values = new LinkedHashMap<>();
        values.put("minecraftVersion", string(identity.minecraftVersion()));
        values.put("officialSourceVersion", string(identity.officialSourceVersion()));
        values.put("target", string(identity.target().id()));
        values.put("component", string(identity.component().id()));
        values.put("side", string(identity.side().id()));
        return new JSONValue.JSONObject(values);
    }

    static JSONValue.JSONObject artifactJson(final ExactMinecraftAdapterArtifact artifact) {
        Map<String, JSONValue> values = new LinkedHashMap<>();
        values.put("patchSetId", string(artifact.patchSetId()));
        values.put("expectedOfficialJarSha1", string(artifact.expectedOfficialJarSha1()));
        values.put("expectedOfficialJarSize", new JSONValue.JSONNumber(Long.toString(artifact.expectedOfficialJarSize())));
        return new JSONValue.JSONObject(values);
    }

    static JSONValue.JSONObject renderJson(final RenderCapabilities render) {
        Map<String, JSONValue> values = new LinkedHashMap<>();
        values.put("rendererApi", string(render.rendererApi().id()));
        values.put("backendIdentity", string(render.backendIdentity().id()));
        values.put("shaderDialects", strings(render.shaderDialects().stream().map(ShaderDialect::id).toList()));
        Map<String, JSONValue> features = new LinkedHashMap<>();
        for (RenderFeature feature : RenderFeature.values()) {
            features.put(feature.id(), string(render.state(feature).id()));
        }
        values.put("features", new JSONValue.JSONObject(features));
        return new JSONValue.JSONObject(values);
    }

    static JSONValue.JSONObject overlayAbiJson(final OverlayABI overlayAbi) {
        Map<String, JSONValue> values = new LinkedHashMap<>();
        values.put("screenAccess", string(overlayAbi.screenAccess().id()));
        values.put("chunkPacketAccessor", string(overlayAbi.chunkPacketAccessor().id()));
        values.put("windowIconResources", string(overlayAbi.windowIconResources().id()));
        values.put("meshQueue", string(overlayAbi.meshQueue().id()));
        return new JSONValue.JSONObject(values);
    }

    static JSONValue.JSONObject patchContractSummaryJson(final ResolvedPatchContractSummary summary) {
        Map<String, JSONValue> values = new LinkedHashMap<>();
        values.put("stepCount", new JSONValue.JSONNumber(Integer.toString(summary.stepCount())));
        Map<String, JSONValue> counts = new LinkedHashMap<>();
        summary.stepTypeCounts().entrySet().stream()
            .sorted(Map.Entry.comparingByKey())
            .forEach(entry -> counts.put(entry.getKey(), new JSONValue.JSONNumber(Integer.toString(entry.getValue()))));
        values.put("stepTypeCounts", new JSONValue.JSONObject(counts));
        List<JSONValue> steps = new ArrayList<>();
        for (ResolvedPatchContractSummary.Step step : summary.steps()) {
            Map<String, JSONValue> entry = new LinkedHashMap<>();
            entry.put("id", string(step.id()));
            entry.put("type", string(step.type()));
            putIfNotBlank(entry, "targetClass", step.targetClass());
            putIfNotBlank(entry, "methodName", step.methodName());
            putIfNotBlank(entry, "methodDescriptor", step.methodDescriptor());
            putIfNotBlank(entry, "containerJar", step.containerJar());
            steps.add(new JSONValue.JSONObject(entry));
        }
        values.put("steps", new JSONValue.JSONArray(steps));
        return new JSONValue.JSONObject(values);
    }

    static JSONValue.JSONString string(final String value) {
        return new JSONValue.JSONString(value);
    }

    static JSONValue.JSONArray strings(final List<String> values) {
        return new JSONValue.JSONArray(values.stream().map(ExactMinecraftAdapter::string).map(JSONValue.class::cast).toList());
    }

    private static void putIfNotBlank(final Map<String, JSONValue> values, final String key, final String value) {
        if (!value.isBlank()) {
            values.put(key, string(value));
        }
    }
}
