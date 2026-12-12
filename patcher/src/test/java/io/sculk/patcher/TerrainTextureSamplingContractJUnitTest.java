package io.sculk.patcher;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;

import io.sculk.patcher.json.JSONParser;
import io.sculk.patcher.json.JSONValue;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

final class TerrainTextureSamplingContractJUnitTest {
    @Test
    void legacyTerrainStagesWireTheSharedFilterThroughHashGuardedReplacements() throws Exception {
        Path root = locateRepositoryRoot();
        for (String version : List.of("26.1", "26.1.1", "26.1.2", "26.2")) {
            Path exactRoot = root.resolve("patches/client/" + version);
            var patch = JSONParser.parse(Files.readString(exactRoot.resolve("patch-set.json"))).asObject();
            var step = patch.requiredArray("steps").values().stream().map(JSONValue::asObject)
                .filter(value -> "inject-client-terrain-sampling-include".equals(value.requiredString("id")))
                .findFirst().orElseThrow();
            assertEquals("copyOwnedFile", step.requiredString("type"));
            assertEquals("assets/minecraft/shaders/core/terrain.fsh", step.requiredString("target"));
            assertEquals("a924d89492315e77205f5a0d803eb8de7d5bb9d34e8ed7ca4b6081f20f47d9d4",
                step.requiredString("expectedTargetSha256"));
            String shader = Files.readString(exactRoot.resolve(step.requiredString("source")));
            assertTrue(shader.contains("#moj_import <minecraft:texture_sampling.glsl>"));
            assertTrue(shader.contains("sampleRGSS(Sampler0, texCoord0, texelSize)"));
            assertTrue(shader.contains("sampleNearest(Sampler0, texCoord0, texelSize)"));
            assertTrue(shader.contains("ChunkVisibility") && shader.contains("ALPHA_CUTOUT")
                && shader.contains("apply_fog("));
        }
    }

    @Test
    void exactPreviewTerrainShadersPackageTheExistingFootprintBasedMipPolicy() throws Exception {
        Path root = locateRepositoryRoot();
        String sampling = Files.readString(root.resolve(
            "patches/templates/render/shaders/include/texture_sampling.glsl"
        ));
        String patchSet = Files.readString(root.resolve("patches/templates/client-bootstrap.json"));

        assertTrue(sampling.contains("float sculkStableMipBias(vec2 du, vec2 dv, vec2 pixelSize)")
                && sampling.contains("smoothstep(1.25, 4.0, footprint) * 0.55")
                && sampling.contains("du * derivativeScale, dv * derivativeScale")
                && sampling.contains("mipLevel += sculkStableMipBias(du, dv, pixelSize)"),
            "The exact preview sampling override must retain its current bounded footprint policy");
        assertFalse(sampling.lines().anyMatch(line -> line.stripLeading().startsWith("#version")),
            "An include resource must not declare #version because Minecraft prepends it to another shader");
        assertTrue(sampling.startsWith("#ifndef MINECRAFT_TEXTURE_SAMPLING_GLSL\n")
                || sampling.startsWith("#ifndef MINECRAFT_TEXTURE_SAMPLING_GLSL\r\n"));
        assertTrue(sampling.contains("#define MINECRAFT_TEXTURE_SAMPLING_GLSL"));
        assertTrue(sampling.stripTrailing().endsWith("#endif"));
        assertTrue(patchSet.contains("\"source\": \"render/shaders/include/texture_sampling.glsl\"")
                && patchSet.contains("\"target\": \"assets/minecraft/shaders/include/texture_sampling.glsl\""),
            "The owned sampling include must remain visible at the exact runtime resource path");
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
