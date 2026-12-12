package io.sculk.patcher.launcher;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.json.JSONParser;
import io.sculk.patcher.json.JSONValue;
import io.sculk.patcher.json.JSONWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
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

record LauncherInstallTransactionRecord(
    String transactionID,
    String status,
    String version,
    String sourceVersion,
    String versionID,
    boolean sourceProfileExists,
    String sourceProfileSHA256,
    long sourceProfileSize,
    Optional<String> sourceProfileLastModified,
    String sourceClientJarSHA256,
    Optional<String> stagedVersionTreeSHA256,
    Optional<String> updatedProfileSHA256,
    boolean originalVersionDirectoryExists,
    Instant startedAt,
    Optional<Instant> completedAt,
    List<String> stages,
    Optional<String> failure
) {
    static final int SCHEMA_VERSION = 1;
    static final String TRANSACTION_TYPE = "launcher-install";

    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final Set<String> FIELDS = Set.of(
        "schemaVersion",
        "transactionType",
        "transactionId",
        "status",
        "version",
        "sourceVersion",
        "versionId",
        "sourceProfileExists",
        "sourceProfileSHA256",
        "sourceProfileSize",
        "sourceProfileLastModified",
        "sourceClientJarSHA256",
        "stagedVersionTreeSHA256",
        "updatedProfileSHA256",
        "originalVersionDirectoryExists",
        "startedAt",
        "completedAt",
        "stages",
        "failure"
    );

    LauncherInstallTransactionRecord {
        transactionID = requireText(transactionID, "transactionID");
        status = requireText(status, "status");
        version = requireText(version, "version");
        sourceVersion = requireText(sourceVersion, "sourceVersion");
        versionID = requireText(versionID, "versionID");
        LauncherProfilePlanner.validateVersionId(version);
        LauncherProfilePlanner.validateVersionId(sourceVersion);
        if (!SculkLauncherVersionIDs.versionId(version, sourceVersion).equals(versionID)) {
            throw new IllegalArgumentException("Launcher transaction version ID is inconsistent");
        }
        if (sourceProfileExists) {
            requireSHA256(sourceProfileSHA256, "sourceProfileSHA256");
        } else if (!"absent".equals(sourceProfileSHA256)) {
            throw new IllegalArgumentException("Absent source profile must use the absent hash marker");
        }
        if (sourceProfileSize < 0L || (!sourceProfileExists && sourceProfileSize != 0L)) {
            throw new IllegalArgumentException("Launcher transaction source profile size is invalid");
        }
        requireSHA256(sourceClientJarSHA256, "sourceClientJarSHA256");
        stagedVersionTreeSHA256.ifPresent(value -> requireSHA256(value, "stagedVersionTreeSHA256"));
        updatedProfileSHA256.ifPresent(value -> requireSHA256(value, "updatedProfileSHA256"));
        sourceProfileLastModified = Objects.requireNonNull(
            sourceProfileLastModified,
            "sourceProfileLastModified"
        ).map(String::strip).filter(value -> !value.isEmpty());
        stagedVersionTreeSHA256 = Objects.requireNonNull(
            stagedVersionTreeSHA256,
            "stagedVersionTreeSHA256"
        );
        updatedProfileSHA256 = Objects.requireNonNull(
            updatedProfileSHA256,
            "updatedProfileSHA256"
        );
        completedAt = Objects.requireNonNull(completedAt, "completedAt");
        stages = List.copyOf(stages);
        failure = Objects.requireNonNull(failure, "failure")
            .map(String::strip)
            .filter(value -> !value.isEmpty());
    }

    static LauncherInstallTransactionRecord read(final Path path) {
        try {
            JSONValue.JSONObject root = JSONParser.parse(Files.readString(path)).asObject();
            root.requireOnlyFields(FIELDS, "$launcherInstallTransaction");
            if (root.requiredLong("schemaVersion") != SCHEMA_VERSION) {
                throw new IllegalStateException("Unsupported launcher transaction schema");
            }
            if (!TRANSACTION_TYPE.equals(root.requiredString("transactionType"))) {
                throw new IllegalStateException("Unexpected launcher transaction type");
            }
            List<String> stages = root.requiredArray("stages").values().stream()
                .map(JSONValue::asString)
                .toList();
            return new LauncherInstallTransactionRecord(
                root.requiredString("transactionId"),
                root.requiredString("status"),
                root.requiredString("version"),
                root.requiredString("sourceVersion"),
                root.requiredString("versionId"),
                root.required("sourceProfileExists").asBoolean(),
                root.requiredString("sourceProfileSHA256"),
                root.requiredLong("sourceProfileSize"),
                optionalString(root, "sourceProfileLastModified"),
                root.requiredString("sourceClientJarSHA256"),
                optionalString(root, "stagedVersionTreeSHA256"),
                optionalString(root, "updatedProfileSHA256"),
                root.required("originalVersionDirectoryExists").asBoolean(),
                Instant.parse(root.requiredString("startedAt")),
                optionalString(root, "completedAt").map(Instant::parse),
                stages,
                optionalString(root, "failure")
            );
        } catch (IOException | RuntimeException exception) {
            throw new PatcherException("Invalid Sculk launcher transaction record: " + path, exception);
        }
    }

    LauncherInstallTransactionRecord outcome(
        final String outcomeStatus,
        final Instant outcomeTime,
        final String outcomeFailure
    ) {
        return new LauncherInstallTransactionRecord(
            this.transactionID,
            outcomeStatus,
            this.version,
            this.sourceVersion,
            this.versionID,
            this.sourceProfileExists,
            this.sourceProfileSHA256,
            this.sourceProfileSize,
            this.sourceProfileLastModified,
            this.sourceClientJarSHA256,
            this.stagedVersionTreeSHA256,
            this.updatedProfileSHA256,
            this.originalVersionDirectoryExists,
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
        values.put("status", new JSONValue.JSONString(this.status));
        values.put("version", new JSONValue.JSONString(this.version));
        values.put("sourceVersion", new JSONValue.JSONString(this.sourceVersion));
        values.put("versionId", new JSONValue.JSONString(this.versionID));
        values.put("sourceProfileExists", new JSONValue.JSONBoolean(this.sourceProfileExists));
        values.put("sourceProfileSHA256", new JSONValue.JSONString(this.sourceProfileSHA256));
        values.put("sourceProfileSize", new JSONValue.JSONNumber(Long.toString(this.sourceProfileSize)));
        values.put("sourceProfileLastModified", nullableString(this.sourceProfileLastModified));
        values.put("sourceClientJarSHA256", new JSONValue.JSONString(this.sourceClientJarSHA256));
        values.put("stagedVersionTreeSHA256", nullableString(this.stagedVersionTreeSHA256));
        values.put("updatedProfileSHA256", nullableString(this.updatedProfileSHA256));
        values.put(
            "originalVersionDirectoryExists",
            new JSONValue.JSONBoolean(this.originalVersionDirectoryExists)
        );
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
            throw new IllegalArgumentException("Launcher transaction " + field + " is required");
        }
        return value;
    }

    private static void requireSHA256(final String value, final String field) {
        if (value == null || !SHA256.matcher(value).matches()) {
            throw new IllegalArgumentException("Launcher transaction " + field + " is invalid");
        }
    }
}
