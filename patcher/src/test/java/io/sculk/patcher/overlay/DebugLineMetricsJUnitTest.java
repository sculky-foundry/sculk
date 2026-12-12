package io.sculk.patcher.overlay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import io.sculk.patcher.RuntimeComponent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.List;
import java.util.function.ToIntFunction;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class DebugLineMetricsJUnitTest {
    @TempDir Path root;

    @Test void debugLineBackgroundUsesRenderedFontMetrics() throws Exception {
        new MinecraftOverlayStubCatalog().write(root,
            OverlayCompilerTestSupport.exactAdapter("26.4", RuntimeComponent.CLIENT_FRONTEND));
        Path font = root.resolve("net/minecraft/client/gui/Font.java");
        Files.writeString(font, Files.readString(font)
            .replace("width(FormattedCharSequence text) { return 0; }", "width(FormattedCharSequence text) { return 47; }"));
        Path minecraft = root.resolve("net/minecraft/client/Minecraft.java");
        Files.writeString(minecraft, Files.readString(minecraft)
            .replace("Font font = null;", "Font font = new net.minecraft.client.gui.Font();"));
        Path classes = Files.createDirectories(root.resolve("classes"));
        List<String> arguments = new ArrayList<>(List.of("-d", classes.toString()));
        try (var files = Files.walk(root)) {
            files.filter(f -> f.toString().endsWith(".java")).forEach(f -> arguments.add(f.toString()));
        }
        arguments.add(Path.of("overlays/client/26.4/src/main/java/io/sculk/overlay/client/ui/SculkMenuTypography.java").toString());
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, arguments.toArray(String[]::new)));
        try (var loader = new URLClassLoader(new java.net.URL[]{classes.toUri().toURL()}, ClassLoader.getPlatformClassLoader())) {
            Class<?> typography = loader.loadClass("io.sculk.overlay.client.ui.SculkMenuTypography");
            ToIntFunction<String> vanillaWidth = text -> 12;
            try (var widths = (IntStream) typography.getMethod("menuDebugLineWidths", Stream.class, ToIntFunction.class)
                .invoke(null, Stream.of("frames and timing", "another line"), vanillaWidth)) {
                assertEquals(List.of(47, 47), widths.boxed().toList());
            }
        }
    }
}
