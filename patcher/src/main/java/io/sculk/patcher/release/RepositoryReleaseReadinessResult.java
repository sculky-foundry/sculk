package io.sculk.patcher.release;

import io.sculk.patcher.json.JSONValue;
import io.sculk.patcher.json.JSONWriter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public record RepositoryReleaseReadinessResult(
    String sculkVersion,
    String recommendedMinecraftVersion,
    String sourceCommitSHA,
    String workingTreeState,
    String canonicalSourceSHA256,
    Dimension localOperability,
    Dimension publicDistribution,
    List<Check> checks,
    Map<String, String> artifactSHA256
) {
    public RepositoryReleaseReadinessResult {
        checks = List.copyOf(checks);
        artifactSHA256 = Map.copyOf(artifactSHA256);
    }

    public ReleaseReadinessStatus status() {
        return this.publicDistribution.status();
    }

    public List<String> blockers() {
        return this.publicDistribution.blockers();
    }

    public String toJson() {
        Map<String, JSONValue> root = new LinkedHashMap<>();
        root.put("schemaVersion", new JSONValue.JSONNumber("1"));
        root.put("productName", new JSONValue.JSONString("Sculk"));
        root.put("sculkVersion", new JSONValue.JSONString(this.sculkVersion));
        root.put(
            "recommendedMinecraftVersion",
            this.recommendedMinecraftVersion == null
                ? JSONValue.JSONNull.INSTANCE
                : new JSONValue.JSONString(this.recommendedMinecraftVersion)
        );
        root.put(
            "sourceCommitSha",
            this.sourceCommitSHA == null || this.sourceCommitSHA.isBlank()
                ? JSONValue.JSONNull.INSTANCE
                : new JSONValue.JSONString(this.sourceCommitSHA)
        );
        root.put("workingTreeState", new JSONValue.JSONString(this.workingTreeState));
        root.put("canonicalSourceSha256", new JSONValue.JSONString(this.canonicalSourceSHA256));
        root.put("status", new JSONValue.JSONString(this.status().name()));
        root.put("localOperability", this.localOperability.toJson());
        root.put("publicDistribution", this.publicDistribution.toJson());
        root.put(
            "checks",
            new JSONValue.JSONArray(this.checks.stream().map(check -> (JSONValue) check.toJson()).toList())
        );
        root.put(
            "blockers",
            new JSONValue.JSONArray(
                this.blockers().stream().map(blocker -> (JSONValue) new JSONValue.JSONString(blocker)).toList()
            )
        );
        root.put("artifactSHA256", artifactHashesJson(this.artifactSHA256));
        return JSONWriter.write(new JSONValue.JSONObject(root));
    }

    private static JSONValue.JSONObject artifactHashesJson(final Map<String, String> hashes) {
        Map<String, JSONValue> values = new LinkedHashMap<>();
        hashes.entrySet().stream()
            .sorted(Map.Entry.comparingByKey())
            .forEach(entry -> values.put(entry.getKey(), new JSONValue.JSONString(entry.getValue())));
        return new JSONValue.JSONObject(values);
    }

    public record Check(String id, boolean passed, String detail) {
        private JSONValue.JSONObject toJson() {
            Map<String, JSONValue> values = new LinkedHashMap<>();
            values.put("id", new JSONValue.JSONString(this.id));
            values.put("passed", new JSONValue.JSONBoolean(this.passed));
            values.put("detail", new JSONValue.JSONString(this.detail));
            return new JSONValue.JSONObject(values);
        }
    }

    public record Dimension(ReleaseReadinessStatus status, List<String> blockers) {
        public Dimension {
            blockers = List.copyOf(blockers);
            if ((status == ReleaseReadinessStatus.BLOCKED) != !blockers.isEmpty()) {
                throw new IllegalArgumentException(
                    "Readiness dimension status must match its blockers"
                );
            }
        }

        private JSONValue.JSONObject toJson() {
            Map<String, JSONValue> values = new LinkedHashMap<>();
            values.put("status", new JSONValue.JSONString(this.status.name()));
            values.put(
                "blockers",
                new JSONValue.JSONArray(
                    this.blockers.stream()
                        .map(blocker -> (JSONValue) new JSONValue.JSONString(blocker))
                        .toList()
                )
            );
            return new JSONValue.JSONObject(values);
        }
    }
}
