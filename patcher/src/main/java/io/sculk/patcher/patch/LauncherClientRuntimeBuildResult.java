package io.sculk.patcher.patch;

import io.sculk.patcher.RuntimeComponent;
import java.nio.file.Path;
import java.util.List;

public record LauncherClientRuntimeBuildResult(
    String version,
    Path outputJar,
    Path report,
    String sha256,
    List<RuntimeComponent> components
) {
    public LauncherClientRuntimeBuildResult {
        components = List.copyOf(components);
    }

    public String describe() {
        return """
            Sculk launcher client runtime build
            version=%s
            target=client
            components=%s
            jar=%s
            sha256=%s
            report=%s
            """.formatted(
            this.version,
            String.join(",", this.components.stream().map(RuntimeComponent::id).toList()),
            this.outputJar,
            this.sha256,
            this.report
        );
    }
}
