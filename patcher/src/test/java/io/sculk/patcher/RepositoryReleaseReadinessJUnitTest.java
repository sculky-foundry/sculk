package io.sculk.patcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.io.SHA256Hasher;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.json.JSONValue;
import io.sculk.patcher.json.JSONWriter;
import io.sculk.patcher.release.ReleaseReadinessStatus;
import io.sculk.patcher.release.RepositoryReleaseReadinessRequest;
import io.sculk.patcher.release.RepositoryReleaseReadinessResult;
import io.sculk.patcher.release.RepositoryReleaseReadinessService;
import io.sculk.patcher.validation.CanonicalSourceIdentityService;
import io.sculk.patcher.validation.SourceTreeIdentity;
import io.sculk.patcher.validation.ValidationIdentity;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class RepositoryReleaseReadinessJUnitTest {
    private static final List<String> REQUIRED_MANIFESTS = List.of(
        "supported-versions.json",
        "validation-status.json",
        "manual-smoke-evidence.json",
        "release-license-state.json",
        "release-artifact-policy.json"
    );

    @TempDir
    Path workspace;

    @BeforeEach
    void prepareWorkspace() throws Exception {
        Path manifests = Files.createDirectories(this.workspace.resolve("manifests"));
        for (String name : REQUIRED_MANIFESTS) {
            Files.copy(
                Path.of("manifests", name),
                manifests.resolve(name),
                StandardCopyOption.REPLACE_EXISTING
            );
        }
        Files.copy(Path.of("LICENSE"), this.workspace.resolve("LICENSE"), StandardCopyOption.REPLACE_EXISTING);
        Path distributions = Files.createDirectories(this.workspace.resolve(Path.of("build", "distributions")));
        Files.writeString(distributions.resolve("sculk-tooling.zip"), "synthetic tooling");
        Files.writeString(distributions.resolve("sculk-source-audit.zip"), "synthetic source");
        this.writeChecksums(false);
    }

    @Test
    void approvedLicenseDoesNotOverrideMissingManualSmokeEvidence() throws Exception {
        RepositoryReleaseReadinessResult result = this.evaluate();

        assertEquals("1.0.0", result.sculkVersion());
        assertEquals("26.4", result.recommendedMinecraftVersion());
        assertEquals(ReleaseReadinessStatus.READY, result.localOperability().status());
        assertTrue(result.localOperability().blockers().isEmpty());
        assertEquals(ReleaseReadinessStatus.BLOCKED, result.publicDistribution().status());
        assertEquals(ReleaseReadinessStatus.BLOCKED, result.status());
        assertEquals("", result.sourceCommitSHA());
        assertEquals("unavailable", result.workingTreeState());
        assertTrue(result.canonicalSourceSHA256().matches("[0-9a-f]{64}"));
        assertFalse(check(result, "release-source-identity").passed());
        assertTrue(result.blockers().contains(
            "public distribution requires an exact clean content-addressed source identity"
        ));
        assertFalse(result.blockers().contains("release licence is not approved for publication"));
        assertTrue(check(result, "release-license").passed());
        assertTrue(result.blockers().contains("stable target validation evidence is incomplete"));
        assertFalse(check(result, "validation-evidence").passed());
        assertTrue(result.blockers().contains("stable target manual smoke evidence is incomplete"));
        assertTrue(check(result, "release-artifact-sha256").passed());
        assertEquals(2, result.artifactSHA256().size());
    }

    @Test
    void checksumMismatchBlocksPublication() throws Exception {
        this.writeChecksums(true);

        RepositoryReleaseReadinessResult result = this.evaluate();

        assertEquals(ReleaseReadinessStatus.BLOCKED, result.status());
        assertEquals(ReleaseReadinessStatus.BLOCKED, result.localOperability().status());
        assertFalse(check(result, "release-artifact-sha256").passed());
        assertTrue(check(result, "release-artifact-sha256").detail().contains("SHA-256 mismatch"));
    }

    @Test
    void trackedFinalEvidenceCanReachReadyWithoutCommitSelfReference() throws Exception {
        Path repository = Files.createDirectories(this.workspace.resolve("evidence-repository"));
        git(repository, "init");
        Files.writeString(repository.resolve(".gitignore"), "build/\n.secrets/\n");
        write(repository, "patcher/src/main/java/io/sculk/patcher/ReadySource.java", "package io.sculk.patcher; final class ReadySource {}\n");
        writeReadyControlPlane(repository);
        git(repository, "add", ".");
        gitCommit(repository, "source freeze");

        CanonicalSourceIdentityService sourceService = new CanonicalSourceIdentityService();
        SourceTreeIdentity sourceFreeze = sourceService.identify(repository);
        ValidationIdentity client = evidenceIdentity(sourceFreeze, RuntimeTarget.CLIENT, hash('6'));
        ValidationIdentity server = evidenceIdentity(sourceFreeze, RuntimeTarget.SERVER, hash('7'));
        writeValidation(repository, client, server);
        writeManualEvidence(repository, client, server);
        git(repository, "add", "manifests/validation-status.json", "manifests/manual-smoke-evidence.json");
        gitCommit(repository, "record final evidence");

        provisionReadinessArtifacts(repository);
        String evidenceCommit = head(repository);
        RepositoryReleaseReadinessResult ready = evaluate(repository, evidenceCommit);
        assertEquals(ReleaseReadinessStatus.READY, ready.localOperability().status());
        assertEquals(ReleaseReadinessStatus.READY, ready.publicDistribution().status());
        assertTrue(check(ready, "release-source-identity").passed());
        assertTrue(check(ready, "manual-smoke-evidence").passed());
        assertEquals(
            sourceFreeze.canonicalSourceSHA256(),
            ready.canonicalSourceSHA256()
        );
        assertFalse(sourceFreeze.commitSHA().orElseThrow().equals(evidenceCommit));

        String allHosts = Files.readString(repository.resolve("manifests/manual-smoke-evidence.json"));
        var parsed = io.sculk.patcher.json.JSONParser.parse(allHosts).asObject();
        var incomplete = new LinkedHashMap<>(parsed.values());
        incomplete.put("records", new JSONValue.JSONArray(parsed.requiredArray("records").values().stream()
            .filter(value -> !value.asObject().requiredString("platform").equals("darwin-arm64")).toList()));
        write(repository, "manifests/manual-smoke-evidence.json", JSONWriter.write(new JSONValue.JSONObject(incomplete)));
        git(repository, "add", "manifests/manual-smoke-evidence.json");
        gitCommit(repository, "remove one required host");
        var missingHost = evaluate(repository, head(repository));
        assertEquals(ReleaseReadinessStatus.BLOCKED, missingHost.publicDistribution().status());
        assertTrue(check(missingHost, "manual-smoke-evidence").detail().contains("darwin-arm64"));

        ValidationIdentity otherRuntimeServer = evidenceIdentity(
            sourceFreeze,
            RuntimeTarget.SERVER,
            hash('f')
        );
        writeManualEvidence(repository, client, otherRuntimeServer);
        git(repository, "add", "manifests/manual-smoke-evidence.json");
        gitCommit(repository, "record mismatched runtime evidence");
        RepositoryReleaseReadinessResult wrongRuntime = evaluate(repository, head(repository));
        assertEquals(ReleaseReadinessStatus.BLOCKED, wrongRuntime.publicDistribution().status());
        assertFalse(check(wrongRuntime, "manual-smoke-evidence").passed());

        writeManualEvidence(repository, client, server);
        writeValidation(repository, server, client);
        git(repository, "add", "manifests/validation-status.json", "manifests/manual-smoke-evidence.json");
        gitCommit(repository, "record target-switched evidence pointers");
        RepositoryReleaseReadinessResult wrongTarget = evaluate(repository, head(repository));
        assertEquals(ReleaseReadinessStatus.BLOCKED, wrongTarget.publicDistribution().status());
        assertFalse(check(wrongTarget, "manual-smoke-evidence").passed());

        writeValidation(repository, client, server);
        git(repository, "add", "manifests/validation-status.json");
        gitCommit(repository, "restore exact evidence pointers");
        assertEquals(
            ReleaseReadinessStatus.READY,
            evaluate(repository, head(repository)).publicDistribution().status()
        );

        write(repository, "patcher/src/main/java/io/sculk/patcher/ReadySource.java", "package io.sculk.patcher; final class ReadySource { int changed; }\n");
        git(repository, "add", "patcher/src/main/java/io/sculk/patcher/ReadySource.java");
        gitCommit(repository, "mutate frozen source");
        RepositoryReleaseReadinessResult stale = evaluate(repository, head(repository));
        assertEquals(ReleaseReadinessStatus.BLOCKED, stale.publicDistribution().status());
        assertFalse(check(stale, "manual-smoke-evidence").passed());

        write(repository, "patcher/src/main/java/io/sculk/patcher/ReadySource.java", "package io.sculk.patcher; final class ReadySource { int dirty; }\n");
        RepositoryReleaseReadinessResult dirty = evaluate(repository, head(repository));
        assertEquals("dirty", dirty.workingTreeState());
        assertEquals(ReleaseReadinessStatus.BLOCKED, dirty.publicDistribution().status());
        assertFalse(check(dirty, "release-source-identity").passed());
    }

    private RepositoryReleaseReadinessResult evaluate() {
        return new RepositoryReleaseReadinessService(new WorkspacePathValidator()).evaluate(
            new RepositoryReleaseReadinessRequest(
                this.workspace,
                Path.of("build", "distributions", "release-artifacts.sha256"),
                List.of(
                    Path.of("build", "distributions", "sculk-source-audit.zip"),
                    Path.of("build", "distributions", "sculk-tooling.zip")
                ),
                true,
                true,
                true,
                true,
                true,
                "a".repeat(40)
            )
        );
    }

    private static RepositoryReleaseReadinessResult evaluate(
        final Path repository,
        final String revision
    ) {
        return new RepositoryReleaseReadinessService(new WorkspacePathValidator()).evaluate(
            new RepositoryReleaseReadinessRequest(
                repository,
                Path.of("build", "distributions", "release-artifacts.sha256"),
                List.of(
                    Path.of("build", "distributions", "sculk-source-audit.zip"),
                    Path.of("build", "distributions", "sculk-tooling.zip")
                ),
                true,
                true,
                true,
                true,
                true,
                revision
            )
        );
    }

    private void writeChecksums(final boolean corruptToolingHash) throws Exception {
        SHA256Hasher hasher = new SHA256Hasher();
        Path distributions = this.workspace.resolve(Path.of("build", "distributions"));
        String source = hasher.sha256(distributions.resolve("sculk-source-audit.zip"));
        String tooling = corruptToolingHash
            ? "0".repeat(64)
            : hasher.sha256(distributions.resolve("sculk-tooling.zip"));
        Files.writeString(
            distributions.resolve("release-artifacts.sha256"),
            source + "\tbuild/distributions/sculk-source-audit.zip\n"
                + tooling + "\tbuild/distributions/sculk-tooling.zip\n"
        );
    }

    private static RepositoryReleaseReadinessResult.Check check(
        final RepositoryReleaseReadinessResult result,
        final String id
    ) {
        return result.checks().stream()
            .filter(candidate -> id.equals(candidate.id()))
            .findFirst()
            .orElseThrow();
    }

    private static void writeReadyControlPlane(final Path repository) throws Exception {
        Files.createDirectories(repository.resolve("manifests"));
        Files.copy(Path.of("LICENSE"), repository.resolve("LICENSE"));
        Files.copy(
            Path.of("manifests", "release-license-state.json"),
            repository.resolve(Path.of("manifests", "release-license-state.json"))
        );
        Files.copy(
            Path.of("manifests", "release-artifact-policy.json"),
            repository.resolve(Path.of("manifests", "release-artifact-policy.json"))
        );
        write(repository, "manifests/supported-versions.json", """
            {
              "schemaVersion":1,
              "versions":[{
                "id":"26.2",
                "minecraftVersionPattern":"^26\\\\.2$",
                "releaseOnly":true,
                "sculkVersion":"1.0.0",
                "installerStatus":"recommended",
                "installerDescription":"Exact readiness fixture.",
                "targets":["client","server"],
                "targetCompositions":{
                  "client":[
                    {"component":"client-frontend","patchSet":"patches/client/26.2"},
                    {"component":"integrated-logical-server","patchSet":"patches/components/integrated-logical-server/26.2"}
                  ],
                  "server":[
                    {"component":"dedicated-logical-server","patchSet":"patches/server/26.2"}
                  ]
                }
              }]
            }
            """);

    }

    private static void provisionReadinessArtifacts(final Path repository) throws Exception {
        Path distributions = Files.createDirectories(
            repository.resolve(Path.of("build", "distributions"))
        );
        Files.writeString(distributions.resolve("sculk-tooling.zip"), "synthetic tooling");
        Files.writeString(distributions.resolve("sculk-source-audit.zip"), "synthetic source");
        SHA256Hasher hasher = new SHA256Hasher();
        Files.writeString(
            distributions.resolve("release-artifacts.sha256"),
            hasher.sha256(distributions.resolve("sculk-source-audit.zip"))
                + "\tbuild/distributions/sculk-source-audit.zip\n"
                + hasher.sha256(distributions.resolve("sculk-tooling.zip"))
                + "\tbuild/distributions/sculk-tooling.zip\n"
        );
    }

    private static ValidationIdentity evidenceIdentity(
        final SourceTreeIdentity source,
        final RuntimeTarget target,
        final String runtimeSHA256
    ) {
        return new ValidationIdentity(
            source,
            "26.2",
            "26.2",
            hash('3'),
            hash('4'),
            hash('5'),
            target,
            System.getProperty("java.vendor"),
            System.getProperty("java.version"),
            runtimeSHA256,
            ValidationIdentity.AutomatedVerificationResult.PASSED,
            ValidationIdentity.ManualSmokeResult.PASSED
        );
    }

    private static void writeValidation(
        final Path repository,
        final ValidationIdentity client,
        final ValidationIdentity server
    ) throws Exception {
        write(repository, "manifests/validation-status.json", """
            {
              "schemaVersion":1,
              "sculkVersion":"1.0.0",
              "targets":["client","server"],
              "terminology":{
                "implementationReady":"implementation",
                "builds":"builds",
                "automatedTestsPassed":"tested",
                "validated":"validated",
                "published":"published",
                "publiclyUsable":"usable"
              },
              "versions":{
                "26.2":{
                  "preview":false,
                  "officialSourceVersion":"26.2",
                  "client":{"status":"validated","evidenceIdentitySha256":"%s"},
                  "server":{"status":"validated","evidenceIdentitySha256":"%s"}
                }
              },
              "notes":[]
            }
            """.formatted(client.identitySHA256(), server.identitySHA256()));
    }

    private static void writeManualEvidence(
        final Path repository,
        final ValidationIdentity client,
        final ValidationIdentity server
    ) throws Exception {
        Map<String, JSONValue> root = new LinkedHashMap<>();
        root.put("schemaVersion", new JSONValue.JSONNumber("1"));
        root.put("records", new JSONValue.JSONArray(
            io.sculk.patcher.release.SmokeExecutionIdentity.REQUIRED_PLATFORMS.stream()
                .flatMap(platform -> List.of(client, server).stream()
                    .map(identity -> (JSONValue) SmokeExecutionFixture.bind(evidenceRecord(identity), platform)))
                .toList()));
        write(
            repository,
            "manifests/manual-smoke-evidence.json",
            JSONWriter.write(new JSONValue.JSONObject(root))
        );
    }

    private static JSONValue evidenceRecord(final ValidationIdentity identity) {
        Map<String, JSONValue> record = new LinkedHashMap<>();
        record.put("sculkVersion", string("1.0.0"));
        record.put("sourceCommitSha", string(identity.source().commitSHA().orElseThrow()));
        record.put("workingTreeState", string(identity.source().workingTreeState().id()));
        record.put("canonicalSourceSha256", string(identity.source().canonicalSourceSHA256()));
        record.put("minecraftVersion", string(identity.minecraftVersion()));
        record.put("officialSourceVersion", string(identity.officialSourceVersion()));
        record.put("target", string(identity.target().id()));
        record.put("officialInputSha256", string(identity.officialInputSHA256()));
        record.put("patchSetSha256", string(identity.patchSetSHA256()));
        record.put("overlaySourceSha256", string(identity.overlaySourceSHA256()));
        record.put("runtimeSha256", string(identity.runtimeSHA256()));
        record.put("javaVendor", string(identity.javaVendor()));
        record.put("javaVersion", string(identity.javaVersion()));
        record.put("automatedVerification", string("passed"));
        record.put("evidenceIdentitySha256", string(identity.identitySHA256()));
        record.put("platform", string("linux-x64"));
        record.put("status", string("pass"));
        record.put("observedAt", string("2026-08-20T00:00:00Z"));
        record.put("observed", new JSONValue.JSONArray(List.of(string("exact runtime smoke"))));
        record.put(
            "launcherRuntimeVersion",
            identity.target() == RuntimeTarget.CLIENT
                ? string("sculk-26.2")
                : JSONValue.JSONNull.INSTANCE
        );
        record.put(
            "integratedLogicalServerStatus",
            identity.target() == RuntimeTarget.CLIENT
                ? string("pass")
                : JSONValue.JSONNull.INSTANCE
        );
        record.put("reportReference", string("reports/" + identity.target().id() + "-26.2.txt"));
        record.put("reason", string("Exact readiness fixture passed."));
        return new JSONValue.JSONObject(record);
    }

    private static JSONValue.JSONString string(final String value) {
        return new JSONValue.JSONString(value);
    }

    private static String hash(final char value) {
        return String.valueOf(value).repeat(64);
    }

    private static void write(
        final Path repository,
        final String relative,
        final String content
    ) throws Exception {
        Path file = repository.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private static String head(final Path repository) throws Exception {
        return git(repository, "rev-parse", "--verify", "HEAD").trim();
    }

    private static void gitCommit(final Path repository, final String message) throws Exception {
        git(
            repository,
            "-c",
            "user.name=Sculk Test",
            "-c",
            "user.email=sculk-test@example.invalid",
            "commit",
            "-m",
            message
        );
    }

    private static String git(final Path repository, final String... arguments) throws Exception {
        List<String> command = new ArrayList<>();
        command.add("git");
        command.addAll(List.of(arguments));
        Process process = new ProcessBuilder(command)
            .directory(repository.toFile())
            .redirectErrorStream(true)
            .start();
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        process.getInputStream().transferTo(output);
        int exit = process.waitFor();
        String text = output.toString(StandardCharsets.UTF_8);
        assertEquals(0, exit, () -> "Git command failed: " + text);
        return text;
    }
}
