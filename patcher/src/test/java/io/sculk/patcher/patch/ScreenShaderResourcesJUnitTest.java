package io.sculk.patcher.patch;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.PatcherException;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

final class ScreenShaderResourcesJUnitTest {
    private static final String CORE = "assets/minecraft/shaders/core/";

    @ParameterizedTest
    @CsvSource({
        "SculkWorldSupersamplingRuntime, world_supersample_resolve",
        "SculkBlockOutlineSupersamplingRenderer, block_outline_vector",
        "SculkDistantEdgePreviewFilterRuntime, distant_edge_antialias"
    })
    void requiresTheReferencedVertexAndFragmentInTheSameJar(final String renderer, final String fragment) {
        String owner = "io/sculk/overlay/client/render/" + renderer;
        String path = owner + ".class";
        Set<String> owned = Set.of(path);
        ArchiveEntryContent shader = ArchiveEntryContent.bytes(new byte[] {1}, "test shader");
        for (String vertex : List.of("screenquad", "screentriangle")) {
            byte[] bytes = ClassFile.of().build(ClassDesc.ofInternalName(owner), builder -> {
                builder.constantPool().stringEntry("core/" + vertex);
                builder.constantPool().stringEntry("core/" + fragment);
            });
            Map<String, ArchiveEntryContent> entries = new HashMap<>();
            entries.put(path, ArchiveEntryContent.bytes(bytes, renderer));
            entries.put(CORE + fragment + ".fsh", shader);
            String other = vertex.equals("screenquad") ? "screentriangle" : "screenquad";
            entries.put(CORE + other + ".vsh", shader);
            PatcherException missing = assertThrows(PatcherException.class,
                () -> RuntimeVerifier.verifyScreenShaders(entries, owned));
            assertTrue(missing.getMessage().contains(CORE + vertex + ".vsh"));
            assertTrue(missing.getMessage().contains(renderer));

            entries.put(CORE + vertex + ".vsh", shader);
            RuntimeVerifier.verifyScreenShaders(entries, owned);

            entries.put(CORE + fragment + ".fsh", ArchiveEntryContent.bytes(new byte[0], "empty shader"));
            PatcherException empty = assertThrows(PatcherException.class,
                () -> RuntimeVerifier.verifyScreenShaders(entries, owned));
            assertTrue(empty.getMessage().contains(CORE + fragment + ".fsh"));
        }
    }
}
