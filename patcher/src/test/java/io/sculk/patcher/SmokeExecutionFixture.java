package io.sculk.patcher;

import io.sculk.patcher.json.*;
import io.sculk.patcher.release.SmokeExecutionIdentity;
import java.util.LinkedHashMap;

final class SmokeExecutionFixture {
    static JSONValue.JSONObject bind(JSONValue record, String platform) {
        var values = new LinkedHashMap<>(record.asObject().values());
        var execution = new SmokeExecutionIdentity(platform, "Synthetic game JVM", "25.0.1+8", "a".repeat(64), "b".repeat(64));
        values.put("platform", new JSONValue.JSONString(platform));
        values.put("gameJavaVendor", new JSONValue.JSONString(execution.vendor()));
        values.put("gameJavaVersion", new JSONValue.JSONString(execution.version()));
        values.put("gameJavaReleaseSha256", new JSONValue.JSONString(execution.releaseSHA256()));
        values.put("gameJavaExecutableSha256", new JSONValue.JSONString(execution.executableSHA256()));
        values.put("executionIdentitySha256", new JSONValue.JSONString(execution.bind(record.asObject().requiredString("evidenceIdentitySha256"))));
        return new JSONValue.JSONObject(values);
    }
    static String bind(String record, String platform) {
        return JSONWriter.writeCompact(bind(JSONParser.parse(record), platform));
    }
}
