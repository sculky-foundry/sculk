package io.sculk.patcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.install.InstallMode;
import io.sculk.patcher.install.InstallPlan;
import io.sculk.patcher.install.InstallPlanner;
import io.sculk.patcher.install.InstallRequest;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.manifest.SupportedVersions;
import io.sculk.patcher.manifest.SupportedVersionsLoader;
import io.sculk.patcher.mojang.DownloadDescriptor;
import io.sculk.patcher.mojang.MojangVersionMetadata;
import io.sculk.patcher.release.MinecraftSourceChannel;
import java.net.URI;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class RuntimeTargetCompositionJUnitTest {
    @Test
    void publicParserAcceptsExactlyClientAndServer() {
        assertEquals(List.of(RuntimeTarget.CLIENT, RuntimeTarget.SERVER), List.of(RuntimeTarget.values()));
        assertEquals(RuntimeTarget.CLIENT, RuntimeTarget.parse("client"));
        assertEquals(RuntimeTarget.SERVER, RuntimeTarget.parse("server"));
        assertThrows(IllegalArgumentException.class, () -> RuntimeTarget.parse("dedicated-server"));
        assertThrows(IllegalArgumentException.class, () -> RuntimeTarget.parse("client-integrated-server"));
        assertThrows(IllegalArgumentException.class, () -> RuntimeTarget.parse("all"));
    }

    @Test
    void deprecatedNamesMapOnlyThroughCompatibilityParser() {
        var dedicated = RuntimeTargetCompatibilityParser.parse("dedicated-server");
        var integrated = RuntimeTargetCompatibilityParser.parse("client-integrated-server");
        assertEquals(RuntimeTarget.SERVER, dedicated.target());
        assertEquals(RuntimeTarget.CLIENT, integrated.target());
        assertTrue(dedicated.deprecated());
        assertTrue(integrated.deprecationDiagnostic().orElseThrow().contains(RuntimeTargetCompatibilityParser.REMOVAL_VERSION));
        assertFalse(RuntimeTargetCompatibilityParser.parse("client").deprecated());
    }

    @Test
    void everyDeclaredClientComposesFrontendAndIntegratedServer() {
        SupportedVersions versions = repositoryVersions();
        versions.versions().forEach(version -> {
            assertEquals(EnumSet.allOf(RuntimeTarget.class), version.targets());
            assertEquals(
                List.of(RuntimeComponent.CLIENT_FRONTEND, RuntimeComponent.INTEGRATED_LOGICAL_SERVER),
                version.compositionFor(RuntimeTarget.CLIENT).stream().map(component -> component.component()).toList()
            );
            assertEquals(
                List.of(RuntimeComponent.DEDICATED_LOGICAL_SERVER),
                version.compositionFor(RuntimeTarget.SERVER).stream().map(component -> component.component()).toList()
            );
        });
        assertEquals("26.3", versions.requireSupported("26.3", RuntimeTarget.CLIENT, false).sourceVersionFor("26.3"));
    }

    @Test
    void oneClientPlanUsesOneOfficialClientInputForBothComponents() {
        SupportedVersions versions = repositoryVersions();
        InstallPlanner planner = new InstallPlanner(
            versions,
            (version, experimental) -> metadata(version, experimental ? "snapshot" : "release"),
            new WorkspacePathValidator()
        );
        InstallPlan plan = planner.plan(new InstallRequest(
            "26.2",
            EnumSet.of(RuntimeTarget.CLIENT),
            false,
            Path.of(".").toAbsolutePath(),
            InstallMode.BUILD_LOCAL_RUNTIME
        ));
        assertEquals(1, plan.steps().size());
        InstallPlan.Step client = plan.steps().getFirst();
        assertEquals(RuntimeSide.CLIENT, client.mojangSide());
        assertEquals(2, client.components().size());
        assertEquals(
            List.of(RuntimeComponent.CLIENT_FRONTEND, RuntimeComponent.INTEGRATED_LOGICAL_SERVER),
            client.components().stream().map(component -> component.component()).toList()
        );
        assertTrue(plan.describe().contains("artifactRetention=ephemeral"));
    }

    @Test
    void officialSourceChannelCoversStableAndEveryPreviewKind() {
        assertEquals(MinecraftSourceChannel.RELEASE, MinecraftSourceChannel.fromVersionId("26.2"));
        assertEquals(MinecraftSourceChannel.RELEASE, MinecraftSourceChannel.fromVersionId("26.2.1"));
        assertEquals("26.2", MinecraftSourceChannel.fromVersionId("26.2").displayVersion("26.2"));
        assertEquals("client-brand", MinecraftSourceChannel.RELEASE.clientBrandSourceDirectory());
        assertEquals("client-brand-preview", MinecraftSourceChannel.PREVIEW.clientBrandSourceDirectory());
        assertEquals("textures/gui/title/sculk.png", MinecraftSourceChannel.RELEASE.clientBrandTexturePath());
        assertEquals("textures/gui/title/sculk-preview.png", MinecraftSourceChannel.PREVIEW.clientBrandTexturePath());
        assertEquals(0x081820, MinecraftSourceChannel.RELEASE.clientBrandBackgroundRgb());
        assertEquals(0x20F8FF, MinecraftSourceChannel.RELEASE.clientBrandProgressRgb());
        assertEquals(
            ~MinecraftSourceChannel.RELEASE.clientBrandBackgroundRgb() & 0x00FFFFFF,
            MinecraftSourceChannel.PREVIEW.clientBrandBackgroundRgb()
        );
        assertEquals(
            ~MinecraftSourceChannel.RELEASE.clientBrandProgressRgb() & 0x00FFFFFF,
            MinecraftSourceChannel.PREVIEW.clientBrandProgressRgb()
        );
        assertEquals(MinecraftSourceChannel.PREVIEW, MinecraftSourceChannel.fromVersionId("26.3-rc-2"));
        assertEquals(MinecraftSourceChannel.PREVIEW, MinecraftSourceChannel.fromVersionId("26.3-pre-release-1"));
        assertEquals(MinecraftSourceChannel.PREVIEW, MinecraftSourceChannel.fromVersionId("26.3-pre-1"));
        assertEquals(MinecraftSourceChannel.PREVIEW, MinecraftSourceChannel.fromVersionId("26.3-rc-1"));
        assertEquals(
            "26.3 Preview",
            MinecraftSourceChannel.fromVersionId("26.3-rc-2").displayVersion("26.3")
        );
        assertEquals(MinecraftSourceChannel.RELEASE, MinecraftSourceChannel.requireMetadataAgreement("26.2", "release"));
        assertEquals(
            MinecraftSourceChannel.PREVIEW,
            MinecraftSourceChannel.requireMetadataAgreement("26.3-rc-2", "snapshot")
        );
        assertEquals(
            MinecraftSourceChannel.PREVIEW,
            MinecraftSourceChannel.requireMetadataAgreement("26.3-pre-release-1", "snapshot")
        );
        assertEquals(
            MinecraftSourceChannel.PREVIEW,
            MinecraftSourceChannel.requireMetadataAgreement("26.3-rc-1", "snapshot")
        );
        assertThrows(PatcherException.class, () -> MinecraftSourceChannel.fromVersionId("26.3-unknown-1"));
    }

    @Test
    void installPlanningFailsWhenMojangMetadataDisagreesWithSourceVersion() {
        InstallPlanner planner = new InstallPlanner(
            repositoryVersions(),
            (version, experimental) -> metadata(version, "snapshot"),
            new WorkspacePathValidator()
        );
        PatcherException failure = assertThrows(PatcherException.class, () -> planner.plan(new InstallRequest(
            "26.2",
            EnumSet.of(RuntimeTarget.CLIENT),
            true,
            Path.of(".").toAbsolutePath(),
            InstallMode.BUILD_LOCAL_RUNTIME
        )));
        assertTrue(failure.getMessage().contains("source channel mismatch"));
    }

    private static SupportedVersions repositoryVersions() {
        return new SupportedVersionsLoader().load(Path.of("manifests", "supported-versions.json"));
    }

    private static MojangVersionMetadata metadata(final String version, final String type) {
        Map<RuntimeSide, DownloadDescriptor> downloads = new EnumMap<>(RuntimeSide.class);
        downloads.put(RuntimeSide.CLIENT, new DownloadDescriptor(
            URI.create("https://example.invalid/client.jar"),
            "1111111111111111111111111111111111111111",
            11L
        ));
        downloads.put(RuntimeSide.SERVER, new DownloadDescriptor(
            URI.create("https://example.invalid/server.jar"),
            "2222222222222222222222222222222222222222",
            22L
        ));
        return new MojangVersionMetadata(version, type, downloads);
    }
}
