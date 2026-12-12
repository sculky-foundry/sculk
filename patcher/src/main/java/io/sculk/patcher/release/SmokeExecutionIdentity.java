package io.sculk.patcher.release;

import io.sculk.patcher.io.SHA256Hasher;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** The actual game JVM, independently of the build JVM. */
public record SmokeExecutionIdentity(
    String platform,
    String vendor,
    String version,
    String releaseSHA256,
    String executableSHA256
) {
    private static final Pattern RELEASE_FIELD = Pattern.compile("([A-Z0-9_]+)=\"([^\"]*)\"");
    public static final List<String> REQUIRED_PLATFORMS = List.of(
        "win32-x64", "linux-x64", "linux-arm64", "darwin-x64", "darwin-arm64");

    public SmokeExecutionIdentity {
        if (platform == null || !REQUIRED_PLATFORMS.contains(platform) || vendor == null || vendor.isBlank()
            || vendor.contains("\n") || vendor.contains("\r") || version == null
            || Runtime.Version.parse(version).feature() != 25
            || Runtime.Version.parse(version).build().isEmpty()
            || releaseSHA256 == null || !releaseSHA256.matches("[0-9a-f]{64}")
            || executableSHA256 == null || !executableSHA256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Smoke execution requires an exact Java 25 build and host identity");
        }
    }

    public String bind(final String evidenceSHA256) {
        if (evidenceSHA256 == null || !evidenceSHA256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Invalid build evidence digest");
        }
        try {
            String value = String.join("\n", "sculk-smoke-execution-v1", evidenceSHA256,
                this.platform, this.vendor, this.version, this.releaseSHA256, this.executableSHA256);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    public static SmokeExecutionIdentity fromJavaHome(final Path home) throws IOException {
        Path release = home.resolve("release");
        Map<String, String> fields = new LinkedHashMap<>();
        for (String line : Files.readAllLines(release)) {
            if (line.isBlank()) {
                continue;
            }
            var match = RELEASE_FIELD.matcher(line);
            if (!match.matches() || fields.putIfAbsent(match.group(1), match.group(2)) != null) {
                throw new IllegalArgumentException("Malformed or duplicate Java release metadata");
            }
        }
        String os = switch (fields.getOrDefault("OS_NAME", "")) {
            case "Windows" -> "win32";
            case "Linux" -> "linux";
            case "Darwin" -> "darwin";
            default -> throw new IllegalArgumentException("Unsupported Java OS_NAME");
        };
        String arch = switch (fields.getOrDefault("OS_ARCH", "")) {
            case "amd64", "x86_64" -> "x64";
            case "aarch64" -> "arm64";
            default -> throw new IllegalArgumentException("Unsupported Java OS_ARCH");
        };
        String version = fields.get("JAVA_RUNTIME_VERSION");
        if (version == null) {
            throw new IllegalArgumentException("Missing Java runtime version");
        }
        Runtime.Version runtimeVersion = Runtime.Version.parse(version);
        Runtime.Version declaredVersion = Runtime.Version.parse(fields.getOrDefault("JAVA_VERSION", "0"));
        if (!runtimeVersion.version().equals(declaredVersion.version())
            || !runtimeVersion.pre().equals(declaredVersion.pre())
            || (declaredVersion.build().isPresent() && !runtimeVersion.equals(declaredVersion))) {
            throw new IllegalArgumentException("Conflicting Java release versions");
        }
        var hasher = new SHA256Hasher();
        return new SmokeExecutionIdentity(os + "-" + arch, fields.get("IMPLEMENTOR"), version,
            hasher.sha256(release), hasher.sha256(home.resolve("bin").resolve(os.equals("win32") ? "java.exe" : "java")));
    }
}
