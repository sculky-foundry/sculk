package io.sculk.patcher.release;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.io.SHA256Hasher;
import io.sculk.patcher.json.JSONValue;
import io.sculk.patcher.json.JSONWriter;
import io.sculk.patcher.validation.ValidationIdentity;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.Map;

public final class ManualSmokeEvidenceTemplateWriter {
    private final SHA256Hasher hasher;

    public ManualSmokeEvidenceTemplateWriter(final SHA256Hasher hasher) {
        this.hasher = hasher;
    }

    public void write(final Request request, final Path output) {
        if (!Files.isRegularFile(request.runtime())) {
            throw new PatcherException(
                "Cannot create smoke template for missing runtime " + request.runtime()
            );
        }
        Map<String, JSONValue> record = new LinkedHashMap<>();
        ValidationIdentity identity = request.identity();
        String runtimeSHA256 = this.hasher.sha256(request.runtime());
        if (!runtimeSHA256.equals(identity.runtimeSHA256())) {
            throw new PatcherException("Smoke template runtime does not match its validation identity");
        }
        record.put("sculkVersion", string(request.sculkVersion()));
        record.put("sourceCommitSha", identity.source().commitSHA()
            .<JSONValue>map(JSONValue.JSONString::new)
            .orElse(JSONValue.JSONNull.INSTANCE));
        record.put("workingTreeState", string(identity.source().workingTreeState().id()));
        record.put("canonicalSourceSha256", string(identity.source().canonicalSourceSHA256()));
        record.put("minecraftVersion", string(identity.minecraftVersion()));
        record.put("officialSourceVersion", string(identity.officialSourceVersion()));
        record.put("target", string(identity.target().id()));
        record.put("officialInputSha256", string(identity.officialInputSHA256()));
        record.put("patchSetSha256", string(identity.patchSetSHA256()));
        record.put("overlaySourceSha256", string(identity.overlaySourceSHA256()));
        record.put("runtimeSha256", string(runtimeSHA256));
        record.put("javaVendor", string(identity.javaVendor()));
        record.put("javaVersion", string(identity.javaVersion()));
        record.put("automatedVerification", string("passed"));
        record.put("evidenceIdentitySha256", string(identity.identitySHA256()));
        record.put("platform", string(request.platform()));
        if (request.execution() != null) {
            SmokeExecutionIdentity execution = request.execution();
            record.put("gameJavaVendor", string(execution.vendor()));
            record.put("gameJavaVersion", string(execution.version()));
            record.put("gameJavaReleaseSha256", string(execution.releaseSHA256()));
            record.put("gameJavaExecutableSha256", string(execution.executableSHA256()));
            record.put("executionIdentitySha256", string(execution.bind(identity.identitySHA256())));
        }
        record.put("status", string("pending"));
        record.put("observedAt", JSONValue.JSONNull.INSTANCE);
        record.put("observed", new JSONValue.JSONArray(java.util.List.of()));
        record.put(
            "launcherRuntimeVersion",
            identity.target() == RuntimeTarget.CLIENT
                ? string(request.launcherRuntimeVersion())
                : JSONValue.JSONNull.INSTANCE
        );
        record.put("integratedLogicalServerStatus", JSONValue.JSONNull.INSTANCE);
        record.put("reportReference", JSONValue.JSONNull.INSTANCE);
        record.put(
            "reason",
            string("Template only; no smoke execution has been observed.")
        );

        Map<String, JSONValue> root = new LinkedHashMap<>();
        root.put("schemaVersion", new JSONValue.JSONNumber("1"));
        root.put(
            "records",
            new JSONValue.JSONArray(java.util.List.of(new JSONValue.JSONObject(record)))
        );
        try {
            Files.writeString(
                output,
                JSONWriter.write(new JSONValue.JSONObject(root)),
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE
            );
        } catch (IOException exception) {
            throw new PatcherException("Failed to write manual smoke evidence template", exception);
        }
    }

    private static JSONValue.JSONString string(final String value) {
        return new JSONValue.JSONString(value);
    }

    public record Request(
        String sculkVersion,
        ValidationIdentity identity,
        Path runtime,
        String platform,
        String launcherRuntimeVersion,
        SmokeExecutionIdentity execution
    ) {
        public Request(String sculkVersion, ValidationIdentity identity, Path runtime,
                       String platform, String launcherRuntimeVersion) {
            this(sculkVersion, identity, runtime, platform, launcherRuntimeVersion, null);
        }

        public Request {
            if (execution != null && !execution.platform().equals(platform)) {
                throw new IllegalArgumentException("Template host differs from actual game JVM host");
            }
            if (identity == null
                || identity.automatedVerification() != ValidationIdentity.AutomatedVerificationResult.PASSED
                || identity.manualSmoke() != ValidationIdentity.ManualSmokeResult.NOT_RUN
                || !identity.source().cleanCommit()) {
                throw new IllegalArgumentException(
                    "Smoke template requires a clean source-freeze identity, passed automation, and no smoke result"
                );
            }
            if (identity.target() == RuntimeTarget.CLIENT
                && (launcherRuntimeVersion == null || launcherRuntimeVersion.isBlank())) {
                throw new IllegalArgumentException(
                    "Client smoke template requires launcher runtime version"
                );
            }
        }
    }
}
