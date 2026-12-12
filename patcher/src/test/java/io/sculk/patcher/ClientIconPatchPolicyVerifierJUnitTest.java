package io.sculk.patcher;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import io.sculk.patcher.capability.ClientIconPatchPolicyVerifier;
import io.sculk.patcher.adapter.ExactMinecraftAdapterLoader;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.manifest.SupportedVersion;
import io.sculk.patcher.patch.PatchSetManifest;
import io.sculk.patcher.patch.PatchSetManifestLoader;
import io.sculk.patcher.patch.PatchStep;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class ClientIconPatchPolicyVerifierJUnitTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void manifestLoaderSelectsIconAndStartupBrandPayloadsFromOfficialSourceVersion() throws Exception {
        Path workspace = this.temporaryDirectory.resolve("selection-workspace");
        Path template = workspace.resolve(Path.of("patches", "templates", "icons.json"));
        Files.createDirectories(template.getParent());
        Files.writeString(template, """
            {
              "schemaVersion": 1,
              "steps": [
                {
                  "id": "icon",
                  "type": "copyOwnedFile",
                  "asset": "{{clientIconAssetDirectory}}/icons/icon_16x16.png",
                  "target": "META-INF/sculk/client-icons/icon_16x16.png"
                },
                {
                  "id": "atlas",
                  "type": "copyOwnedFile",
                  "asset": "brand/sculk-atlas.png",
                  "invertRgbForPreview": true,
                  "target": "assets/minecraft/{{clientBrandTexturePath}}"
                },
                {
                  "id": "atlas-location",
                  "type": "replaceExactStringConstant",
                  "targetClass": "net/minecraft/client/gui/screens/LoadingOverlay.class",
                  "methodName": "<clinit>",
                  "methodDescriptor": "()V",
                  "expectedValue": "textures/gui/title/mojangstudios.png",
                  "replacementValue": "{{clientBrandTexturePath}}"
                }
              ]
            }
            """);
        Files.copy(Path.of("assets.sculk"), workspace.resolve("assets.sculk"));
        Path releasePatch = writeSelectionManifest(workspace, "26.2", null);
        Path previewPatch = writeSelectionManifest(workspace, "26.3", "26.3-rc-1");
        PatchSetManifestLoader loader = new PatchSetManifestLoader(new WorkspacePathValidator());
        PatchSetManifest release = loader.load(workspace, workspace.relativize(releasePatch));
        PatchSetManifest preview = loader.load(workspace, workspace.relativize(previewPatch));

        var releaseIcon = ((PatchStep.CopyOwnedFile) release.steps().getFirst()).packagedSource().orElseThrow();
        var previewIcon = ((PatchStep.CopyOwnedFile) preview.steps().getFirst()).packagedSource().orElseThrow();
        assertEquals("icons/minecraft-client/icons/icon_16x16.png", releaseIcon.entry());
        assertEquals("icons/minecraft-client-preview/icons/icon_16x16.png", previewIcon.entry());
        for (var plan : List.of(release, preview)) {
            var atlas = ((PatchStep.CopyOwnedFile) plan.steps().get(1)).packagedSource().orElseThrow();
            assertEquals("brand/sculk-atlas.png", atlas.entry());
            org.junit.jupiter.api.Assertions.assertArrayEquals(
                io.sculk.patcher.assets.AssetsPackage.resource(workspace, atlas.entry(), plan == preview).bytes(), atlas.bytes());
        }
        assertFalse(Files.exists(workspace.resolve(".assets")));
        assertFalse(Files.exists(template.getParent().resolve("client-brand")));
        assertEquals(
            "assets/minecraft/textures/gui/title/sculk.png",
            ((PatchStep.CopyOwnedFile) release.steps().get(1)).target()
        );
        assertEquals(
            "assets/minecraft/textures/gui/title/sculk-preview.png",
            ((PatchStep.CopyOwnedFile) preview.steps().get(1)).target()
        );
        assertEquals(
            "textures/gui/title/sculk.png",
            ((PatchStep.ReplaceExactStringConstant) release.steps().get(2)).replacementValue()
        );
        assertEquals(
            "textures/gui/title/sculk-preview.png",
            ((PatchStep.ReplaceExactStringConstant) preview.steps().get(2)).replacementValue()
        );
    }

    @Test
    void futureClientManifestMustDeclareItsOwnExactIconOffset() throws Exception {
        Path workspace = this.copyPreviewPolicyFixture("icon-offset-workspace");
        Path patchRoot = workspace.resolve(Path.of("patches", "client", "26.3"));
        String manifest = Files.readString(Path.of("patches", "client", "26.3", "patch-set.json"))
            .replace("\"expectedInvokeOffset\": 1408", "\"description\": \"exact offset intentionally omitted\"");
        Files.writeString(patchRoot.resolve("patch-set.json"), manifest);
        refreshResolvedContractHash(workspace, patchRoot);

        PatcherException failure = assertThrows(
            PatcherException.class,
            () -> new ClientIconPatchPolicyVerifier(new WorkspacePathValidator()).verify(workspace, futurePreview())
        );
        assertTrue(failure.getMessage().contains("must declare an exact expectedInvokeOffset override"));
    }

    @Test
    void futureClientManifestMustDeclareItsOwnExactStartupPipelineDetails() throws Exception {
        Path workspace = this.copyPreviewPolicyFixture("pipeline-offset-workspace");
        Path patchRoot = workspace.resolve(Path.of("patches", "client", "26.3"));
        String manifest = Files.readString(Path.of("patches", "client", "26.3", "patch-set.json"))
            .replace("\"expectedFieldOffset\": 446", "\"description\": \"exact field offset intentionally omitted\"");
        Files.writeString(patchRoot.resolve("patch-set.json"), manifest);
        refreshResolvedContractHash(workspace, patchRoot);

        PatcherException failure = assertThrows(
            PatcherException.class,
            () -> new ClientIconPatchPolicyVerifier(new WorkspacePathValidator()).verify(workspace, futurePreview())
        );
        assertTrue(failure.getMessage().contains("must declare exact field offset and descriptor overrides"));
    }

    private Path copyPreviewPolicyFixture(final String directoryName) throws Exception {
        Path workspace = this.temporaryDirectory.resolve(directoryName);
        Path templateRoot = workspace.resolve(Path.of("patches", "templates"));
        Path patchRoot = workspace.resolve(Path.of("patches", "client", "26.3"));
        Files.createDirectories(templateRoot);
        Files.createDirectories(patchRoot);
        Files.copy(
            Path.of("patches", "templates", "client-bootstrap.json"),
            templateRoot.resolve("client-bootstrap.json"),
            StandardCopyOption.REPLACE_EXISTING
        );
        Files.copy(Path.of("assets.sculk"), workspace.resolve("assets.sculk"));
        Files.copy(
            Path.of("patches", "client", "26.3", "patch-set.json"),
            patchRoot.resolve("patch-set.json"),
            StandardCopyOption.REPLACE_EXISTING
        );
        Files.copy(
            Path.of("patches", "client", "26.3", "adapter.json"),
            patchRoot.resolve("adapter.json"),
            StandardCopyOption.REPLACE_EXISTING
        );
        Files.copy(
            Path.of("patches", "client", "26.3", "runtime.properties"),
            patchRoot.resolve("runtime.properties"),
            StandardCopyOption.REPLACE_EXISTING
        );
        return workspace;
    }

    private static SupportedVersion futurePreview() {
        return new SupportedVersion(
            "26.3",
            Pattern.compile("^26\\.3$"),
            "26.3",
            true,
            Set.of(RuntimeTarget.CLIENT),
            Map.of(RuntimeTarget.CLIENT, List.of(new SupportedVersion.ComponentPatchSet(
                RuntimeComponent.CLIENT_FRONTEND,
                Path.of("patches", "client", "26.3")
            )))
        );
    }

    private static Path writeSelectionManifest(
        final Path workspace,
        final String minecraftVersion,
        final String officialSourceVersion
    ) throws Exception {
        Path patchRoot = workspace.resolve(Path.of("patches", "client", minecraftVersion));
        Files.createDirectories(patchRoot);
        String sourceField = officialSourceVersion == null
            ? ""
            : "  \"officialSourceVersion\": \"" + officialSourceVersion + "\",\n";
        Files.writeString(patchRoot.resolve("patch-set.json"), """
            {
              "schemaVersion": 1,
              "minecraftVersion": "%s",
            %s  "target": "client",
              "component": "client-frontend",
              "side": "client",
              "patchSetId": "client-%s",
              "expectedOfficialJarSha1": "1111111111111111111111111111111111111111",
              "expectedOfficialJarSize": 1,
              "inherits": "patches/templates/icons.json"
            }
            """.formatted(minecraftVersion, sourceField, minecraftVersion));
        Files.writeString(patchRoot.resolve("runtime.properties"), """
            schemaVersion=1
            minecraftVersion=%s
            target=client
            component=client-frontend
            side=client
            patchSetId=client-%s
            capabilities=runtime.bootstrap
            rendererApi=blaze3d-pipeline
            rendererBackend=unknown
            shaderDialects=
            renderFeature.world-supersampling=unsupported
            renderFeature.distant-rendering=unsupported
            renderFeature.terrain-texture-sampling=unsupported
            renderFeature.extended-distance-section-fade=unsupported
            """.formatted(minecraftVersion, minecraftVersion));
        String hash = new ExactMinecraftAdapterLoader(new WorkspacePathValidator())
            .computeResolvedContractSha256(workspace, workspace.relativize(patchRoot));
        Files.writeString(patchRoot.resolve("adapter.json"), adapterManifest(hash));
        return patchRoot;
    }

    private static void refreshResolvedContractHash(final Path workspace, final Path patchRoot) throws Exception {
        ExactMinecraftAdapterLoader loader = new ExactMinecraftAdapterLoader(new WorkspacePathValidator());
        String hash = loader.computeResolvedContractSha256(workspace, workspace.relativize(patchRoot));
        String adapter = Files.readString(patchRoot.resolve("adapter.json"))
            .replaceFirst("[0-9a-f]{64}", hash);
        Files.writeString(patchRoot.resolve("adapter.json"), adapter);
    }

    private static String adapterManifest(final String hash) {
        return """
            {
              "schemaVersion": 1,
              "expectedResolvedPatchContractSha256": "%s",
              "overlaySourceRoots": ["overlays/client-test/src/main/java"],
              "render": {
                "rendererApi": "blaze3d-pipeline",
                "backendIdentity": "unknown",
                "shaderDialects": [],
                "features": {
                  "world-supersampling": "unsupported",
                  "distant-rendering": "unsupported",
                  "terrain-texture-sampling": "unsupported",
                  "extended-distance-section-fade": "unsupported"
                }
              },
              "overlayAbi": {
                "screenAccess": "gui-screen-method",
                "chunkPacketAccessor": "get-chunk-data",
                "windowIconResources": "pack-resources",
                "meshQueue": "section-task-dynamic-queue"
              }
            }
            """.formatted(hash);
    }
}
