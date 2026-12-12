package io.sculk.patcher.install;

import io.sculk.patcher.RuntimeSide;
import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.manifest.SupportedVersion;
import io.sculk.patcher.mojang.DownloadDescriptor;
import java.util.Comparator;
import java.util.List;

public record InstallPlan(
    String version,
    String officialSourceVersion,
    boolean experimentalMode,
    InstallMode mode,
    List<Step> steps
) {
    public InstallPlan {
        steps = List.copyOf(steps.stream().sorted(Comparator.comparing(step -> step.target().id())).toList());
    }

    public String describe() {
        StringBuilder builder = new StringBuilder();
        builder.append("Sculk install plan").append(System.lineSeparator());
        builder.append("version=").append(this.version).append(System.lineSeparator());
        builder.append("officialSourceVersion=").append(this.officialSourceVersion).append(System.lineSeparator());
        builder.append("experimental=").append(this.experimentalMode).append(System.lineSeparator());
        builder.append("mode=").append(this.mode.name().toLowerCase(java.util.Locale.ROOT)).append(System.lineSeparator());
        for (Step step : this.steps) {
            builder.append(System.lineSeparator());
            builder.append("target=").append(step.target().id()).append(System.lineSeparator());
            builder.append("mojangSide=").append(step.mojangSide().id()).append(System.lineSeparator());
            builder.append("download=").append(step.download().url()).append(System.lineSeparator());
            builder.append("sha1=").append(step.download().sha1()).append(System.lineSeparator());
            builder.append("size=").append(step.download().size()).append(System.lineSeparator());
            builder.append("artifactRetention=ephemeral").append(System.lineSeparator());
            builder.append("components=").append(String.join(",", step.components().stream()
                .map(component -> component.component().id())
                .toList())).append(System.lineSeparator());
            builder.append("patchSets=").append(String.join(",", step.components().stream()
                .map(component -> component.patchSet().toString())
                .toList())).append(System.lineSeparator());
            builder.append("actions=acquire and verify leased official jar, apply Sculk component patches, publish requested output").append(System.lineSeparator());
        }

        return builder.toString();
    }

    public record Step(
        RuntimeTarget target,
        RuntimeSide mojangSide,
        DownloadDescriptor download,
        List<SupportedVersion.ComponentPatchSet> components
    ) {
        public Step {
            components = List.copyOf(components);
        }
    }
}
