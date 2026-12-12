package io.sculk.patcher.verify;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.SculkBuildVersion;
import io.sculk.patcher.json.JSONParser;
import io.sculk.patcher.json.JSONValue;
import io.sculk.patcher.release.ReleaseStatus;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public final class ValidationStatusLoader {
    private static final Set<String> ROOT_FIELDS = Set.of(
        "schemaVersion", "sculkVersion", "targets", "terminology", "versions", "notes"
    );
    private static final Set<String> VERSION_FIELDS = Set.of(
        "preview", "officialSourceVersion", "client", "server"
    );
    private static final Set<String> TARGET_FIELDS = Set.of("status", "evidenceIdentitySha256");
    private static final Set<String> TERMINOLOGY_FIELDS = Set.of(
        "implementationReady",
        "builds",
        "automatedTestsPassed",
        "validated",
        "published",
        "publiclyUsable"
    );
    public ValidationStatusCatalog load(final Path path) {
        if (!Files.isRegularFile(path)) {
            throw new PatcherException("Missing Sculk validation status manifest");
        }

        try {
            JSONValue.JSONObject root = JSONParser.parse(Files.readString(path)).asObject();
            root.requireOnlyFields(ROOT_FIELDS, "$");
            if (root.requiredLong("schemaVersion") != 1L) {
                throw new PatcherException("Unsupported Sculk validation status schema");
            }
            if (!SculkBuildVersion.current().equals(root.requiredString("sculkVersion"))) {
                throw new PatcherException("Validation status Sculk version does not match this build");
            }
            List<String> publicTargets = strings(root.requiredArray("targets"));
            if (!publicTargets.equals(List.of("client", "server"))) {
                throw new PatcherException("Validation status must expose exactly client and server targets");
            }
            JSONValue.JSONObject terminology = root.requiredObject("terminology");
            terminology.requireOnlyFields(TERMINOLOGY_FIELDS, "$.terminology");
            for (String field : TERMINOLOGY_FIELDS) {
                if (terminology.requiredString(field).isBlank()) {
                    throw new PatcherException("Validation terminology must define " + field);
                }
            }
            if (strings(root.requiredArray("notes")).stream().anyMatch(String::isBlank)) {
                throw new PatcherException("Validation status notes must not be blank");
            }

            List<ValidationStatusEntry> entries = new ArrayList<>();
            for (var versionEntry : root.requiredObject("versions").values().entrySet()) {
                String version = versionEntry.getKey();
                JSONValue.JSONObject object = versionEntry.getValue().asObject();
                object.requireOnlyFields(VERSION_FIELDS, "$.versions." + version);
                if (!object.values().keySet().equals(VERSION_FIELDS)) {
                    throw new PatcherException(
                        "Validation status version requires preview, official source, client, and server"
                    );
                }
                boolean preview = object.required("preview").asBoolean();
                String officialSourceVersion = object.requiredString("officialSourceVersion");
                if (version.isBlank() || officialSourceVersion.isBlank()) {
                    throw new PatcherException("Validation status version identity must not be blank");
                }
                for (RuntimeTarget target : RuntimeTarget.values()) {
                    JSONValue.JSONObject targetObject = object.requiredObject(target.id());
                    targetObject.requireOnlyFields(TARGET_FIELDS, "$.versions." + version + "." + target.id());
                    ReleaseStatus status = ReleaseStatus.parse(targetObject.requiredString("status"));
                    java.util.Optional<String> evidenceIdentity = targetObject
                        .optional("evidenceIdentitySha256")
                        .filter(value -> !(value instanceof JSONValue.JSONNull))
                        .map(JSONValue::asString);
                    entries.add(new ValidationStatusEntry(
                        version,
                        target,
                        status,
                        evidenceIdentity,
                        preview,
                        officialSourceVersion
                    ));
                }
            }
            return new ValidationStatusCatalog(entries);
        } catch (IOException exception) {
            throw new PatcherException("Failed to read Sculk validation status manifest", exception);
        } catch (IllegalArgumentException | IllegalStateException exception) {
            throw new PatcherException("Invalid Sculk validation status manifest", exception);
        }
    }

    private static List<String> strings(final JSONValue.JSONArray array) {
        return array.values().stream().map(JSONValue::asString).toList();
    }
}
