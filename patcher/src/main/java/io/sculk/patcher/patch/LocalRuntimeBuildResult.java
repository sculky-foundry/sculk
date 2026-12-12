package io.sculk.patcher.patch;

import io.sculk.patcher.RuntimeTarget;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;

public record LocalRuntimeBuildResult(String version, List<SideOutput> outputs) {
    public LocalRuntimeBuildResult {
        outputs = List.copyOf(outputs.stream().sorted(Comparator.comparing(output -> output.target().id())).toList());
    }

    public String describe() {
        StringBuilder builder = new StringBuilder();
        builder.append("Sculk local runtime build").append(System.lineSeparator());
        builder.append("version=").append(this.version).append(System.lineSeparator());
        for (SideOutput output : this.outputs) {
            builder.append(System.lineSeparator());
            builder.append("target=").append(output.target().id()).append(System.lineSeparator());
            builder.append("jar=").append(output.outputJar()).append(System.lineSeparator());
            builder.append("sha256=").append(output.sha256()).append(System.lineSeparator());
            builder.append("report=").append(output.report()).append(System.lineSeparator());
        }

        return builder.toString();
    }

    public record SideOutput(RuntimeTarget target, Path outputJar, Path report, String sha256) {
    }
}
