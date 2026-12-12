package io.sculk.patcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.io.SHA256Hasher;
import io.sculk.patcher.release.ManualSmokeEvidenceCatalog;
import io.sculk.patcher.release.ManualSmokeEvidenceLoader;
import io.sculk.patcher.release.ManualSmokeEvidenceTemplateWriter;
import io.sculk.patcher.validation.SourceTreeIdentity;
import io.sculk.patcher.validation.SourceTreeIdentity.WorkingTreeState;
import io.sculk.patcher.validation.ValidationIdentity;
import io.sculk.patcher.validation.ValidationIdentity.AutomatedVerificationResult;
import io.sculk.patcher.validation.ValidationIdentity.ManualSmokeResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Tag("unit")
@Timeout(10)
final class ManualSmokeEvidenceLoaderJUnitTest {
    @TempDir
    Path tempRoot;

    @Test
    void repositoryEvidenceContainsNoUnboundPasses() {
        ManualSmokeEvidenceCatalog catalog = new ManualSmokeEvidenceLoader().load(
            Path.of("manifests", "manual-smoke-evidence.json")
        );

        assertTrue(catalog.evidence().isEmpty());
        assertTrue(catalog.evidence().stream().noneMatch(entry -> entry.passed()));
    }

    @Test
    void schemaOneExactTargetEvidenceCanPass() throws Exception {
        Path path = write("valid-client.json", document(clientPassRecord()));

        var evidence = new ManualSmokeEvidenceLoader().load(path).evidence().getFirst();

        assertTrue(evidence.passed());
        assertEquals(Optional.of("1".repeat(40)), evidence.sourceCommitSHA());
        assertEquals("2".repeat(64), evidence.canonicalSourceSHA256());
        assertEquals("26.2", evidence.officialSourceVersion());
        assertEquals("3".repeat(64), evidence.officialInputSHA256());
        assertEquals("4".repeat(64), evidence.patchSetSHA256());
        assertEquals("5".repeat(64), evidence.overlaySourceSHA256());
        assertEquals(clientPassIdentity().identitySHA256(), evidence.evidenceIdentitySHA256());
        assertEquals(2, evidence.observed().size());
    }

    @Test
    void futureObservationCannotCertifyAnUnexecutedSmoke() throws Exception {
        Path path = write("future.json", document(clientPassRecord()
            .replace("2026-07-14T00:00:00Z", "9999-07-14T00:00:00Z")));
        assertThrows(PatcherException.class, () -> new ManualSmokeEvidenceLoader().load(path));
    }

    @Test
    void unsupportedSchemaAndLegacyUnboundFieldsFailClosed() throws Exception {
        Path unsupportedSchema = write("schema-zero.json", """
            {
              "schemaVersion": 0,
              "records": [{
                "sculkVersion": "1.0.0",
                "sourceRevision": "%s",
                "minecraftVersion": "26.2",
                "target": "client",
                "runtimeSha256": "%s",
                "javaVersion": "25.0.1",
                "platform": "win32-x64",
                "status": "pass",
                "observedAt": "2026-07-14T00:00:00Z",
                "observed": ["launch"],
                "launcherRuntimeVersion": "sculk-26.2",
                "integratedLogicalServerStatus": "pass",
                "reportReference": "reports/client-26.2.txt",
                "reason": "Legacy evidence."
              }]
            }
            """.formatted("1".repeat(40), "6".repeat(64)));
        assertThrows(PatcherException.class, () -> new ManualSmokeEvidenceLoader().load(unsupportedSchema));

        String unboundRecord = clientPassRecord()
            .replace("\"sourceCommitSha\":\"" + "1".repeat(40) + "\"", "\"sourceRevision\":\"" + "1".repeat(40) + "\"")
            .replace(",\"canonicalSourceSha256\":\"" + "2".repeat(64) + "\"", "");
        Path unbound = write("unbound-schema-one.json", document(unboundRecord));
        assertThrows(PatcherException.class, () -> new ManualSmokeEvidenceLoader().load(unbound));
    }

    @Test
    void multipleIdentitiesForOneVersionAndTargetAreAmbiguous() throws Exception {
        String first = pendingServerRecord('a', 'b');
        String second = pendingServerRecord('d', 'e');
        ManualSmokeEvidenceCatalog catalog = new ManualSmokeEvidenceLoader().load(
            write("ambiguous.json", document(first + "," + second))
        );

        assertEquals(2, catalog.evidence().size());
        assertTrue(catalog.find("26.2", RuntimeTarget.SERVER).isEmpty());
        assertTrue(catalog.findExact(
            "1.0.0",
            pendingServerIdentity('a', 'b').identitySHA256(),
            "26.2",
            RuntimeTarget.SERVER,
            hash('b')
        ).isPresent());

        Path exactDuplicate = write("exact-duplicate.json", document(first + "," + first));
        assertThrows(PatcherException.class, () -> new ManualSmokeEvidenceLoader().load(exactDuplicate));
    }

    @Test
    void passingClientEvidenceRequiresObservationsReportAndIntegratedServerPass() throws Exception {
        String valid = clientPassRecord();
        Path missingObservations = write(
            "missing-observations.json",
            document(valid.replace("\"observed\":[\"launch\",\"singleplayer\"]", "\"observed\":[]"))
        );
        Path missingReport = write(
            "missing-report.json",
            document(valid.replace("\"reportReference\":\"reports/client-26.2.txt\"", "\"reportReference\":null"))
        );
        Path failedIntegratedServer = write(
            "failed-integrated-server.json",
            document(valid.replace("\"integratedLogicalServerStatus\":\"pass\"", "\"integratedLogicalServerStatus\":\"failed\""))
        );
        Path missingLauncherIdentity = write(
            "missing-launcher.json",
            document(valid.replace("\"launcherRuntimeVersion\":\"sculk-26.2\"", "\"launcherRuntimeVersion\":null"))
        );
        Path dirtySource = write(
            "dirty-source.json",
            document(valid.replace("\"workingTreeState\":\"clean\"", "\"workingTreeState\":\"dirty\""))
        );

        assertThrows(PatcherException.class, () -> new ManualSmokeEvidenceLoader().load(missingObservations));
        assertThrows(PatcherException.class, () -> new ManualSmokeEvidenceLoader().load(missingReport));
        assertThrows(PatcherException.class, () -> new ManualSmokeEvidenceLoader().load(failedIntegratedServer));
        assertThrows(PatcherException.class, () -> new ManualSmokeEvidenceLoader().load(missingLauncherIdentity));
        assertThrows(PatcherException.class, () -> new ManualSmokeEvidenceLoader().load(dirtySource));
    }

    @Test
    void templateBindsCompleteIdentityWithoutClaimingAPass() throws Exception {
        Path runtime = this.tempRoot.resolve("sculk-runtime.jar");
        Files.writeString(runtime, "exact runtime bytes");
        String runtimeSHA256 = new SHA256Hasher().sha256(runtime);
        ValidationIdentity identity = new ValidationIdentity(
            new SourceTreeIdentity(
                Optional.of("1".repeat(40)),
                WorkingTreeState.CLEAN,
                hash('2')
            ),
            "26.2",
            "26.2",
            hash('3'),
            hash('4'),
            hash('5'),
            RuntimeTarget.SERVER,
            "OpenJDK",
            "25.0.1",
            runtimeSHA256,
            AutomatedVerificationResult.PASSED,
            ManualSmokeResult.NOT_RUN
        );
        Path template = this.tempRoot.resolve("template.json");
        new ManualSmokeEvidenceTemplateWriter(new SHA256Hasher()).write(
            new ManualSmokeEvidenceTemplateWriter.Request(
                "1.0.0",
                identity,
                runtime,
                "linux-x64",
                null
            ),
            template
        );

        var evidence = new ManualSmokeEvidenceLoader().load(template).evidence().getFirst();
        assertEquals(runtimeSHA256, evidence.runtimeSHA256());
        assertEquals(identity.identitySHA256(), evidence.evidenceIdentitySHA256());
        assertEquals(hash('4'), evidence.patchSetSHA256());
        assertEquals("pending", evidence.status());
        assertFalse(evidence.passed());

        var execution = new io.sculk.patcher.release.SmokeExecutionIdentity(
            "linux-x64", "Synthetic JVM", "25.0.1+8", hash('a'), hash('b'));
        Path boundTemplate = this.tempRoot.resolve("bound-template.json");
        new ManualSmokeEvidenceTemplateWriter(new SHA256Hasher()).write(
            new ManualSmokeEvidenceTemplateWriter.Request(
                "1.0.0", identity, runtime, "linux-x64", null, execution), boundTemplate);
        var boundEvidence = new ManualSmokeEvidenceLoader().load(boundTemplate).evidence().getFirst();
        assertEquals(execution, boundEvidence.execution().orElseThrow());
        assertEquals(execution.bind(identity.identitySHA256()), boundEvidence.executionIdentitySHA256().orElseThrow());
        assertFalse(boundEvidence.passed());
        assertThrows(IllegalArgumentException.class, () -> new ManualSmokeEvidenceTemplateWriter.Request(
            "1.0.0", identity, runtime, "win32-x64", null, execution));

        ValidationIdentity dirtyIdentity = identity.withSource(new SourceTreeIdentity(
            identity.source().commitSHA(),
            WorkingTreeState.DIRTY,
            identity.source().canonicalSourceSHA256()
        ));
        assertThrows(
            IllegalArgumentException.class,
            () -> new ManualSmokeEvidenceTemplateWriter.Request(
                "1.0.0",
                dirtyIdentity,
                runtime,
                "linux-x64",
                null
            )
        );
    }

    @Test
    void platformAndActualGameRuntimeCannotBeRelabelled() throws Exception {
        String original = clientPassRecord();
        for (String changed : java.util.List.of(
            original.replace("win32-x64", "linux-x64"),
            original.replace("25.0.1+8", "25.0.1+9"),
            original.replace("Synthetic game JVM", "Another vendor"),
            original.replace("a".repeat(64), "c".repeat(64)),
            original.replace("b".repeat(64), "c".repeat(64)))) {
            Path file = write("tampered.json", document(changed));
            assertThrows(PatcherException.class, () -> new ManualSmokeEvidenceLoader().load(file));
        }
        String linux = SmokeExecutionFixture.bind(original, "linux-x64");
        var catalog = new ManualSmokeEvidenceLoader().load(write("hosts.json", document(original + "," + linux)));
        assertEquals(2, catalog.evidence().size());
        assertTrue(catalog.findExact("1.0.0", clientPassIdentity().identitySHA256(), "26.2", RuntimeTarget.CLIENT, hash('6')).isEmpty());
        assertTrue(catalog.findExact("1.0.0", clientPassIdentity().identitySHA256(), "26.2", RuntimeTarget.CLIENT, hash('6'), "linux-x64").isPresent());
    }

    @Test
    void rejectsPartialOrMalformedExecutionIdentity() throws Exception {
        for (String field : java.util.List.of("gameJavaVendor", "gameJavaVersion", "gameJavaReleaseSha256",
            "gameJavaExecutableSha256", "executionIdentitySha256")) {
            for (String replacement : java.util.List.of("", "invalid")) {
                var values = new java.util.LinkedHashMap<>(io.sculk.patcher.json.JSONParser.parse(clientPassRecord()).asObject().values());
                if (replacement.isEmpty()) {
                    values.remove(field);
                } else {
                    values.put(field, new io.sculk.patcher.json.JSONValue.JSONString(replacement));
                }
                String record = io.sculk.patcher.json.JSONWriter.write(new io.sculk.patcher.json.JSONValue.JSONObject(values));
                Path file = write("incomplete-execution.json", document(record));
                assertThrows(PatcherException.class, () -> new ManualSmokeEvidenceLoader().load(file), field);
            }
        }
    }

    @Test
    void passingLegacyEvidenceWithoutExecutionIdentityFails() throws Exception {
        var values = new java.util.LinkedHashMap<>(io.sculk.patcher.json.JSONParser.parse(clientPassRecord()).asObject().values());
        values.keySet().removeIf(key -> key.startsWith("gameJava") || key.equals("executionIdentitySha256"));
        Path file = write("legacy.json", document(io.sculk.patcher.json.JSONWriter.writeCompact(new io.sculk.patcher.json.JSONValue.JSONObject(values))));
        assertThrows(PatcherException.class, () -> new ManualSmokeEvidenceLoader().load(file));
    }

    private Path write(final String name, final String json) throws Exception {
        Path path = this.tempRoot.resolve(name);
        Files.writeString(path, json);
        return path;
    }

    private static String document(final String records) {
        return "{\"schemaVersion\":1,\"records\":[" + records + "]}";
    }

    static String clientPassRecord() {
        return SmokeExecutionFixture.bind("""
            {
              "sculkVersion":"1.0.0",
              "sourceCommitSha":"%s",
              "workingTreeState":"clean",
              "canonicalSourceSha256":"%s",
              "minecraftVersion":"26.2",
              "officialSourceVersion":"26.2",
              "target":"client",
              "officialInputSha256":"%s",
              "patchSetSha256":"%s",
              "overlaySourceSha256":"%s",
              "runtimeSha256":"%s",
              "javaVendor":"OpenJDK",
              "javaVersion":"25.0.1",
              "automatedVerification":"passed",
              "evidenceIdentitySha256":"%s",
              "platform":"win32-x64",
              "status":"pass",
              "observedAt":"2026-07-14T00:00:00Z",
              "observed":["launch","singleplayer"],
              "launcherRuntimeVersion":"sculk-26.2",
              "integratedLogicalServerStatus":"pass",
              "reportReference":"reports/client-26.2.txt",
              "reason":"Exact identity passed."
            }
            """.formatted(
                "1".repeat(40),
                hash('2'),
                hash('3'),
                hash('4'),
                hash('5'),
                hash('6'),
                clientPassIdentity().identitySHA256()
            ), "win32-x64");
    }

    private static String pendingServerRecord(
        final char canonicalSource,
        final char runtime
    ) {
        return """
            {
              "sculkVersion":"1.0.0",
              "sourceCommitSha":null,
              "workingTreeState":"unavailable",
              "canonicalSourceSha256":"%s",
              "minecraftVersion":"26.2",
              "officialSourceVersion":"26.2",
              "target":"server",
              "officialInputSha256":"%s",
              "patchSetSha256":"%s",
              "overlaySourceSha256":"%s",
              "runtimeSha256":"%s",
              "javaVendor":"OpenJDK",
              "javaVersion":"25.0.1",
              "automatedVerification":"passed",
              "evidenceIdentitySha256":"%s",
              "platform":"linux-x64",
              "status":"pending",
              "observedAt":null,
              "observed":[],
              "launcherRuntimeVersion":null,
              "integratedLogicalServerStatus":null,
              "reportReference":null,
              "reason":"Pending exact smoke."
            }
            """.formatted(
                hash(canonicalSource),
                hash('3'),
                hash('4'),
                hash('5'),
                hash(runtime),
                pendingServerIdentity(canonicalSource, runtime).identitySHA256()
            );
    }

    private static ValidationIdentity clientPassIdentity() {
        return new ValidationIdentity(
            new SourceTreeIdentity(
                Optional.of("1".repeat(40)),
                WorkingTreeState.CLEAN,
                hash('2')
            ),
            "26.2",
            "26.2",
            hash('3'),
            hash('4'),
            hash('5'),
            RuntimeTarget.CLIENT,
            "OpenJDK",
            "25.0.1",
            hash('6'),
            AutomatedVerificationResult.PASSED,
            ManualSmokeResult.PASSED
        );
    }

    private static ValidationIdentity pendingServerIdentity(
        final char canonicalSource,
        final char runtime
    ) {
        return new ValidationIdentity(
            new SourceTreeIdentity(
                Optional.empty(),
                WorkingTreeState.UNAVAILABLE,
                hash(canonicalSource)
            ),
            "26.2",
            "26.2",
            hash('3'),
            hash('4'),
            hash('5'),
            RuntimeTarget.SERVER,
            "OpenJDK",
            "25.0.1",
            hash(runtime),
            AutomatedVerificationResult.PASSED,
            ManualSmokeResult.NOT_RUN
        );
    }

    private static String hash(final char value) {
        return String.valueOf(value).repeat(64);
    }
}
