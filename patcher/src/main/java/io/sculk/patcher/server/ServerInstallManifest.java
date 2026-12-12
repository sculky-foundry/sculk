package io.sculk.patcher.server;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.json.JSONParser;
import io.sculk.patcher.json.JSONValue;
import io.sculk.patcher.json.JSONWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

public record ServerInstallManifest(
    int schemaVersion,
    String sculkVersion,
    String minecraftVersion,
    String target,
    Instant installedAt,
    String runtimeSHA256,
    String transactionID,
    ServerLauncherPlatform platform,
    Optional<Path> javaHome,
    Map<String, String> managedFiles
) {
    private static final Set<String> FIELDS = Set.of(
        "schemaVersion",
        "sculkVersion",
        "minecraftVersion",
        "target",
        "installedAt",
        "runtimeSha256",
        "transactionId",
        "platform",
        "javaHome",
        "managedFiles"
    );

    public ServerInstallManifest {
        if (schemaVersion != 1) {
            throw new IllegalArgumentException("Unsupported server install manifest schema");
        }
        if (sculkVersion == null || sculkVersion.isBlank()
            || minecraftVersion == null || minecraftVersion.isBlank()
            || !"server".equals(target)
            || installedAt == null
            || transactionID == null || transactionID.isBlank()
            || platform == null) {
            throw new IllegalArgumentException("Invalid server install manifest identity");
        }
        requireSHA256(runtimeSHA256, "runtimeSha256");
        javaHome = javaHome == null
            ? Optional.empty()
            : javaHome.map(path -> path.toAbsolutePath().normalize());
        TreeMap<String, String> checked = new TreeMap<>();
        ServerManagedFilePolicy policy = new ServerManagedFilePolicy();
        for (Map.Entry<String, String> entry : managedFiles.entrySet()) {
            policy.requireSafeRelativePath(entry.getKey());
            requireSHA256(entry.getValue(), "managedFiles." + entry.getKey());
            if (checked.put(entry.getKey(), entry.getValue()) != null) {
                throw new IllegalArgumentException("Duplicate managed server path");
            }
        }
        managedFiles = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(checked));
    }

    public String toJSON() {
        Map<String, JSONValue> root = new LinkedHashMap<>();
        root.put("schemaVersion", new JSONValue.JSONNumber(Integer.toString(this.schemaVersion)));
        root.put("sculkVersion", new JSONValue.JSONString(this.sculkVersion));
        root.put("minecraftVersion", new JSONValue.JSONString(this.minecraftVersion));
        root.put("target", new JSONValue.JSONString(this.target));
        root.put("installedAt", new JSONValue.JSONString(this.installedAt.toString()));
        root.put("runtimeSha256", new JSONValue.JSONString(this.runtimeSHA256));
        root.put("transactionId", new JSONValue.JSONString(this.transactionID));
        root.put("platform", new JSONValue.JSONString(this.platform.name().toLowerCase(java.util.Locale.ROOT)));
        root.put(
            "javaHome",
            this.javaHome.<JSONValue>map(path -> new JSONValue.JSONString(path.toString()))
                .orElse(JSONValue.JSONNull.INSTANCE)
        );
        Map<String, JSONValue> files = new LinkedHashMap<>();
        this.managedFiles.forEach((path, hash) -> files.put(path, new JSONValue.JSONString(hash)));
        root.put("managedFiles", new JSONValue.JSONObject(files));
        return JSONWriter.write(new JSONValue.JSONObject(root));
    }

    public void write(final Path path) {
        try {
            Files.createDirectories(path.getParent());
            Files.writeString(path, this.toJSON(), StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new PatcherException("Failed to write Sculk server install manifest", exception);
        }
    }

    public static ServerInstallManifest read(final Path path) {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new PatcherException("Sculk server install manifest is missing: " + path);
        }
        try {
            JSONValue.JSONObject root = JSONParser.parse(Files.readString(path)).asObject();
            root.requireOnlyFields(FIELDS, "$serverInstall");
            Map<String, String> managed = new LinkedHashMap<>();
            root.requiredObject("managedFiles").values().forEach((name, value) ->
                managed.put(name, value.asString())
            );
            Optional<Path> javaHome = root.required("javaHome") instanceof JSONValue.JSONNull
                ? Optional.empty()
                : Optional.of(Path.of(root.requiredString("javaHome")));
            return new ServerInstallManifest(
                Math.toIntExact(root.requiredLong("schemaVersion")),
                root.requiredString("sculkVersion"),
                root.requiredString("minecraftVersion"),
                root.requiredString("target"),
                Instant.parse(root.requiredString("installedAt")),
                root.requiredString("runtimeSha256"),
                root.requiredString("transactionId"),
                ServerLauncherPlatform.valueOf(root.requiredString("platform").toUpperCase(java.util.Locale.ROOT)),
                javaHome,
                managed
            );
        } catch (IOException | IllegalArgumentException | IllegalStateException exception) {
            throw new PatcherException("Invalid Sculk server install manifest: " + path, exception);
        }
    }

    private static void requireSHA256(final String value, final String field) {
        if (value == null || !value.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Invalid SHA-256 at " + field);
        }
    }
}
