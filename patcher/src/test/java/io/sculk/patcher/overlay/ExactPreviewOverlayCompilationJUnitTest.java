package io.sculk.patcher.overlay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.patch.OverlayABIVerifier;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.reflect.AccessFlag;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class ExactPreviewOverlayCompilationJUnitTest {
    private static final List<Path> SOURCE_ROOTS = List.of(
        Path.of("overlays", "shared-client-core", "src", "main", "java"),
        Path.of("overlays", "shared-client", "src", "main", "java"),
        Path.of("overlays", "client", "26.3", "src", "main", "java"),
        Path.of("overlays", "adapters", "client", "chunk", "packet-data", "src", "main", "java"),
        Path.of("overlays", "shared-logical-server", "src", "main", "java"),
        Path.of("overlays", "shared-logical-server-minecraft", "src", "main", "java"),
        Path.of("overlays", "shared-integrated-server", "src", "main", "java"),
        Path.of("overlays", "components", "integrated-logical-server", "26.3", "src", "main", "java")
    );

    @TempDir
    Path temporaryDirectory;

    @Test
    void exactPreviewClientCompositionCompilesAtJava25AfterRuntimeSeparation() throws Exception {
        Path repository = locateRepositoryRoot();
        Path workspace = Files.createDirectories(this.temporaryDirectory.resolve("workspace"));
        for (Path sourceRoot : SOURCE_ROOTS) {
            copyTree(repository.resolve(sourceRoot), workspace.resolve(sourceRoot));
        }

        List<Path> outputs = OverlayCompilerTestSupport.create(workspace).compile(
            workspace,
            "26.3",
            Set.of(RuntimeTarget.CLIENT),
            workspace.resolve(Path.of("_", "sessions", "exact-preview-overlay"))
        );
        List<Path> classes;
        try (Stream<Path> paths = outputs.stream().flatMap(output -> {
            try {
                return Files.walk(output);
            } catch (java.io.IOException exception) {
                throw new java.io.UncheckedIOException(exception);
            }
        })) {
            classes = paths.filter(path -> path.toString().endsWith(".class")).toList();
        }

        assertTrue(classes.stream().anyMatch(path ->
            path.endsWith(Path.of("io", "sculk", "overlay", "client", "render",
                "SculkWorldSupersamplingRuntime.class"))));
        assertTrue(classes.stream().anyMatch(path ->
            path.endsWith(Path.of("io", "sculk", "overlay", "client", "render",
                "SculkDistantEdgeAntialiasing.class"))));
        assertTrue(classes.stream().anyMatch(path ->
            path.endsWith(Path.of("io", "sculk", "overlay", "client", "render",
                "SculkDistantEdgePreviewFilterRuntime.class"))));
        assertTrue(classes.stream().anyMatch(path ->
            path.endsWith(Path.of("io", "sculk", "overlay", "client", "ui",
                "SculkMouseFocus.class"))));
        assertTrue(classes.stream().anyMatch(path ->
            path.endsWith(Path.of("io", "sculk", "overlay", "client", "ui",
                "SculkActiveScreenAccess.class"))));
        assertTrue(classes.stream().anyMatch(path ->
            path.endsWith(Path.of("io", "sculk", "overlay", "client", "ui",
                "SculkMenuTypography.class"))));
        assertTrue(classes.stream().anyMatch(path ->
            path.endsWith(Path.of("io", "sculk", "overlay", "client", "resource",
                "SculkClientResourceNamespaces.class"))));
        assertTrue(classes.stream().anyMatch(path ->
            path.endsWith(Path.of("io", "sculk", "overlay", "client", "chunk",
                "SculkClientChunkCacheAccess.class"))));
        Path supersampling = classes.stream().filter(path -> path.endsWith(Path.of(
            "io", "sculk", "overlay", "client", "render", "SculkWorldSupersamplingRuntime.class"
        ))).findFirst().orElseThrow();
        Path previewFilter = classes.stream().filter(path -> path.endsWith(Path.of(
            "io", "sculk", "overlay", "client", "render", "SculkDistantEdgePreviewFilterRuntime.class"
        ))).findFirst().orElseThrow();
        String supersamplingSymbols = Files.readString(supersampling, StandardCharsets.ISO_8859_1);
        String previewFilterSymbols = Files.readString(previewFilter, StandardCharsets.ISO_8859_1);
        assertFalse(supersamplingSymbols.contains("withSampler"));
        assertFalse(previewFilterSymbols.contains("withSampler"));
        assertFalse(supersamplingSymbols.contains("bindTexture"));
        assertFalse(previewFilterSymbols.contains("bindTexture"));
        assertTrue(supersamplingSymbols.contains("IN_SAMPLER"));
        assertTrue(previewFilterSymbols.contains("COMBINED_IMAGE_SAMPLER"));
        for (Path classFile : classes) {
            assertEquals(ClassFile.JAVA_25_VERSION, ClassFile.of().parse(classFile).majorVersion());
        }

        Path clientOutput = outputs.stream()
            .filter(output -> Files.isRegularFile(output.resolve(Path.of(
                "io", "sculk", "overlay", "client", "render", "SculkWorldSupersamplingRuntime.class"
            ))))
            .findFirst()
            .orElseThrow();
        Map<String, byte[]> exactClasses = new LinkedHashMap<>();
        try (Stream<Path> paths = Files.walk(clientOutput)) {
            for (Path classFile : paths.filter(path -> path.toString().endsWith(".class")).toList()) {
                exactClasses.put(
                    clientOutput.relativize(classFile).toString().replace('\\', '/'),
                    Files.readAllBytes(classFile)
                );
            }
        }
        String gpuTextureEntry = "com/mojang/renderpearl/api/textures/GpuTexture.class";
        for (String interfaceEntry : List.of(
            gpuTextureEntry,
            "com/mojang/renderpearl/api/textures/GpuTextureView.class",
            "com/mojang/renderpearl/api/textures/GpuSampler.class",
            "com/mojang/renderpearl/api/buffers/GpuBuffer.class",
            "com/mojang/renderpearl/api/commands/CommandEncoder.class",
            "com/mojang/renderpearl/api/commands/RenderPass.class",
            "com/mojang/renderpearl/api/device/GpuDevice.class"
        )) {
            assertTrue(ClassFile.of().parse(exactClasses.get(interfaceEntry))
                .flags().has(AccessFlag.INTERFACE));
        }
        try (URLClassLoader loader = new URLClassLoader(
            new java.net.URL[] {clientOutput.toUri().toURL()},
            ClassLoader.getPlatformClassLoader()
        )) {
            Class<?> gpuBuffer = Class.forName(
                "com.mojang.renderpearl.api.buffers.GpuBuffer",
                false,
                loader
            );
            assertEquals(8, gpuBuffer.getField("USAGE_COPY_DST").getInt(null));
            assertEquals(128, gpuBuffer.getField("USAGE_UNIFORM").getInt(null));

            Class<?> listener = Class.forName("net.minecraft.client.multiplayer.ClientPacketListener", true, loader);
            Class<?> brandDisplay = Class.forName(
                "io.sculk.overlay.client.branding.SculkServerBrandDisplay",
                true,
                loader
            );
            var displayName = brandDisplay.getMethod("displayName", listener);
            assertEquals("Vanilla", displayName.invoke(null, listener.getConstructor(String.class).newInstance("vanilla")));
            assertEquals("Sculk", displayName.invoke(null, listener.getConstructor(String.class).newInstance("Sculk")));
            assertEquals("fabric", displayName.invoke(null, listener.getConstructor(String.class).newInstance("fabric")));
        }
        Map<String, byte[]> classKindMismatch = new LinkedHashMap<>(exactClasses);
        classKindMismatch.put(
            gpuTextureEntry,
            ClassFile.of().build(
                ClassDesc.ofInternalName("com/mojang/renderpearl/api/textures/GpuTexture"),
                builder -> builder.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_SUPER)
            )
        );
        PatcherException wrongOwnerKind = assertThrows(PatcherException.class, () ->
            new OverlayABIVerifier().verify(
                classKindMismatch,
                Set.of("io/sculk/overlay/client/render/SculkWorldSupersamplingRuntime.class"),
                "exact preview class-kind regression"
            )
        );
        assertTrue(wrongOwnerKind.getMessage().contains(
            "expects interface but exact runtime declares class: "
                + "com/mojang/renderpearl/api/textures/GpuTexture"
        ));

        exactClasses.remove("com/mojang/renderpearl/api/commands/RenderPass.class");
        PatcherException missingRenderPearl = assertThrows(PatcherException.class, () ->
            new OverlayABIVerifier().verify(
                exactClasses,
                Set.of("io/sculk/overlay/client/render/SculkWorldSupersamplingRuntime.class"),
                "exact preview ABI regression"
            )
        );
        assertTrue(missingRenderPearl.getMessage().contains(
            "com/mojang/renderpearl/api/commands/RenderPass"
        ));
    }

    private static void copyTree(final Path source, final Path target) throws Exception {
        if (!Files.isDirectory(source)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(source)) {
            for (Path path : paths.toList()) {
                Path relative = source.relativize(path);
                Path destination = target.resolve(relative);
                if (Files.isDirectory(path)) {
                    Files.createDirectories(destination);
                } else {
                    Files.createDirectories(destination.getParent());
                    Files.copy(path, destination, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    private static Path locateRepositoryRoot() {
        Path current = Path.of("").toAbsolutePath().normalize();
        while (current != null && !Files.isRegularFile(current.resolve("settings.gradle.kts"))) {
            current = current.getParent();
        }
        if (current == null) {
            throw new IllegalStateException("Cannot locate the Sculk repository root");
        }
        return current;
    }
}
