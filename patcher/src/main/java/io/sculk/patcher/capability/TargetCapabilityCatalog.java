package io.sculk.patcher.capability;

import io.sculk.patcher.RuntimeComponent;
import java.util.List;
import java.util.Map;
import java.util.Set;

public record TargetCapabilityCatalog(
    Map<RuntimeComponent, List<String>> componentCapabilities,
    Map<String, String> semantics,
    Map<String, PreviewDelta> previewDeltas,
    Map<String, Map<String, CompatibilitySteps>> compatibilitySteps
) {
    public TargetCapabilityCatalog {
        componentCapabilities = Map.copyOf(componentCapabilities);
        semantics = Map.copyOf(semantics);
        previewDeltas = Map.copyOf(previewDeltas);
        compatibilitySteps = compatibilitySteps.entrySet().stream().collect(
            java.util.stream.Collectors.toUnmodifiableMap(Map.Entry::getKey, entry -> Map.copyOf(entry.getValue()))
        );
    }

    public record CompatibilitySteps(String reason, Map<String, String> steps) {
        public CompatibilitySteps {
            steps = Map.copyOf(steps);
        }
    }

    public record PreviewDelta(
        Set<String> addedCapabilities,
        Set<String> removedCapabilities,
        Set<String> addedPatchSteps,
        Set<String> removedPatchSteps
    ) {
        public PreviewDelta {
            addedCapabilities = Set.copyOf(addedCapabilities);
            removedCapabilities = Set.copyOf(removedCapabilities);
            addedPatchSteps = Set.copyOf(addedPatchSteps);
            removedPatchSteps = Set.copyOf(removedPatchSteps);
        }
    }
}
