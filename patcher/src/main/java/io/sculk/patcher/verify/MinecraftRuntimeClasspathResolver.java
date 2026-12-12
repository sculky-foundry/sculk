package io.sculk.patcher.verify;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.io.SHA1Verifier;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.json.JSONParser;
import io.sculk.patcher.json.JSONValue;
import io.sculk.patcher.mojang.DownloadDescriptor;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

public final class MinecraftRuntimeClasspathResolver {
    private static final Pattern VERSION_ID = Pattern.compile("[A-Za-z0-9._-]+");

    private final WorkspacePathValidator pathValidator;
    private final SHA1Verifier sha1Verifier;

    public MinecraftRuntimeClasspathResolver(
        final WorkspacePathValidator pathValidator,
        final SHA1Verifier sha1Verifier
    ) {
        this.pathValidator = pathValidator;
        this.sha1Verifier = sha1Verifier;
    }

    public List<Path> resolve(final Path minecraftDirectory, final String sourceVersion) {
        return this.resolve(minecraftDirectory, sourceVersion, null);
    }

    public List<Path> resolve(
        final Path minecraftDirectory,
        final String sourceVersion,
        final VerificationLibraryAcquirer missingLibraryAcquirer
    ) {
        if (minecraftDirectory == null || sourceVersion == null || !VERSION_ID.matcher(sourceVersion).matches()) {
            throw new IllegalArgumentException("Minecraft runtime classpath resolution requires a safe source version and directory");
        }
        Path versionJSON = this.pathValidator.resolveInside(
            minecraftDirectory,
            Path.of("versions", sourceVersion, sourceVersion + ".json")
        );
        if (!Files.isRegularFile(versionJSON)) {
            throw new PatcherException(
                "SCULK-JVM-002 Missing exact launcher version metadata required for JVM verification: " + versionJSON
            );
        }

        final JSONValue.JSONObject metadata;
        try {
            metadata = JSONParser.parse(Files.readString(versionJSON)).asObject();
        } catch (IOException exception) {
            throw new PatcherException("SCULK-JVM-002 Failed to read launcher version metadata: " + versionJSON, exception);
        }
        String metadataID = metadata.requiredString("id");
        if (!sourceVersion.equals(metadataID)) {
            throw new PatcherException(
                "SCULK-JVM-002 Launcher version metadata mismatch: expected " + sourceVersion + ", got " + metadataID
            );
        }

        Path librariesRoot = this.pathValidator.resolveInside(minecraftDirectory, Path.of("libraries"));
        Set<Path> resolved = new LinkedHashSet<>();
        int libraryIndex = 0;
        for (JSONValue value : metadata.requiredArray("libraries").values()) {
            JSONValue.JSONObject library = value.asObject();
            String path = "$.libraries[" + libraryIndex + "]";
            libraryIndex++;
            if (!appliesToCurrentRuntime(library, path)) {
                continue;
            }
            JSONValue.JSONObject downloads = library.optional("downloads")
                .map(JSONValue::asObject)
                .orElse(null);
            if (downloads == null) {
                continue;
            }
            JSONValue.JSONObject artifact = downloads.optional("artifact")
                .map(JSONValue::asObject)
                .orElse(null);
            if (artifact == null) {
                continue;
            }
            String relativePath = artifact.requiredString("path").replace('/', java.io.File.separatorChar);
            Path jar = this.pathValidator.resolveInside(librariesRoot, Path.of(relativePath));
            if (!Files.isRegularFile(jar)) {
                if (missingLibraryAcquirer == null) {
                    throw new PatcherException(
                        "SCULK-JVM-002 Missing exact launcher library required for JVM verification: " + jar
                    );
                }
                String downloadPath = artifact.requiredString("path");
                jar = missingLibraryAcquirer.acquire(
                    downloadPath,
                    new DownloadDescriptor(
                        URI.create(artifact.requiredString("url")),
                        artifact.requiredString("sha1"),
                        artifact.requiredLong("size")
                    )
                );
            }
            this.sha1Verifier.verify(jar, artifact.requiredString("sha1"), artifact.requiredLong("size"));
            resolved.add(jar);
        }
        if (resolved.isEmpty()) {
            throw new PatcherException(
                "SCULK-JVM-002 Launcher metadata provided no active runtime libraries for " + sourceVersion
            );
        }
        return List.copyOf(resolved);
    }

    @FunctionalInterface
    public interface VerificationLibraryAcquirer {
        Path acquire(String relativePath, DownloadDescriptor descriptor);
    }

    private static boolean appliesToCurrentRuntime(final JSONValue.JSONObject library, final String path) {
        JSONValue.JSONArray rules = library.optional("rules").map(JSONValue::asArray).orElse(null);
        if (rules == null) {
            return true;
        }
        boolean allowed = false;
        int ruleIndex = 0;
        for (JSONValue value : rules.values()) {
            JSONValue.JSONObject rule = value.asObject();
            if (matchesRule(rule, path + ".rules[" + ruleIndex + "]")) {
                String action = rule.requiredString("action");
                if (!action.equals("allow") && !action.equals("disallow")) {
                    throw new PatcherException("SCULK-JVM-002 Unknown launcher rule action at " + path + ": " + action);
                }
                allowed = action.equals("allow");
            }
            ruleIndex++;
        }
        return allowed;
    }

    private static boolean matchesRule(final JSONValue.JSONObject rule, final String path) {
        if (rule.optional("features").isPresent()) {
            return false;
        }
        JSONValue.JSONObject os = rule.optional("os").map(JSONValue::asObject).orElse(null);
        if (os == null) {
            return true;
        }
        String requiredName = os.optional("name").map(JSONValue::asString).orElse(null);
        if (requiredName != null && !requiredName.equals(currentOSName())) {
            return false;
        }
        String requiredArchitecture = os.optional("arch").map(JSONValue::asString).orElse(null);
        if (requiredArchitecture != null && !requiredArchitecture.equals(currentArchitecture())) {
            return false;
        }
        String versionPattern = os.optional("version").map(JSONValue::asString).orElse(null);
        if (versionPattern != null) {
            try {
                if (!Pattern.compile(versionPattern).matcher(System.getProperty("os.version", "")).find()) {
                    return false;
                }
            } catch (PatternSyntaxException exception) {
                throw new PatcherException("SCULK-JVM-002 Invalid launcher OS version rule at " + path, exception);
            }
        }
        if (os.optional("versionRange").isPresent()) {
            throw new PatcherException("SCULK-JVM-002 Unsupported launcher OS versionRange rule at " + path);
        }
        return true;
    }

    private static String currentOSName() {
        String name = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (name.contains("win")) {
            return "windows";
        }
        if (name.contains("mac") || name.contains("darwin")) {
            return "osx";
        }
        if (name.contains("linux")) {
            return "linux";
        }
        throw new PatcherException("SCULK-JVM-002 Unsupported operating system for launcher rule resolution: " + name);
    }

    private static String currentArchitecture() {
        String architecture = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        return switch (architecture) {
            case "amd64", "x86_64" -> "x86_64";
            case "x86", "i386", "i486", "i586", "i686" -> "x86";
            case "aarch64", "arm64" -> "arm64";
            default -> architecture;
        };
    }
}
