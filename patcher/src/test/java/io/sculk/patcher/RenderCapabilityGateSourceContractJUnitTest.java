package io.sculk.patcher;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

final class RenderCapabilityGateSourceContractJUnitTest {
    private static final Path RENDER_ROOT = Path.of(
        "overlays",
        "client",
        "26.3",
        "src",
        "main",
        "java",
        "io",
        "sculk",
        "overlay",
        "client",
        "render"
    );

    @Test
    void exactPreviewRenderPathsCheckCapabilitiesBeforeRendererOperations() throws Exception {
        String facade = Files.readString(RENDER_ROOT.resolve("SculkDistantEdgeAntialiasing.java"));
        String supersampling = Files.readString(RENDER_ROOT.resolve("SculkWorldSupersamplingRuntime.java"));
        String option = Files.readString(Path.of("overlays/shared-client/src/main/java/io/sculk/overlay/client/render/SculkWorldSupersamplingOption.java"));

        assertOrdered(facade, List.of(
            ".permits(SculkRenderFeature.WORLD_SUPERSAMPLING)",
            "Minecraft.getInstance().gameRenderer.mainRenderTarget()",
            "SculkWorldSupersamplingRuntime.renderAndResolve("
        ));
        assertOrdered(facade, List.of(
            ".permits(SculkRenderFeature.DISTANT_RENDERING)",
            "renderer.render(",
            "SculkDistantEdgePreviewFilterRuntime.renderAndApply("
        ));
        assertOrdered(supersampling, List.of(
            ".permits(SculkRenderFeature.WORLD_SUPERSAMPLING)",
            "if (SculkWorldSupersamplingOption.enabled())",
            "ensureSupersampleTarget(nativeTarget, scalePercent)",
            "renderer.render("
        ));

        int addMethodStart = option.indexOf("public static void addQualityWithSupersampling(");
        int addMethodEnd = option.indexOf("private static boolean available()", addMethodStart);
        assertTrue(addMethodStart >= 0 && addMethodEnd > addMethodStart);
        assertOrdered(option.substring(addMethodStart, addMethodEnd), List.of(
            "if (!available())",
            "optionsList.addSmall(vanillaOptions)",
            "return;",
            "Arrays.copyOf(vanillaOptions, vanillaOptions.length + 1)",
            "optionsList.addSmall(qualityOptions)"
        ));
    }

    private static void assertOrdered(final String source, final List<String> tokens) {
        int previous = -1;
        for (String token : tokens) {
            int current = source.indexOf(token, previous + 1);
            assertTrue(current > previous, "Missing or out-of-order render capability gate: " + token);
            previous = current;
        }
    }
}
