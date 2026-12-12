package io.sculk.patcher.overlay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.RuntimeComponent;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@Tag("unit")
@Timeout(30)
final class MinecraftOverlayStubCatalogJUnitTest {
    @TempDir
    Path temporaryDirectory;

    @ParameterizedTest(name = "{0}: exact client stub profile")
    @CsvSource({
        "26.1, true, false",
        "26.1.1, true, false",
        "26.1.2, true, false",
        "26.2, false, false",
        "26.3, false, true"
    })
    void selectsExactClientStubProfileForEverySupportedVersion(
        final String version,
        final boolean screenOwnedByMinecraft,
        final boolean usesRenderPearl
    ) throws Exception {
        MinecraftOverlayStubCatalog catalog =
            new MinecraftOverlayStubCatalog();

        Path root = this.temporaryDirectory.resolve(version);

        catalog.write(
            root,
            OverlayCompilerTestSupport.exactAdapter(
                version,
                RuntimeComponent.CLIENT_FRONTEND
            )
        );

        String minecraft = Files.readString(
            root.resolve("net/minecraft/client/Minecraft.java")
        );

        assertEquals(
            screenOwnedByMinecraft,
            minecraft.contains("public Screen screen;")
        );

        assertEquals(
            !screenOwnedByMinecraft,
            minecraft.contains("public final Gui gui")
        );

        assertEquals(
            usesRenderPearl,
            Files.isRegularFile(
                root.resolve(
                    "com/mojang/renderpearl/api/pipeline/RenderPipeline.java"
                )
            )
        );

        assertEquals(
            !usesRenderPearl,
            Files.isRegularFile(
                root.resolve(
                    "com/mojang/blaze3d/pipeline/RenderPipeline.java"
                )
            )
        );

        assertEquals(
            !screenOwnedByMinecraft,
            Files.isRegularFile(
                root.resolve("net/minecraft/client/gui/Gui.java")
            )
        );

        String component = Files.readString(
            root.resolve("net/minecraft/network/chat/Component.java")
        );
        String style = Files.readString(
            root.resolve("net/minecraft/network/chat/Style.java")
        );
        assertTrue(component.contains("MutableComponent copy()"));
        assertTrue(style.contains("withFont(FontDescription font)"));
        assertTrue(style.contains("withUnderlined(Boolean underlined)"));
        assertTrue(Files.isRegularFile(
            root.resolve("net/minecraft/client/gui/components/AbstractButton.java")
        ));
        String screen = Files.readString(root.resolve("net/minecraft/client/gui/screens/Screen.java"));
        assertTrue(screen.contains("Component getTitle()"));
        assertTrue(Files.readString(root.resolve("net/minecraft/client/gui/Font.java"))
            .contains("class Font"));
        assertTrue(Files.readString(root.resolve(
            "net/minecraft/client/gui/layouts/HeaderAndFooterLayout.java"))
            .contains("addTitleHeader(Component title, Font font)"));
        assertTrue(Files.readString(root.resolve(
            "net/minecraft/client/gui/components/FocusableTextWidget.java"))
            .contains("builder(Component title, Font font)"));

        String option = Files.readString(root.resolve("net/minecraft/client/OptionInstance.java"));
        assertEquals(screenOwnedByMinecraft,
            option.contains("java.util.function.Consumer<? super T> listener"));
        assertEquals(!screenOwnedByMinecraft,
            option.contains("ValueUpdateListener<? super T> listener"));

        String resourcesBuilder = Files.readString(root.resolve(
            "net/minecraft/server/packs/VanillaPackResourcesBuilder.java"));
        assertTrue(resourcesBuilder.contains("exposeNamespace(String... namespaces)"));

        assertTrue(Files.isRegularFile(root.resolve("net/minecraft/client/renderer/SubmitNodeCollector.java")));
        if (!usesRenderPearl) {
            String target = Files.readString(root.resolve("com/mojang/blaze3d/pipeline/RenderTarget.java"));
            assertTrue(target.contains("com.mojang.blaze3d.textures"));
            assertTrue(!target.contains("renderpearl"));
            String pass = Files.readString(root.resolve("com/mojang/blaze3d/systems/RenderPass.java"));
            assertTrue(pass.contains("bindTexture(String name, GpuTextureView view, GpuSampler sampler)"));
        }

        if (usesRenderPearl) {
            String poseStack = Files.readString(
                root.resolve("com/mojang/blaze3d/vertex/PoseStack.java")
            );
            String voxelShape = Files.readString(
                root.resolve("net/minecraft/world/phys/shapes/VoxelShape.java")
            );
            String colorTargetState = Files.readString(
                root.resolve("com/mojang/renderpearl/api/pipeline/ColorTargetState.java")
            );
            String blendFunction = Files.readString(
                root.resolve("com/mojang/renderpearl/api/pipeline/BlendFunction.java")
            );
            assertTrue(poseStack.contains("public Pose last()")
                    && poseStack.contains("public Matrix4f pose()"),
                "The exact preview stubs must expose the inspected outline pose ABI");
            assertTrue(voxelShape.contains("forAllEdges(Shapes.DoubleLineConsumer consumer)"),
                "The exact preview stubs must expose the inspected shape-edge ABI");
            assertTrue(colorTargetState.contains("ColorTargetState(BlendFunction blendFunction)")
                    && blendFunction.contains("TRANSLUCENT_PREMULTIPLIED_ALPHA"),
                "The exact preview stubs must expose the inspected analytic-outline blend ABI");
        }
    }

    @Test
    void logicalServerCatalogDoesNotLeakClientAbiStubs() {
        Path root = this.temporaryDirectory.resolve("server");

        new MinecraftOverlayStubCatalog().write(
            root,
            OverlayCompilerTestSupport.exactAdapter(
                "26.2",
                RuntimeComponent.DEDICATED_LOGICAL_SERVER
            )
        );

        assertTrue(
            Files.isRegularFile(
                root.resolve("net/minecraft/server/level/ChunkMap.java")
            )
        );

        assertFalse(
            Files.exists(
                root.resolve("net/minecraft/client/Minecraft.java")
            )
        );
    }
}
