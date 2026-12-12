package io.sculk.patcher.capability;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeComponent;
import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.json.JSONParser;
import io.sculk.patcher.json.JSONValue;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class TargetCapabilityCatalogLoader {
    public TargetCapabilityCatalog load(final Path path) {
        try {
            JSONValue.JSONObject root = JSONParser.parse(Files.readString(path)).asObject();
            if (root.requiredLong("schemaVersion") != 1L) {
                throw new PatcherException("Unsupported target-capability schema version");
            }
            Map<RuntimeComponent, List<String>> capabilities = this.componentCapabilities(root.requiredObject("targets"));
            Map<String, String> semantics = this.semantics(root.requiredObject("semantics"));
            for (List<String> declared : capabilities.values()) {
                for (String capability : declared) {
                    if (!semantics.containsKey(capability)) {
                        throw new PatcherException("Capability has no authoritative semantics: " + capability);
                    }
                }
            }
            return new TargetCapabilityCatalog(
                capabilities,
                semantics,
                this.previewDeltas(root.requiredObject("previewDeltas")),
                this.compatibilitySteps(root, semantics)
            );
        } catch (IOException exception) {
            throw new PatcherException("Failed to load target capabilities from " + path, exception);
        }
    }

    private Map<RuntimeComponent, List<String>> componentCapabilities(final JSONValue.JSONObject targets) {
        if (!targets.values().keySet().equals(Set.of("client", "server"))) {
            throw new PatcherException("Target capability catalogue must define exactly client and server");
        }
        Map<RuntimeComponent, List<String>> result = new EnumMap<>(RuntimeComponent.class);
        for (RuntimeTarget target : RuntimeTarget.values()) {
            JSONValue.JSONObject components = targets.requiredObject(target.id()).requiredObject("components");
            Set<String> required = RuntimeComponent.requiredFor(target).stream()
                .map(RuntimeComponent::id)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
            if (!components.values().keySet().equals(required)) {
                throw new PatcherException("Capability component set mismatch for " + target.id());
            }
            for (RuntimeComponent component : RuntimeComponent.requiredFor(target)) {
                result.put(component, strings(components.requiredArray(component.id())));
            }
        }
        return result;
    }

    private Map<String, Map<String, TargetCapabilityCatalog.CompatibilitySteps>> compatibilitySteps(
        final JSONValue.JSONObject root,
        final Map<String, String> semantics
    ) {
        Map<String, Map<String, TargetCapabilityCatalog.CompatibilitySteps>> result = new LinkedHashMap<>();
        JSONValue value = root.values().get("compatibilitySteps");
        if (value == null) {
            return result;
        }
        for (var version : value.asObject().values().entrySet()) {
            Map<String, TargetCapabilityCatalog.CompatibilitySteps> groups = new LinkedHashMap<>();
            for (var group : version.getValue().asObject().values().entrySet()) {
                if (!semantics.containsKey(group.getKey())) {
                    throw new PatcherException("Compatibility steps require a known capability: " + group.getKey());
                }
                JSONValue.JSONObject definition = group.getValue().asObject();
                String reason = definition.requiredString("reason");
                Map<String, String> steps = this.semantics(definition.requiredObject("steps"));
                if (reason.isBlank() || steps.isEmpty()) {
                    throw new PatcherException("Compatibility steps require a reason and exact non-empty step set");
                }
                groups.put(group.getKey(), new TargetCapabilityCatalog.CompatibilitySteps(reason, steps));
            }
            result.put(version.getKey(), groups);
        }
        return result;
    }

    private Map<String, String> semantics(final JSONValue.JSONObject semantics) {
        Map<String, String> result = new LinkedHashMap<>();
        for (Map.Entry<String, JSONValue> entry : semantics.values().entrySet()) {
            String description = entry.getValue().asString();
            if (description.isBlank()) {
                throw new PatcherException("Capability semantics must not be blank: " + entry.getKey());
            }
            result.put(entry.getKey(), description);
        }
        return result;
    }

    private Map<String, TargetCapabilityCatalog.PreviewDelta> previewDeltas(final JSONValue.JSONObject deltas) {
        Map<String, TargetCapabilityCatalog.PreviewDelta> result = new LinkedHashMap<>();
        for (Map.Entry<String, JSONValue> entry : deltas.values().entrySet()) {
            JSONValue.JSONObject delta = entry.getValue().asObject();
            result.put(entry.getKey(), new TargetCapabilityCatalog.PreviewDelta(
                Set.copyOf(strings(delta.requiredArray("addedCapabilities"))),
                Set.copyOf(strings(delta.requiredArray("removedCapabilities"))),
                Set.copyOf(strings(delta.requiredArray("addedPatchSteps"))),
                Set.copyOf(strings(delta.requiredArray("removedPatchSteps")))
            ));
        }
        return result;
    }

    private static List<String> strings(final JSONValue.JSONArray values) {
        LinkedHashSet<String> result = new LinkedHashSet<>();
        for (JSONValue value : values.values()) {
            String string = value.asString();
            if (string.isBlank() || !result.add(string)) {
                throw new PatcherException("Capability arrays require unique non-blank values");
            }
        }
        return List.copyOf(result);
    }
}
