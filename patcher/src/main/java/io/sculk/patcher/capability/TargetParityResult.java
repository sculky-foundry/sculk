package io.sculk.patcher.capability;

import java.util.List;
import java.util.Map;
import java.nio.file.Path;

public record TargetParityResult(
    List<String> stableVersions,
    List<String> previewVersions,
    Map<String, Integer> patchStepCounts,
    int capabilityCount,
    int adapterCount,
    Path compatibilityMatrix
) {
    public TargetParityResult {
        stableVersions = List.copyOf(stableVersions);
        previewVersions = List.copyOf(previewVersions);
        patchStepCounts = Map.copyOf(patchStepCounts);
    }

    public String describe() {
        return "Sculk target parity verified\n"
            + "stableVersions=" + String.join(",", this.stableVersions) + "\n"
            + "previewVersions=" + String.join(",", this.previewVersions) + "\n"
            + "targets=client,server\n"
            + "capabilities=" + this.capabilityCount + "\n"
            + "exactAdapters=" + this.adapterCount + "\n"
            + "compatibilityMatrix=" + this.compatibilityMatrix + "\n"
            + "patchStepCounts=" + this.patchStepCounts + "\n";
    }
}
