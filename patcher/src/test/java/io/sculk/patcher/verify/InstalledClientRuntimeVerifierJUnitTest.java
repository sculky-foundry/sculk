package io.sculk.patcher.verify;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.RuntimeComponent;
import io.sculk.patcher.io.SHA256Hasher;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.manifest.SupportedVersion;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class InstalledClientRuntimeVerifierJUnitTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void verifiesInstalledClientWithoutRetainedWorkspaceRuntime() throws Exception {
        Fixture fixture = this.fixture(false);

        List<VerificationFinding> findings = fixture.verifier.verify(
            fixture.workspace,
            fixture.minecraftDirectory,
            "26.2",
            "26.2",
            fixture.components
        );

        assertFalse(findings.stream().anyMatch(VerificationFinding::failed));
        assertTrue(findings.stream().anyMatch(finding -> "installed-runtime".equals(finding.component())));
        assertFalse(Files.exists(fixture.workspace.resolve(".generated")));
    }

    @Test
    void rejectsInstalledClientWhoseEmbeddedComponentContractDiffers() throws Exception {
        Fixture fixture = this.fixture(true);

        List<VerificationFinding> findings = fixture.verifier.verify(
            fixture.workspace,
            fixture.minecraftDirectory,
            "26.2",
            "26.2",
            fixture.components
        );

        assertTrue(findings.stream().anyMatch(finding ->
            finding.failed() && "installed-runtime-metadata".equals(finding.component())
        ));
    }

    private Fixture fixture(final boolean corruptIntegratedMetadata) throws Exception {
        Path workspace = this.temporaryDirectory.resolve("workspace");
        Path minecraftDirectory = this.temporaryDirectory.resolve("minecraft");
        Path clientPatch = workspace.resolve("patches/client/26.2");
        Path integratedPatch = workspace.resolve("patches/components/integrated-logical-server/26.2");
        byte[] clientMetadata = "target=client\ncomponent=client-frontend\n".getBytes(StandardCharsets.UTF_8);
        byte[] integratedMetadata = "target=client\ncomponent=integrated-logical-server\n".getBytes(StandardCharsets.UTF_8);
        Files.createDirectories(clientPatch);
        Files.createDirectories(integratedPatch);
        Files.write(clientPatch.resolve("runtime.properties"), clientMetadata);
        Files.write(integratedPatch.resolve("runtime.properties"), integratedMetadata);

        String versionId = "sculk-26.2";
        Path versionDirectory = minecraftDirectory.resolve("versions").resolve(versionId);
        Files.createDirectories(versionDirectory);
        Path jar = versionDirectory.resolve(versionId + ".jar");
        try (ZipOutputStream output = new ZipOutputStream(Files.newOutputStream(jar))) {
            writeEntry(output, "META-INF/sculk/runtime.properties", clientMetadata);
            writeEntry(
                output,
                "META-INF/sculk/integrated-logical-server-runtime.properties",
                corruptIntegratedMetadata ? "component=wrong\n".getBytes(StandardCharsets.UTF_8) : integratedMetadata
            );
            writeEntry(output, "META-INF/sculk/jvm-verification.properties", "scope.client=verified\n".getBytes(StandardCharsets.UTF_8));
        }
        String hash = new SHA256Hasher().sha256(jar);
        Files.writeString(
            versionDirectory.resolve(versionId + ".json"),
            "{\"id\":\"sculk-26.2\",\"inheritsFrom\":\"26.2\",\"jar\":\"sculk-26.2\","
                + "\"sculk\":{\"target\":\"client\",\"sha256\":\"" + hash + "\"}}"
        );

        List<SupportedVersion.ComponentPatchSet> components = List.of(
            new SupportedVersion.ComponentPatchSet(RuntimeComponent.CLIENT_FRONTEND, Path.of("patches/client/26.2")),
            new SupportedVersion.ComponentPatchSet(
                RuntimeComponent.INTEGRATED_LOGICAL_SERVER,
                Path.of("patches/components/integrated-logical-server/26.2")
            )
        );
        return new Fixture(
            workspace,
            minecraftDirectory,
            components,
            new InstalledClientRuntimeVerifier(new WorkspacePathValidator(), new SHA256Hasher())
        );
    }

    private static void writeEntry(
        final ZipOutputStream output,
        final String name,
        final byte[] content
    ) throws Exception {
        output.putNextEntry(new ZipEntry(name));
        output.write(content);
        output.closeEntry();
    }

    private record Fixture(
        Path workspace,
        Path minecraftDirectory,
        List<SupportedVersion.ComponentPatchSet> components,
        InstalledClientRuntimeVerifier verifier
    ) {
    }
}
