package io.sculk.patcher.adapter;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.json.JSONValue;
import io.sculk.patcher.json.JSONWriter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

public final class ResolvedPatchContractFingerprint {
    private ResolvedPatchContractFingerprint() {
    }

    public static String sha256(final List<JSONValue.JSONObject> resolvedSteps) {
        if (resolvedSteps.isEmpty()) {
            throw new PatcherException("Cannot fingerprint an empty resolved patch contract");
        }
        List<JSONValue> canonicalSteps = resolvedSteps.stream()
            .map(ResolvedPatchContractFingerprint::canonicalize)
            .toList();
        Map<String, JSONValue> root = new TreeMap<>();
        root.put("steps", new JSONValue.JSONArray(canonicalSteps));
        byte[] bytes = JSONWriter.writeCompact(new JSONValue.JSONObject(root)).getBytes(StandardCharsets.UTF_8);
        return sha256(bytes);
    }

    static String sha256(final byte[] bytes) {
        try {
            return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    static JSONValue canonicalize(final JSONValue value) {
        return switch (value) {
            case JSONValue.JSONObject object -> {
                Map<String, JSONValue> sorted = new TreeMap<>();
                object.values().forEach((key, child) -> sorted.put(key, canonicalize(child)));
                yield new JSONValue.JSONObject(sorted);
            }
            case JSONValue.JSONArray array -> {
                List<JSONValue> values = new ArrayList<>(array.values().size());
                array.values().forEach(child -> values.add(canonicalize(child)));
                yield new JSONValue.JSONArray(values);
            }
            default -> value;
        };
    }
}
