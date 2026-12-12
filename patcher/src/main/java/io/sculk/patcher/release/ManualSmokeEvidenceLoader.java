package io.sculk.patcher.release;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.json.JSONParser;
import io.sculk.patcher.json.JSONValue;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class ManualSmokeEvidenceLoader {
    private static final Set<String> ROOT_FIELDS = Set.of("schemaVersion", "records");
    private static final Set<String> ENTRY_FIELDS = Set.of(
        "sculkVersion",
        "sourceCommitSha",
        "workingTreeState",
        "canonicalSourceSha256",
        "minecraftVersion",
        "officialSourceVersion",
        "target",
        "officialInputSha256",
        "patchSetSha256",
        "overlaySourceSha256",
        "runtimeSha256",
        "javaVendor",
        "javaVersion",
        "automatedVerification",
        "evidenceIdentitySha256",
        "platform",
        "status",
        "observedAt",
        "observed",
        "launcherRuntimeVersion",
        "integratedLogicalServerStatus",
        "reportReference",
        "reason", "gameJavaVendor", "gameJavaVersion", "gameJavaReleaseSha256",
        "gameJavaExecutableSha256", "executionIdentitySha256"
    );

    public ManualSmokeEvidenceCatalog load(final Path path) {
        if (!Files.isRegularFile(path)) {
            return new ManualSmokeEvidenceCatalog(List.of());
        }
        try {
            JSONValue.JSONObject root = JSONParser.parse(Files.readString(path)).asObject();
            root.requireOnlyFields(ROOT_FIELDS, "$");
            if (root.requiredLong("schemaVersion") != 1L) {
                throw new PatcherException("Unsupported Sculk manual smoke evidence schema");
            }
            List<ManualSmokeEvidence> entries = new ArrayList<>();
            Set<String> keys = new HashSet<>();
            for (JSONValue value : root.requiredArray("records").values()) {
                JSONValue.JSONObject entry = value.asObject();
                entry.requireOnlyFields(ENTRY_FIELDS, "$.records[]");
                String sculkVersion = entry.requiredString("sculkVersion");
                java.util.Optional<String> sourceCommitSHA = optionalString(entry, "sourceCommitSha");
                String canonicalSourceSHA256 = entry.requiredString("canonicalSourceSha256");
                String minecraftVersion = entry.requiredString("minecraftVersion");
                RuntimeTarget target = RuntimeTarget.parse(entry.requiredString("target"));
                String runtimeSHA256 = entry.requiredString("runtimeSha256");
                String key = String.join(
                    "|",
                    sculkVersion,
                    canonicalSourceSHA256,
                    minecraftVersion,
                    target.id(),
                    runtimeSHA256, entry.requiredString("platform")
                );
                if (!keys.add(key)) {
                    throw new PatcherException(
                        "Duplicate exact manual smoke evidence for "
                            + minecraftVersion
                            + " "
                            + target.id()
                    );
                }
                Instant observedAt = entry.optional("observedAt")
                    .filter(candidate -> !(candidate instanceof JSONValue.JSONNull))
                    .map(JSONValue::asString)
                    .map(Instant::parse)
                    .orElse(null);
                entries.add(new ManualSmokeEvidence(
                    sculkVersion,
                    sourceCommitSHA,
                    entry.requiredString("workingTreeState"),
                    canonicalSourceSHA256,
                    minecraftVersion,
                    entry.requiredString("officialSourceVersion"),
                    target,
                    entry.requiredString("officialInputSha256"),
                    entry.requiredString("patchSetSha256"),
                    entry.requiredString("overlaySourceSha256"),
                    runtimeSHA256,
                    entry.requiredString("javaVendor"),
                    entry.requiredString("javaVersion"),
                    entry.requiredString("automatedVerification"),
                    entry.requiredString("evidenceIdentitySha256"),
                    entry.requiredString("platform"),
                    entry.requiredString("status"),
                    observedAt,
                    strings(entry.requiredArray("observed")),
                    optionalString(entry, "launcherRuntimeVersion"),
                    optionalString(entry, "integratedLogicalServerStatus"),
                    optionalString(entry, "reportReference"),
                    entry.requiredString("reason"),
                    execution(entry), optionalString(entry, "executionIdentitySha256")
                ));
            }
            return new ManualSmokeEvidenceCatalog(entries);
        } catch (IOException exception) {
            throw new PatcherException("Failed to read Sculk manual smoke evidence", exception);
        } catch (IllegalArgumentException | IllegalStateException exception) {
            throw new PatcherException("Invalid Sculk manual smoke evidence", exception);
        }
    }

    private static java.util.Optional<SmokeExecutionIdentity> execution(final JSONValue.JSONObject entry) {
        List<String> fields = List.of("gameJavaVendor", "gameJavaVersion", "gameJavaReleaseSha256", "gameJavaExecutableSha256");
        boolean present = fields.stream().anyMatch(field -> optionalString(entry, field).isPresent());
        if (!present) return java.util.Optional.empty();
        return java.util.Optional.of(new SmokeExecutionIdentity(entry.requiredString("platform"),
            entry.requiredString("gameJavaVendor"), entry.requiredString("gameJavaVersion"),
            entry.requiredString("gameJavaReleaseSha256"), entry.requiredString("gameJavaExecutableSha256")));
    }

    private static List<String> strings(final JSONValue.JSONArray array) {
        return array.values().stream().map(JSONValue::asString).toList();
    }

    private static java.util.Optional<String> optionalString(
        final JSONValue.JSONObject object,
        final String field
    ) {
        return object.optional(field)
            .filter(value -> !(value instanceof JSONValue.JSONNull))
            .map(JSONValue::asString);
    }
}
