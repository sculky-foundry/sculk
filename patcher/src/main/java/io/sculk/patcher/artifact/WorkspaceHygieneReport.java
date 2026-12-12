package io.sculk.patcher.artifact;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public record WorkspaceHygieneReport(
    String commandName,
    boolean dryRun,
    List<Path> removedPaths,
    List<Path> retainedPaths,
    List<Path> forbiddenPaths,
    List<Path> supersededSnapshots
) {
    public WorkspaceHygieneReport {
        removedPaths = sortedCopy(removedPaths);
        retainedPaths = sortedCopy(retainedPaths);
        forbiddenPaths = sortedCopy(forbiddenPaths);
        supersededSnapshots = sortedCopy(supersededSnapshots);
    }

    public boolean clean() {
        return this.forbiddenPaths.isEmpty();
    }

    public String toJson() {
        return "{\n"
            + "  \"command\": " + quote(this.commandName) + ",\n"
            + "  \"dryRun\": " + this.dryRun + ",\n"
            + "  \"clean\": " + this.clean() + ",\n"
            + "  \"removedPaths\": " + pathsJson(this.removedPaths) + ",\n"
            + "  \"retainedPaths\": " + pathsJson(this.retainedPaths) + ",\n"
            + "  \"forbiddenPaths\": " + pathsJson(this.forbiddenPaths) + ",\n"
            + "  \"supersededSnapshots\": " + pathsJson(this.supersededSnapshots) + "\n"
            + "}\n";
    }

    public WorkspaceHygieneReport merge(final WorkspaceHygieneReport other) {
        return new WorkspaceHygieneReport(
            this.commandName,
            this.dryRun && other.dryRun,
            concat(this.removedPaths, other.removedPaths),
            concat(this.retainedPaths, other.retainedPaths),
            concat(this.forbiddenPaths, other.forbiddenPaths),
            concat(this.supersededSnapshots, other.supersededSnapshots)
        );
    }

    private static List<Path> sortedCopy(final List<Path> values) {
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        return values.stream()
            .map(path -> path.toAbsolutePath().normalize())
            .distinct()
            .sorted(Comparator.comparing(Path::toString))
            .toList();
    }

    private static List<Path> concat(final List<Path> left, final List<Path> right) {
        List<Path> result = new ArrayList<>(left);
        result.addAll(right);
        return result;
    }

    private static String pathsJson(final List<Path> paths) {
        return "[" + String.join(", ", paths.stream().map(path -> quote(path.toString())).toList()) + "]";
    }

    private static String quote(final String value) {
        return "\"" + value
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\r", "\\r")
            .replace("\n", "\\n")
            + "\"";
    }
}
