package io.sculk.patcher.release;

import io.sculk.patcher.json.JSONValue;
import io.sculk.patcher.json.JSONWriter;
import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;

/** Reads a game JVM; does not start it or claim that smoke tests passed. */
public final class CaptureSmokeRuntimeMain {
    private CaptureSmokeRuntimeMain() { }

    public static void main(final String[] args) throws IOException {
        if (args.length != 2) {
            throw new IllegalArgumentException("Expected game Java home and build evidence SHA-256");
        }
        var identity = SmokeExecutionIdentity.fromJavaHome(Path.of(args[0]));
        var record = new LinkedHashMap<String, JSONValue>();
        record.put("platform", new JSONValue.JSONString(identity.platform()));
        record.put("gameJavaVendor", new JSONValue.JSONString(identity.vendor()));
        record.put("gameJavaVersion", new JSONValue.JSONString(identity.version()));
        record.put("gameJavaReleaseSha256", new JSONValue.JSONString(identity.releaseSHA256()));
        record.put("gameJavaExecutableSha256", new JSONValue.JSONString(identity.executableSHA256()));
        record.put("executionIdentitySha256", new JSONValue.JSONString(identity.bind(args[1])));
        System.out.print(JSONWriter.write(new JSONValue.JSONObject(record)));
    }
}
