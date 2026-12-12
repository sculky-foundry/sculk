package io.sculk.patcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.io.SHA1Verifier;
import io.sculk.patcher.io.SHA256Hasher;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.json.JSONParser;
import io.sculk.patcher.json.JSONValue;
import io.sculk.patcher.manifest.SupportedVersions;
import io.sculk.patcher.manifest.SupportedVersionsLoader;
import io.sculk.patcher.patch.PatchSetManifestLoader;
import io.sculk.patcher.release.ManualSmokeEvidenceLoader;
import io.sculk.patcher.release.ReleaseStatusRequest;
import io.sculk.patcher.release.ReleaseStatusResult;
import io.sculk.patcher.release.ReleaseStatusService;
import io.sculk.patcher.verify.SculkVerifier;
import io.sculk.patcher.verify.ValidationStatusCatalog;
import io.sculk.patcher.verify.ValidationStatusLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Tag("unit")
@Timeout(value = 60, unit = TimeUnit.SECONDS)
final class ReleaseStatusServiceJUnitTest {
    private static final Set<String> PREVIEW_RENDER_CAPABILITIES = Set.of(
        "client.rendering.world-supersampling",
        "client.rendering.distant-rendering"
    );

    @TempDir
    Path tempRoot;

    @Test
    void exactAdapterCapabilitiesRemainScopedToTheirMinecraftVersion() throws Exception {
        Path workspace = Path.of(".").toAbsolutePath().normalize();
        ReleaseStatusService service = service(workspace);

        ReleaseStatusResult stable = service.evaluate(new ReleaseStatusRequest(
            "26.2",
            RuntimeTarget.CLIENT,
            false,
            workspace,
            this.tempRoot.resolve("stable-minecraft")
        ));
        ReleaseStatusResult preview = service.evaluate(new ReleaseStatusRequest(
            "26.3",
            RuntimeTarget.CLIENT,
            true,
            workspace,
            this.tempRoot.resolve("preview-minecraft")
        ));

        assertEquals(PREVIEW_RENDER_CAPABILITIES, previewRenderCapabilities(stable.capabilities()));
        assertEquals(PREVIEW_RENDER_CAPABILITIES, previewRenderCapabilities(preview.capabilities()));
        assertEquals(PREVIEW_RENDER_CAPABILITIES, previewRenderCapabilities(reportCapabilities(stable.reportPath())));
        assertEquals(
            PREVIEW_RENDER_CAPABILITIES,
            previewRenderCapabilities(reportCapabilities(preview.reportPath()))
        );
    }

    @Test
    void nameOnlyClientCollisionMakesRemovalSafetyUnsafe() throws Exception {
        Path workspace = Path.of(".").toAbsolutePath().normalize();
        ReleaseStatusService service = service(workspace);
        Path minecraft = this.tempRoot.resolve("name-only-collision");
        Path versionDirectory = minecraft.resolve(Path.of("versions", "sculk-26.2"));
        Files.createDirectories(versionDirectory);
        Files.writeString(versionDirectory.resolve("keep.txt"), "user-owned");
        Files.writeString(
            minecraft.resolve("launcher_profiles.json"),
            """
            {
              "profiles": {
                "sculk-26.2": {
                  "name": "Sculk 26.2",
                  "lastVersionId": "sculk-26.2"
                }
              }
            }
            """
        );

        ReleaseStatusResult result = service.evaluate(new ReleaseStatusRequest(
            "26.2",
            RuntimeTarget.CLIENT,
            false,
            workspace,
            minecraft
        ));

        assertEquals("unsafe", result.removeDryRunSummary());
        assertTrue(result.blockers().contains("remove dry-run safety proof failed"));
        assertTrue(result.blockers().contains("repair-plan reports required action"));
        assertTrue(result.verificationSummary().fail() > 0);
    }

    private static ReleaseStatusService service(final Path workspace) {
        return service(workspace, new ValidationStatusLoader().load(
            workspace.resolve(Path.of("manifests", "validation-status.json"))),
            new ManualSmokeEvidenceLoader().load(
                workspace.resolve(Path.of("manifests", "manual-smoke-evidence.json"))));
    }

    @Test
    void aSingleHostCannotCertifyReleaseStatus() throws Exception {
        Path workspace = Path.of(".").toAbsolutePath().normalize();
        Path fixture = this.tempRoot.resolve("single-host.json");
        Files.writeString(fixture, "{\"schemaVersion\":1,\"records\":["
            + ManualSmokeEvidenceLoaderJUnitTest.clientPassRecord() + "]}");
        var smoke = new ManualSmokeEvidenceLoader().load(fixture);
        var entries = new java.util.ArrayList<>(new ValidationStatusLoader().load(
            workspace.resolve("manifests/validation-status.json")).entries());
        entries.removeIf(entry -> entry.version().equals("26.2") && entry.target() == RuntimeTarget.CLIENT);
        entries.add(new io.sculk.patcher.verify.ValidationStatusEntry("26.2", RuntimeTarget.CLIENT,
            io.sculk.patcher.release.ReleaseStatus.VALIDATED,
            java.util.Optional.of(smoke.evidence().getFirst().evidenceIdentitySHA256()), false, "26.2"));
        var result = service(workspace, new ValidationStatusCatalog(entries), smoke).evaluate(
            new ReleaseStatusRequest("26.2", RuntimeTarget.CLIENT, false, workspace, this.tempRoot.resolve("minecraft")));
        assertEquals("incomplete host coverage", result.manualSmokeSummary());
        assertTrue(result.blockers().stream().anyMatch(blocker -> blocker.contains("linux-arm64")
            && blocker.contains("darwin-arm64")));
    }

    private static ReleaseStatusService service(
        final Path workspace,
        final ValidationStatusCatalog validationStatus,
        final io.sculk.patcher.release.ManualSmokeEvidenceCatalog smoke
    ) {
        WorkspacePathValidator pathValidator = new WorkspacePathValidator();
        SupportedVersions supportedVersions = new SupportedVersionsLoader().load(
            workspace.resolve(Path.of("manifests", "supported-versions.json"))
        );
        SculkVerifier verifier = new SculkVerifier(
            supportedVersions,
            validationStatus,
            new PatchSetManifestLoader(pathValidator),
            new SHA1Verifier(),
            new SHA256Hasher(),
            pathValidator
        );
        return new ReleaseStatusService(
            verifier,
            validationStatus,
            smoke,
            pathValidator,
            Clock.fixed(Instant.parse("2026-08-13T00:00:00Z"), ZoneOffset.UTC)
        );
    }

    private static List<String> reportCapabilities(final Path report) throws Exception {
        return JSONParser.parse(Files.readString(report))
            .asObject()
            .requiredArray("capabilities")
            .values()
            .stream()
            .map(JSONValue::asString)
            .toList();
    }

    private static Set<String> previewRenderCapabilities(final List<String> capabilities) {
        return capabilities.stream()
            .filter(PREVIEW_RENDER_CAPABILITIES::contains)
            .collect(Collectors.toUnmodifiableSet());
    }
}
