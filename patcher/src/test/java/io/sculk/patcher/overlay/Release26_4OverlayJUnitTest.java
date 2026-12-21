package io.sculk.patcher.overlay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.RuntimeComponent;
import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.adapter.ExactMinecraftAdapterLoader;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.manifest.SupportedVersionsLoader;
import java.lang.classfile.ClassFile;
import java.lang.classfile.constantpool.FieldRefEntry;
import java.lang.classfile.constantpool.MethodRefEntry;
import java.lang.classfile.constantpool.StringEntry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(60)
final class Release26_4OverlayJUnitTest {
    @TempDir
    Path workspace;

    @Test
    void compilesDeclaredSourcesWithGuiPipelineSubpassesAndBooleanCancellation() throws Exception {
        Path repository = Path.of("").toAbsolutePath().normalize();
        var paths = new WorkspacePathValidator();
        var versions = new SupportedVersionsLoader().load(repository.resolve("manifests/supported-versions.json"));
        var version = versions.requireSupported("26.4", RuntimeTarget.CLIENT, false);
        var loader = new ExactMinecraftAdapterLoader(paths);
        for (RuntimeComponent component : RuntimeComponent.requiredFor(RuntimeTarget.CLIENT)) {
            var adapter = loader.loadForComponent(repository, version, component);
            for (Path root : adapter.overlaySourceRoots()) {
                try (var files = Files.walk(repository.resolve(root))) {
                    for (Path source : files.filter(file -> file.toString().endsWith(".java")).toList()) {
                        Path destination = this.workspace.resolve(repository.relativize(source));
                        Files.createDirectories(destination.getParent());
                        Files.copy(source, destination);
                    }
                }
            }
        }
        var compiler = new OverlayCompiler(paths, versions, (ignored, selected, component) -> {
            var adapter = loader.loadForComponent(repository, selected, component);
            return new OverlayCompiler.AdapterSelection(adapter,
                adapter.overlaySourceRoots().stream().map(this.workspace::resolve).toList());
        });
        var outputs = compiler.compile(this.workspace, "26.4", Set.of(RuntimeTarget.CLIENT), this.workspace.resolve("_/session"));
        assertEquals(2, outputs.size());
        var queue = ClassFile.of().parse(outputs.getFirst().resolve(
            "net/minecraft/client/renderer/chunk/SculkSectionTaskDynamicQueue$MinecraftTaskAdapter.class"));
        assertTrue(java.util.stream.StreamSupport.stream(queue.constantPool().spliterator(), false)
            .anyMatch(entry -> entry instanceof FieldRefEntry field
            && field.name().equalsString("isCancelled") && field.type().equalsString("Z")));
        var logo = ClassFile.of().parse(outputs.getFirst().resolve("io/sculk/overlay/client/branding/SculkRenderPipelines.class"));
        assertTrue(logo.fields().stream().anyMatch(field -> field.fieldName().equalsString("SCULK_LOGO")
            && field.fieldType().equalsString("Lnet/minecraft/client/gui/GuiPipeline;")));

        Path render = outputs.getFirst().resolve("io/sculk/overlay/client/render");
        for (String renderer : List.of("SculkWorldSupersamplingRuntime", "SculkBlockOutlineSupersamplingRenderer",
                "SculkDistantEdgePreviewFilterRuntime")) {
            var pipeline = ClassFile.of().parse(render.resolve(renderer + ".class"));
            assertEquals(List.of("core/screentriangle"), java.util.stream.StreamSupport
                .stream(pipeline.constantPool().spliterator(), false)
                .filter(StringEntry.class::isInstance)
                .map(entry -> ((StringEntry) entry).stringValue())
                .filter(path -> path.startsWith("core/screen"))
                .toList(), renderer);
            assertTrue(java.util.stream.StreamSupport.stream(pipeline.constantPool().spliterator(), false)
                .anyMatch(entry -> entry instanceof MethodRefEntry method
                    && method.owner().asInternalName().equals("com/mojang/blaze3d/systems/RenderSystem")
                    && method.name().equalsString("getCompiledPipeline")
                    && method.type().equalsString("(Lcom/mojang/blaze3d/pipeline/RenderPipeline;"
                        + "Lcom/mojang/renderpearl/api/pipeline/RenderPassLayout$Subpass;)"
                        + "Lcom/mojang/renderpearl/api/pipeline/CompiledRenderPipeline;")), renderer);
        }
    }
}
