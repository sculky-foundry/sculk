package io.sculk.installer;

import io.sculk.patcher.json.JSONValue;
import io.sculk.patcher.json.JSONWriter;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

record InstallerEvent(String type, Map<String, JSONValue> fields) {
    InstallerEvent {
        if (type == null || type.isBlank()) {
            throw new IllegalArgumentException("Installer event type is required");
        }
        fields = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(fields));
    }

    static InstallerEvent phase(final String name) {
        return new InstallerEvent(
            "phase",
            Map.of("name", new JSONValue.JSONString(name))
        );
    }

    static InstallerEvent artifact(
        final String target,
        final Path path,
        final String sha256
    ) {
        Map<String, JSONValue> fields = new LinkedHashMap<>();
        fields.put("target", new JSONValue.JSONString(target));
        fields.put("path", new JSONValue.JSONString(path.toAbsolutePath().normalize().toString()));
        fields.put("sha256", new JSONValue.JSONString(sha256));
        return new InstallerEvent("artifact", fields);
    }

    static InstallerEvent warning(final String code, final String message) {
        Map<String, JSONValue> fields = new LinkedHashMap<>();
        fields.put("code", new JSONValue.JSONString(code));
        fields.put("message", new JSONValue.JSONString(message));
        return new InstallerEvent("warning", fields);
    }

    static InstallerEvent error(
        final String code,
        final String message
    ) {
        Map<String, JSONValue> fields = new LinkedHashMap<>();
        fields.put("code", new JSONValue.JSONString(code));
        fields.put("message", new JSONValue.JSONString(message == null ? "" : message));
        return new InstallerEvent("error", fields);
    }

    static InstallerEvent result(
        final String status,
        final int exitCode,
        final String message
    ) {
        Map<String, JSONValue> fields = new LinkedHashMap<>();
        fields.put("status", new JSONValue.JSONString(status));
        fields.put("exitCode", new JSONValue.JSONNumber(Integer.toString(exitCode)));
        if (message != null && !message.isBlank()) {
            fields.put("message", new JSONValue.JSONString(message));
        }
        return new InstallerEvent("result", fields);
    }

    String toJSONLine() {
        Map<String, JSONValue> root = new LinkedHashMap<>();
        root.put("type", new JSONValue.JSONString(this.type));
        root.putAll(this.fields);
        return JSONWriter.writeCompact(new JSONValue.JSONObject(root));
    }
}
