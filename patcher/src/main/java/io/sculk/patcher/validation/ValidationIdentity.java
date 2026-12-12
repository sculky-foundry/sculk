package io.sculk.patcher.validation;

import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.json.JSONValue;
import io.sculk.patcher.json.JSONWriter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

public record ValidationIdentity(
    SourceTreeIdentity source,
    String minecraftVersion,
    String officialSourceVersion,
    String officialInputSHA256,
    String patchSetSHA256,
    String overlaySourceSHA256,
    RuntimeTarget target,
    String javaVendor,
    String javaVersion,
    String runtimeSHA256,
    AutomatedVerificationResult automatedVerification,
    ManualSmokeResult manualSmoke
) {
    public ValidationIdentity {
        if (source == null
            || minecraftVersion == null || minecraftVersion.isBlank()
            || officialSourceVersion == null || officialSourceVersion.isBlank()
            || !sha256(officialInputSHA256)
            || !sha256(patchSetSHA256)
            || !sha256(overlaySourceSHA256)
            || target == null
            || javaVendor == null || javaVendor.isBlank()
            || javaVersion == null || javaVersion.isBlank()
            || !sha256(runtimeSHA256)
            || automatedVerification == null
            || manualSmoke == null) {
            throw new IllegalArgumentException("Invalid content-addressed validation identity");
        }
    }

    public String identitySHA256() {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(
                JSONWriter.writeCompact(this.toJson()).getBytes(StandardCharsets.UTF_8)
            ));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    public JSONValue.JSONObject toJson() {
        Map<String, JSONValue> root = new LinkedHashMap<>();
        root.put("identitySchema", string("sculk-validation-content-v2"));
        root.put("canonicalSourceSha256", string(this.source.canonicalSourceSHA256()));
        root.put("minecraftVersion", string(this.minecraftVersion));
        root.put("officialSourceVersion", string(this.officialSourceVersion));
        root.put("officialInputSha256", string(this.officialInputSHA256));
        root.put("patchSetSha256", string(this.patchSetSHA256));
        root.put("overlaySourceSha256", string(this.overlaySourceSHA256));
        root.put("target", string(this.target.id()));
        root.put("javaVendor", string(this.javaVendor));
        root.put("javaVersion", string(this.javaVersion));
        root.put("runtimeSha256", string(this.runtimeSHA256));
        root.put("automatedVerification", string(this.automatedVerification.id));
        root.put("manualSmoke", string(this.manualSmoke.id));
        return new JSONValue.JSONObject(root);
    }

    public ValidationIdentity withSource(final SourceTreeIdentity value) {
        return new ValidationIdentity(
            value,
            this.minecraftVersion,
            this.officialSourceVersion,
            this.officialInputSHA256,
            this.patchSetSHA256,
            this.overlaySourceSHA256,
            this.target,
            this.javaVendor,
            this.javaVersion,
            this.runtimeSHA256,
            this.automatedVerification,
            this.manualSmoke
        );
    }

    private static boolean sha256(final String value) {
        return value != null && value.matches("[0-9a-f]{64}");
    }

    private static JSONValue.JSONString string(final String value) {
        return new JSONValue.JSONString(value);
    }

    public enum AutomatedVerificationResult {
        NOT_RUN("not-run"),
        PASSED("passed"),
        FAILED("failed");

        private final String id;

        AutomatedVerificationResult(final String id) {
            this.id = id;
        }

        public String id() {
            return this.id;
        }

        public static AutomatedVerificationResult parse(final String value) {
            return java.util.Arrays.stream(values())
                .filter(candidate -> candidate.id.equals(value))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Invalid automated verification result"));
        }
    }

    public enum ManualSmokeResult {
        NOT_RUN("not-run"),
        PASSED("passed"),
        FAILED("failed"),
        RETEST_REQUIRED("retest-required");

        private final String id;

        ManualSmokeResult(final String id) {
            this.id = id;
        }

        public String id() {
            return this.id;
        }

        public static ManualSmokeResult parse(final String value) {
            return java.util.Arrays.stream(values())
                .filter(candidate -> candidate.id.equals(value))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Invalid manual smoke result"));
        }
    }
}
