package io.sculk.patcher.patch;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.json.JSONParser;
import io.sculk.patcher.json.JSONValue;
import io.sculk.patcher.json.JSONWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

record LocalRuntimePublicationRecord(
    String transactionID,
    Kind kind,
    String status,
    String version,
    String targetRelativePath,
    boolean originalTargetExists,
    Optional<String> stagedTreeSHA256,
    Instant startedAt,
    Optional<Instant> completedAt,
    List<String> stages,
    Optional<String> failure
) {
    static final int SCHEMA_VERSION = 1;
    static final String TRANSACTION_TYPE = "local-runtime-publication";

    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final Set<String> FIELDS = Set.of(
        "schemaVersion",
        "transactionType",
        "transactionId",
        "kind",
        "status",
        "version",
        "targetRelativePath",
        "originalTargetExists",
        "stagedTreeSHA256",
        "startedAt",
        "completedAt",
        "stages",
        "failure"
    );

    LocalRuntimePublicationRecord {
        transactionID = requireText(transactionID, "transactionID");
        kind = Objects.requireNonNull(kind, "kind");
        status = requireText(status, "status");
        version = requireSafeSegment(version, "version");
        targetRelativePath = requireText(targetRelativePath, "targetRelativePath")
            .replace('\\', '/');
        if (!kind.targetRelativePath(version).equals(targetRelativePath)) {
            throw new IllegalArgumentException("Runtime publication target path is inconsistent");
        }
        stagedTreeSHA256 = Objects.requireNonNull(stagedTreeSHA256, "stagedTreeSHA256");
        stagedTreeSHA256.ifPresent(value -> {
            if (!SHA256.matcher(value).matches()) {
                throw new IllegalArgumentException("Runtime publication staged tree hash is invalid");
            }
        });
        startedAt = Objects.requireNonNull(startedAt, "startedAt");
        completedAt = Objects.requireNonNull(completedAt, "completedAt");
        stages = List.copyOf(stages);
        failure = Objects.requireNonNull(failure, "failure")
            .map(String::strip)
            .filter(value -> !value.isEmpty());
    }

    static LocalRuntimePublicationRecord read(final Path path) {
        try {
            JSONValue.JSONObject root = JSONParser.parse(Files.readString(path)).asObject();
            root.requireOnlyFields(FIELDS, "$localRuntimePublication");
            if (root.requiredLong("schemaVersion") != SCHEMA_VERSION) {
                throw new IllegalStateException("Unsupported local runtime publication schema");
            }
            if (!TRANSACTION_TYPE.equals(root.requiredString("transactionType"))) {
                throw new IllegalStateException("Unexpected local runtime publication type");
            }
            return new LocalRuntimePublicationRecord(
                root.requiredString("transactionId"),
                Kind.parse(root.requiredString("kind")),
                root.requiredString("status"),
                root.requiredString("version"),
                root.requiredString("targetRelativePath"),
                root.required("originalTargetExists").asBoolean(),
                optionalString(root, "stagedTreeSHA256"),
                Instant.parse(root.requiredString("startedAt")),
                optionalString(root, "completedAt").map(Instant::parse),
                root.requiredArray("stages").values().stream().map(JSONValue::asString).toList(),
                optionalString(root, "failure")
            );
        } catch (IOException | RuntimeException exception) {
            throw new PatcherException("Invalid Sculk local runtime publication record: " + path, exception);
        }
    }

    LocalRuntimePublicationRecord outcome(
        final String outcomeStatus,
        final Instant outcomeTime,
        final String outcomeFailure
    ) {
        return new LocalRuntimePublicationRecord(
            this.transactionID,
            this.kind,
            outcomeStatus,
            this.version,
            this.targetRelativePath,
            this.originalTargetExists,
            this.stagedTreeSHA256,
            this.startedAt,
            Optional.of(outcomeTime),
            Stream.concat(this.stages.stream(), Stream.of("PROCESS_RECOVERY"))
                .distinct()
                .toList(),
            Optional.ofNullable(outcomeFailure)
        );
    }

    String toJSON() {
        Map<String, JSONValue> values = new LinkedHashMap<>();
        values.put("schemaVersion", new JSONValue.JSONNumber(Integer.toString(SCHEMA_VERSION)));
        values.put("transactionType", new JSONValue.JSONString(TRANSACTION_TYPE));
        values.put("transactionId", new JSONValue.JSONString(this.transactionID));
        values.put("kind", new JSONValue.JSONString(this.kind.id));
        values.put("status", new JSONValue.JSONString(this.status));
        values.put("version", new JSONValue.JSONString(this.version));
        values.put("targetRelativePath", new JSONValue.JSONString(this.targetRelativePath));
        values.put("originalTargetExists", new JSONValue.JSONBoolean(this.originalTargetExists));
        values.put("stagedTreeSHA256", nullableString(this.stagedTreeSHA256));
        values.put("startedAt", new JSONValue.JSONString(this.startedAt.toString()));
        values.put("completedAt", nullableString(this.completedAt.map(Instant::toString)));
        values.put(
            "stages",
            new JSONValue.JSONArray(
                this.stages.stream().<JSONValue>map(JSONValue.JSONString::new).toList()
            )
        );
        values.put("failure", nullableString(this.failure));
        return JSONWriter.write(new JSONValue.JSONObject(values));
    }

    private static Optional<String> optionalString(
        final JSONValue.JSONObject root,
        final String field
    ) {
        JSONValue value = root.required(field);
        return value instanceof JSONValue.JSONNull
            ? Optional.empty()
            : Optional.of(value.asString());
    }

    private static JSONValue nullableString(final Optional<String> value) {
        return value.<JSONValue>map(JSONValue.JSONString::new).orElse(JSONValue.JSONNull.INSTANCE);
    }

    private static String requireText(final String value, final String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Runtime publication " + field + " is required");
        }
        return value;
    }

    private static String requireSafeSegment(final String value, final String field) {
        String checked = requireText(value, field);
        if (checked.contains("/") || checked.contains("\\") || checked.contains("..")) {
            throw new IllegalArgumentException("Runtime publication " + field + " is unsafe");
        }
        return checked;
    }
    enum Kind {
        RUNTIME_SET("runtime-set", "previous-version"),
        CLIENT("client", "previous-client");

        private final String id;
        private final String previousDirectoryName;

        Kind(
            final String id,
            final String previousDirectoryName
        ) {
            this.id = id;
            this.previousDirectoryName = previousDirectoryName;
        }

        String targetRelativePath(final String version) {
            return this == RUNTIME_SET ? version : version + "/client";
        }

        Path previousDirectory(final Path transactionRoot) {
            return transactionRoot.resolve(this.previousDirectoryName);
        }

        static Kind parse(final String id) {
            for (Kind kind : values()) {
                if (kind.id.equals(id)) {
                    return kind;
                }
            }
            throw new IllegalArgumentException("Unknown local runtime publication kind: " + id);
        }
    }
}
