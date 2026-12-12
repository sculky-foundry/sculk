package io.sculk.patcher.adapter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeComponent;
import io.sculk.patcher.RuntimeSide;
import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.manifest.SupportedVersion;
import io.sculk.patcher.manifest.SupportedVersions;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Tag("unit")
@Timeout(value = 10, unit = TimeUnit.SECONDS)
final class ExactMinecraftAdapterJUnitTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void changedRequiredAbiContractFailsClosed() throws Exception {
        Path workspace = this.workspace("hash-mismatch");
        Path patchSet = this.writeAdapterFixture(
            workspace,
            "26.2",
            "26.2",
            RuntimeTarget.CLIENT,
            RuntimeComponent.CLIENT_FRONTEND,
            false
        );
        Files.writeString(patchSet.resolve("adapter.json"), Files.readString(patchSet.resolve("adapter.json"))
            .replaceFirst("[0-9a-f]{64}", "0".repeat(64)));

        PatcherException failure = assertThrows(
            PatcherException.class,
            () -> new ExactMinecraftAdapterLoader(new WorkspacePathValidator()).load(
                workspace,
                workspace.relativize(patchSet)
            )
        );
        assertTrue(failure.getMessage().contains("Resolved patch-contract SHA-256 mismatch"));
    }

    @Test
    void oneTargetsAbiCannotSatisfyAnotherTargetOrComponent() throws Exception {
        Path workspace = this.workspace("cross-target");
        Path patchSet = this.writeAdapterFixture(
            workspace,
            "26.2",
            "26.2",
            RuntimeTarget.CLIENT,
            RuntimeComponent.CLIENT_FRONTEND,
            false
        );
        ExactMinecraftAdapter adapter = new ExactMinecraftAdapterLoader(new WorkspacePathValidator()).load(
            workspace,
            workspace.relativize(patchSet)
        );
        ExactMinecraftAdapterCatalog catalog = new ExactMinecraftAdapterCatalog(List.of(adapter));

        assertThrows(PatcherException.class, () -> catalog.require(
            "26.2",
            "26.2",
            RuntimeTarget.SERVER,
            RuntimeComponent.DEDICATED_LOGICAL_SERVER,
            RuntimeSide.SERVER
        ));
        assertThrows(PatcherException.class, () -> catalog.require(
            "26.2",
            "26.2",
            RuntimeTarget.CLIENT,
            RuntimeComponent.INTEGRATED_LOGICAL_SERVER,
            RuntimeSide.CLIENT
        ));
    }

    @Test
    void compatibilityMatrixIsDeterministicAndKeepsPreviewStateOutOfStableRows() throws Exception {
        Path workspace = this.workspace("matrix");
        Path stablePatch = this.writeAdapterFixture(
            workspace,
            "26.2",
            "26.2",
            RuntimeTarget.CLIENT,
            RuntimeComponent.CLIENT_FRONTEND,
            false
        );
        Path previewPatch = this.writeAdapterFixture(
            workspace,
            "26.3",
            "26.3-rc-2",
            RuntimeTarget.CLIENT,
            RuntimeComponent.CLIENT_FRONTEND,
            true
        );
        ExactMinecraftAdapterLoader loader = new ExactMinecraftAdapterLoader(new WorkspacePathValidator());
        ExactMinecraftAdapterCatalog catalog = new ExactMinecraftAdapterCatalog(List.of(
            loader.load(workspace, workspace.relativize(previewPatch)),
            loader.load(workspace, workspace.relativize(stablePatch))
        ));
        SupportedVersions versions = new SupportedVersions(List.of(
            version("26.2", "26.2", true, workspace.relativize(stablePatch)),
            version("26.3", "26.3-rc-2", false, workspace.relativize(previewPatch))
        ));

        MinecraftCompatibilityMatrixWriter writer = new MinecraftCompatibilityMatrixWriter();
        String first = writer.render(versions, catalog);
        String second = writer.render(versions, new ExactMinecraftAdapterCatalog(
            catalog.adapters().reversed()
        ));
        assertEquals(first, second);
        String stableRow = first.substring(first.indexOf("\"minecraftVersion\": \"26.2\""));
        stableRow = stableRow.substring(0, stableRow.indexOf("\"minecraftVersion\": \"26.3\""));
        assertFalse(stableRow.contains("\"experimental\""));
        assertFalse(stableRow.contains("client.rendering.world-supersampling"));
        assertTrue(first.contains("client.rendering.world-supersampling"));
        assertTrue(first.contains("\"world-supersampling\": \"experimental\""));
    }

    @Test
    void stableSourcePreservesExplicitExperimentalRenderState() throws Exception {
        Path workspace = this.workspace("stable-experimental");
        Path patchSet = this.writeAdapterFixture(
            workspace,
            "26.2",
            "26.2",
            RuntimeTarget.CLIENT,
            RuntimeComponent.CLIENT_FRONTEND,
            true
        );
        ExactMinecraftAdapter adapter = new ExactMinecraftAdapterLoader(new WorkspacePathValidator()).load(
            workspace,
            workspace.relativize(patchSet)
        );
        SupportedVersions versions = new SupportedVersions(List.of(
            version("26.2", "26.2", true, workspace.relativize(patchSet))
        ));

        org.junit.jupiter.api.Assertions.assertDoesNotThrow(
            () -> new ExactMinecraftAdapterPolicyVerifier().verify(
                versions,
                new ExactMinecraftAdapterCatalog(List.of(adapter))
            )
        );
        assertEquals(CapabilityState.EXPERIMENTAL, adapter.render().state(RenderFeature.WORLD_SUPERSAMPLING));
    }

    private Path writeAdapterFixture(
        final Path workspace,
        final String minecraftVersion,
        final String sourceVersion,
        final RuntimeTarget target,
        final RuntimeComponent component,
        final boolean experimentalRender
    ) throws Exception {
        Path patchSet = workspace.resolve(Path.of(
            "patches",
            target == RuntimeTarget.SERVER ? "server" : "client",
            minecraftVersion
        ));
        Files.createDirectories(patchSet);
        Files.writeString(patchSet.resolve("patch-set.json"), """
            {
              "schemaVersion": 1,
              "minecraftVersion": "%s",
              "officialSourceVersion": "%s",
              "target": "%s",
              "component": "%s",
              "side": "%s",
              "patchSetId": "%s-%s",
              "expectedOfficialJarSha1": "1111111111111111111111111111111111111111",
              "expectedOfficialJarSize": 1,
              "steps": [{"id": "required-abi", "type": "stripSignatures"}]
            }
            """.formatted(
                minecraftVersion,
                sourceVersion,
                target.id(),
                component.id(),
                target.mojangSide().id(),
                component.id(),
                minecraftVersion
            ));
        String capabilitySuffix = experimentalRender
            ? ",client.rendering.world-supersampling,client.rendering.distant-rendering"
            : "";
        String rendererApi = component == RuntimeComponent.CLIENT_FRONTEND ? "blaze3d-pipeline" : "none";
        String backend = component == RuntimeComponent.CLIENT_FRONTEND ? "unknown" : "none";
        String featureState = experimentalRender ? "experimental" : "unsupported";
        Files.writeString(patchSet.resolve("runtime.properties"), """
            minecraftVersion=%s
            target=%s
            component=%s
            side=%s
            patchSetId=%s-%s
            capabilities=runtime.bootstrap%s
            rendererApi=%s
            rendererBackend=%s
            shaderDialects=
            renderFeature.world-supersampling=%s
            renderFeature.distant-rendering=%s
            renderFeature.terrain-texture-sampling=%s
            renderFeature.extended-distance-section-fade=%s
            """.formatted(
                minecraftVersion,
                target.id(),
                component.id(),
                target.mojangSide().id(),
                component.id(),
                minecraftVersion,
                capabilitySuffix,
                rendererApi,
                backend,
                featureState,
                featureState,
                featureState,
                featureState
            ));
        ExactMinecraftAdapterLoader loader = new ExactMinecraftAdapterLoader(new WorkspacePathValidator());
        String hash = loader.computeResolvedContractSha256(workspace, workspace.relativize(patchSet));
        String overlayFact = component == RuntimeComponent.CLIENT_FRONTEND ? "gui-screen-method" : "none";
        String chunkFact = component == RuntimeComponent.CLIENT_FRONTEND ? "get-chunk-data" : "none";
        String windowFact = component == RuntimeComponent.CLIENT_FRONTEND ? "pack-resources" : "none";
        String meshFact = component == RuntimeComponent.CLIENT_FRONTEND ? "section-task-dynamic-queue" : "none";
        Files.writeString(patchSet.resolve("adapter.json"), """
            {
              "schemaVersion": 1,
              "expectedResolvedPatchContractSha256": "%s",
              "overlaySourceRoots": ["overlays/%s"],
              "render": {
                "rendererApi": "%s",
                "backendIdentity": "%s",
                "shaderDialects": [],
                "features": {
                  "world-supersampling": "%s",
                  "distant-rendering": "%s",
                  "terrain-texture-sampling": "%s",
                  "extended-distance-section-fade": "%s"
                }
              },
              "overlayAbi": {
                "screenAccess": "%s",
                "chunkPacketAccessor": "%s",
                "windowIconResources": "%s",
                "meshQueue": "%s"
              }
            }
            """.formatted(
                hash,
                minecraftVersion,
                rendererApi,
                backend,
                featureState,
                featureState,
                featureState,
                featureState,
                overlayFact,
                chunkFact,
                windowFact,
                meshFact
            ));
        return patchSet;
    }

    private Path workspace(final String name) throws Exception {
        Path workspace = this.temporaryDirectory.resolve(name);
        Files.createDirectories(workspace);
        return workspace;
    }

    private static SupportedVersion version(
        final String id,
        final String sourceVersion,
        final boolean releaseOnly,
        final Path patchSet
    ) {
        return new SupportedVersion(
            id,
            Pattern.compile("^" + Pattern.quote(id) + "$"),
            sourceVersion,
            releaseOnly,
            Set.of(RuntimeTarget.CLIENT),
            Map.of(RuntimeTarget.CLIENT, List.of(new SupportedVersion.ComponentPatchSet(
                RuntimeComponent.CLIENT_FRONTEND,
                patchSet
            )))
        );
    }
}
