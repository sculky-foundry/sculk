package io.sculk.patcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.json.JSONParser;
import io.sculk.patcher.json.JSONValue;
import io.sculk.patcher.release.ReleaseStatus;
import io.sculk.patcher.verify.ValidationStatusLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class RepositoryConsolidationPolicyJUnitTest {
    private static final Set<String> ACTIVE_MANIFESTS = Set.of(
        "manual-smoke-evidence.json",
        "publication-policy.json",
        "release-artifact-policy.json",
        "release-license-state.json",
        "release-radar-policy.json",
        "runtime-safety-policy.json",
        "supported-versions.json",
        "target-capabilities.json",
        "validation-status.json"
    );

    @TempDir
    Path tempRoot;

    @Test
    void activeManifestSetIsSmallAuthoritativeAndStrictJson() throws Exception {
        try (Stream<Path> files = Files.list(Path.of("manifests"))) {
            assertEquals(
                ACTIVE_MANIFESTS,
                files.filter(Files::isRegularFile)
                    .map(path -> path.getFileName().toString())
                    .collect(java.util.stream.Collectors.toUnmodifiableSet())
            );
        }
        for (Path root : List.of(Path.of("manifests"), Path.of("patches"))) {
            try (Stream<Path> files = Files.walk(root)) {
                for (Path file : files.filter(Files::isRegularFile).filter(path -> path.toString().endsWith(".json")).toList()) {
                    JSONParser.parse(Files.readString(file));
                }
            }
        }
    }

    @Test
    void supportedVersionCompositionHasOneAuthoritativeManifest() {
        assertTrue(Files.isRegularFile(Path.of("manifests", "supported-versions.json")));
        assertFalse(Files.exists(Path.of("installer", "manifests", "supported-versions.json")));
    }

    @Test
    void validationStatusUsesOnlyCanonicalTargetsAndHonestEvidenceLevels() {
        var catalog = new ValidationStatusLoader().load(Path.of("manifests", "validation-status.json"));
        assertEquals(List.of("26.1", "26.1.1", "26.1.2", "26.2", "26.3", "26.4"), catalog.versions());
        assertEquals(12, catalog.entries().size());
        assertTrue(catalog.entries().stream().allMatch(entry -> Set.of(RuntimeTarget.CLIENT, RuntimeTarget.SERVER).contains(entry.target())));
        assertTrue(catalog.entries().stream()
            .allMatch(entry -> ReleaseStatus.INSPECTED == entry.status()));
        assertFalse(catalog.require("26.3", RuntimeTarget.CLIENT).preview());
        assertEquals("26.3", catalog.require("26.3", RuntimeTarget.SERVER).officialSourceVersion());
        assertFalse(catalog.require("26.4", RuntimeTarget.CLIENT).preview());
        assertEquals("26.4", catalog.require("26.4", RuntimeTarget.SERVER).officialSourceVersion());
    }

    @Test
    void publicStatusSourcesAgreeThatCurrentEvidenceIsConservativeAndUnpublished() throws Exception {
        JSONValue.JSONObject manifest = JSONParser.parse(
            Files.readString(Path.of("manifests", "validation-status.json"))
        ).asObject();
        assertEquals(1L, manifest.requiredLong("schemaVersion"));
        assertEquals(
            Set.of(
                "implementationReady",
                "builds",
                "automatedTestsPassed",
                "validated",
                "published",
                "publiclyUsable"
            ),
            manifest.requiredObject("terminology").values().keySet()
        );
        for (JSONValue versionValue : manifest.requiredObject("versions").values().values()) {
            JSONValue.JSONObject version = versionValue.asObject();
            for (String target : List.of("client", "server")) {
                JSONValue.JSONObject state = version.requiredObject(target);
                assertEquals("inspected", state.requiredString("status"));
                assertTrue(state.required("evidenceIdentitySha256") instanceof JSONValue.JSONNull);
            }
        }

        String readme = Files.readString(Path.of("README.md"));
        String overview = Files.readString(Path.of("docs", "public", "PRODUCT-OVERVIEW.md"));
        String validation = Files.readString(Path.of("docs", "public", "RELEASE-VALIDATION.md"));
        String publicStatus = String.join("\n", readme, overview, validation);
        assertFalse(publicStatus.contains("`VALIDATED`"));
        assertFalse(publicStatus.contains("`SMOKE PASSED`"));
        assertFalse(readme.contains("npm/bin/sculk"));
        assertFalse(readme.contains("| GitHub Release | `READY`"));
        assertTrue(readme.contains("**Availability** · You can build Sculk from source"));
        assertTrue(readme.contains("Local builds do not establish gameplay validation."));
        assertTrue(publicStatus.contains("manual smoke evidence catalogue is empty"));
    }

    @Test
    void withdrawnFilesAndPlanningSurfacesAreAbsent() {
        List<Path> forbidden = List.of(
            Path.of("tools", "Test-SculkClientChunkApplyTelemetry.ps1"),
            Path.of("tools", "Measure-SculkIntegratedParallelTick.ps1"),
            Path.of("tools", "New-TechnicalPreviewCandidate.ps1"),
            Path.of("tools", "New-ReleaseCandidateManifestDryRun.ps1"),
            Path.of("overlays", "client-integrated-server"),
            Path.of("patches", "client-integrated-server"),
            Path.of("patcher", "src", "main", "java", "io", "sculk", "patcher", "install", "DownloadOnlyInstaller.java")
        );
        forbidden.forEach(path -> assertFalse(Files.exists(path), () -> "Withdrawn path remains: " + path));
    }

    @Test
    void currentFacingSourcesDoNotExposeOldTargetIdentities() throws Exception {
        List<Path> roots = List.of(
            Path.of("patcher", "src", "main"),
            Path.of("installer", "src", "main"),
            Path.of("manifests"),
            Path.of("patches"),
            Path.of("overlays"),
            Path.of("tools")
        );
        List<String> violations = new java.util.ArrayList<>();
        for (Path root : roots) {
            try (Stream<Path> files = Files.walk(root)) {
                for (Path file : files.filter(Files::isRegularFile).toList()) {
                    if (file.endsWith(Path.of("RuntimeTargetCompatibilityParser.java"))) {
                        continue;
                    }
                    String name = file.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
                    if (List.of(".java", ".json", ".properties", ".md", ".ps1", ".bat", ".kts", ".txt")
                        .stream().noneMatch(name::endsWith)) {
                        continue;
                    }
                    String text = Files.readString(file);
                    if (text.contains("client-integrated-server")
                        || text.contains("dedicated-server")
                        || text.contains("--download-only")) {
                        violations.add(file.toString());
                    }
                }
            }
        }
        assertEquals(List.of(), violations);
    }

    @Test
    void gitignoreAndSourceAuditAreAllowlistBased() throws Exception {
        String gitignore = Files.readString(Path.of(".gitignore"));
        for (String rule : List.of(
            "/.cache/", "/.generated/", "/.gradle/", "/.idea/", "/.secrets/", "/.vscode/", "/_/",
            "**/build/",
            "*.log", "*.hprof", "*.tmp", "*.bak", "*.class", "*.jar",
            "!gradle/wrapper/gradle-wrapper.jar"
        )) {
            assertTrue(gitignore.lines().anyMatch(rule::equals), () -> "Missing .gitignore rule " + rule);
        }
        assertFalse(gitignore.lines().anyMatch("**/.*/"::equals));
        String build = Files.readString(Path.of("build.gradle.kts"));
        String sourceAuditIncludes = build.substring(
            build.indexOf("val sourceAuditIncludes"),
            build.indexOf("val sourceAuditExcludes")
        );
        assertTrue(build.contains("sourceAuditIncludes"));
        assertFalse(sourceAuditIncludes.contains("\"githooks/**\""));
        assertTrue(sourceAuditIncludes.contains("\"scripts/**\""));
        assertTrue(sourceAuditIncludes.contains("\".github/**\""));
        assertTrue(build.contains("sourceAuditExcludes"));
        assertTrue(build.contains("verifySourceAuditArchive"));
        assertTrue(build.contains("name.startsWith(\"_/\")"));
        assertTrue(build.contains("name.startsWith(\".cache/\")"));
        assertTrue(build.contains("name.startsWith(\".generated/\")"));
        assertTrue(build.contains("\"purge-minecraft-artifacts.json\""));
        assertTrue(build.contains("\"verify-no-minecraft-artifacts.json\""));
        assertTrue(build.contains("\"workspace-hygiene.json\""));
    }

    @Test
    void sourceBoundaryContainsNoMinecraftOrGeneratedJarCandidates() throws Exception {
        List<Path> violations = new java.util.ArrayList<>();
        try (Stream<Path> files = Files.walk(Path.of("."))) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                Path normalized = file.toAbsolutePath().normalize();
                String relative = Path.of(".").toAbsolutePath().normalize().relativize(normalized)
                    .toString().replace('\\', '/');
                if (relative.equals("gradle/wrapper/gradle-wrapper.jar")
                    || relative.startsWith("_/")
                    || relative.startsWith(".cache/")
                    || relative.startsWith(".generated/")
                    || relative.startsWith(".gradle/")
                    || relative.startsWith("build/")
                    || relative.contains("/build/")) {
                    continue;
                }
                if (relative.endsWith(".jar") || relative.endsWith(".class")) {
                    violations.add(file);
                }
            }
        }
        assertEquals(List.of(), violations);
    }

    @Test
    void validationSchemaRejectsThirdPublicTarget() throws Exception {
        Path manifest = this.tempRoot.resolve("validation-status.json");
        String invalid = Files.readString(Path.of("manifests", "validation-status.json")).replace(
            "\"targets\": [\"client\", \"server\"]",
            "\"targets\": [\"client\", \"server\", \"integrated-server\"]"
        );
        Files.writeString(manifest, invalid);
        assertThrows(PatcherException.class, () -> new ValidationStatusLoader().load(manifest));
    }
}
