package io.sculk.patcher.inspect;

import io.sculk.patcher.RuntimeTarget;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Set;

public record TargetInspectionRequest(
    String version,
    Set<RuntimeTarget> targets,
    boolean experimentalMode,
    Path workspace,
    Optional<String> classFilter,
    Optional<String> methodFilter,
    Optional<String> containerJar,
    boolean exactClassFilter,
    boolean includeBytecode,
    boolean writeReport
) {
    public TargetInspectionRequest {
        targets = Set.copyOf(targets);
        classFilter = classFilter.map(filter -> filter.replace('\\', '/'));
        methodFilter = methodFilter.map(String::trim).filter(filter -> !filter.isEmpty());
        containerJar = containerJar.map(entry -> entry.replace('\\', '/'));
    }
}
