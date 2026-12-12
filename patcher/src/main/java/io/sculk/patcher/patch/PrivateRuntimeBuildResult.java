package io.sculk.patcher.patch;

import io.sculk.patcher.RuntimeComponent;
import io.sculk.patcher.RuntimeTarget;
import java.nio.file.Path;
import java.util.List;

public record PrivateRuntimeBuildResult(
    String version,
    RuntimeTarget target,
    Path outputJar,
    Path report,
    String sha256,
    List<RuntimeComponent> components
) {
    public PrivateRuntimeBuildResult {
        components = List.copyOf(components);
    }

    public String describe() {
        return """
            Sculk private runtime build
            version=%s
            target=%s
            components=%s
            jar=%s
            sha256=%s
            report=%s
            """.formatted(
            this.version,
            this.target.id(),
            String.join(",", this.components.stream().map(RuntimeComponent::id).toList()),
            this.outputJar,
            this.sha256,
            this.report
        );
    }
}
