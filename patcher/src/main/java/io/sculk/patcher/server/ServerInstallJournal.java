package io.sculk.patcher.server;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.json.JSONParser;
import io.sculk.patcher.json.JSONValue;
import io.sculk.patcher.json.JSONWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

record ServerInstallJournal(
    int schemaVersion,
    String transactionID,
    String status,
    Path destination,
    boolean wholeDirectoryPublication,
    boolean originalDirectoryExisted,
    boolean existingEula,
    String stagedEulaSHA256,
    Map<String, String> previousManagedFiles,
    Map<String, String> newManagedFiles,
    List<String> stages
) {
    private static final Set<String> FIELDS = Set.of(
        "schemaVersion",
        "transactionId",
        "status",
        "destination",
        "wholeDirectoryPublication",
        "originalDirectoryExisted",
        "existingEula",
        "stagedEulaSha256",
        "previousManagedFiles",
        "newManagedFiles",
        "stages"
    );

    ServerInstallJournal {
        if (schemaVersion != 1 || transactionID == null || transactionID.isBlank()
            || status == null || status.isBlank() || destination == null) {
            throw new IllegalArgumentException("Invalid Sculk server install journal");
        }
        destination = destination.toAbsolutePath().normalize();
        previousManagedFiles = sortedHashes(previousManagedFiles);
        newManagedFiles = sortedHashes(newManagedFiles);
        stages = List.copyOf(stages);
        if (!"pending".equals(stagedEulaSHA256)
            && !stagedEulaSHA256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Invalid staged EULA SHA-256");
        }
    }

    ServerInstallJournal status(final String nextStatus, final ServerInstallTransactionStage stage) {
        List<String> nextStages = new ArrayList<>(this.stages);
        nextStages.add(stage.name());
        return new ServerInstallJournal(
            this.schemaVersion,
            this.transactionID,
            nextStatus,
            this.destination,
            this.wholeDirectoryPublication,
            this.originalDirectoryExisted,
            this.existingEula,
            this.stagedEulaSHA256,
            this.previousManagedFiles,
            this.newManagedFiles,
            nextStages
        );
    }

    void write(final Path path) {
        Map<String, JSONValue> root = new LinkedHashMap<>();
        root.put("schemaVersion", new JSONValue.JSONNumber(Integer.toString(this.schemaVersion)));
        root.put("transactionId", new JSONValue.JSONString(this.transactionID));
        root.put("status", new JSONValue.JSONString(this.status));
        root.put("destination", new JSONValue.JSONString(this.destination.toString()));
        root.put("wholeDirectoryPublication", new JSONValue.JSONBoolean(this.wholeDirectoryPublication));
        root.put("originalDirectoryExisted", new JSONValue.JSONBoolean(this.originalDirectoryExisted));
        root.put("existingEula", new JSONValue.JSONBoolean(this.existingEula));
        root.put("stagedEulaSha256", new JSONValue.JSONString(this.stagedEulaSHA256));
        root.put("previousManagedFiles", jsonHashes(this.previousManagedFiles));
        root.put("newManagedFiles", jsonHashes(this.newManagedFiles));
        root.put(
            "stages",
            new JSONValue.JSONArray(this.stages.stream().<JSONValue>map(JSONValue.JSONString::new).toList())
        );
        Path temporary = path.resolveSibling(path.getFileName() + ".tmp");
        try {
            Files.writeString(
                temporary,
                JSONWriter.write(new JSONValue.JSONObject(root)),
                StandardCharsets.UTF_8
            );
            try {
                Files.move(
                    temporary,
                    path,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING
                );
            } catch (java.nio.file.AtomicMoveNotSupportedException exception) {
                Files.move(temporary, path, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException exception) {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException cleanupFailure) {
                exception.addSuppressed(cleanupFailure);
            }
            throw new PatcherException("Failed to write Sculk server install journal", exception);
        }
    }

    static ServerInstallJournal read(final Path path) {
        try {
            JSONValue.JSONObject root = JSONParser.parse(Files.readString(path)).asObject();
            root.requireOnlyFields(FIELDS, "$serverInstallJournal");
            return new ServerInstallJournal(
                Math.toIntExact(root.requiredLong("schemaVersion")),
                root.requiredString("transactionId"),
                root.requiredString("status"),
                Path.of(root.requiredString("destination")),
                root.required("wholeDirectoryPublication").asBoolean(),
                root.required("originalDirectoryExisted").asBoolean(),
                root.required("existingEula").asBoolean(),
                root.requiredString("stagedEulaSha256"),
                readHashes(root.requiredObject("previousManagedFiles")),
                readHashes(root.requiredObject("newManagedFiles")),
                root.requiredArray("stages").values().stream().map(JSONValue::asString).toList()
            );
        } catch (IOException | IllegalArgumentException | IllegalStateException exception) {
            throw new PatcherException("Invalid Sculk server install journal: " + path, exception);
        }
    }

    private static Map<String, String> sortedHashes(final Map<String, String> hashes) {
        TreeMap<String, String> sorted = new TreeMap<>();
        hashes.forEach((path, hash) -> {
            new ServerManagedFilePolicy().requireSafeRelativePath(path);
            if (!hash.matches("[0-9a-f]{64}") || sorted.put(path, hash) != null) {
                throw new IllegalArgumentException("Invalid Sculk server journal managed files");
            }
        });
        return java.util.Collections.unmodifiableMap(new LinkedHashMap<>(sorted));
    }

    private static JSONValue.JSONObject jsonHashes(final Map<String, String> hashes) {
        Map<String, JSONValue> values = new LinkedHashMap<>();
        hashes.forEach((path, hash) -> values.put(path, new JSONValue.JSONString(hash)));
        return new JSONValue.JSONObject(values);
    }

    private static Map<String, String> readHashes(final JSONValue.JSONObject object) {
        Map<String, String> result = new LinkedHashMap<>();
        object.values().forEach((path, value) -> result.put(path, value.asString()));
        return result;
    }
}
