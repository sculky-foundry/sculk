package io.sculk.overlay.client.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

final class SculkRenderCapabilitySetJUnitTest {
    @Test
    void previewPipelineWrapperPreservesTheCompleteExperimentalFeatureSet() throws Exception {
        var preview = fromProperties(properties("26.4"));
        var stable = fromProperties(properties("26.3"));
        assertEquals("renderpearl-minecraft-pipeline", preview.rendererApi());
        assertEquals(stable.featureStates(), preview.featureStates());
        assertEquals(stable.runtimeCapabilityIds(), preview.runtimeCapabilityIds());
    }

    @Test
    void unsupportedFeatureRejectsActionWithoutInvokingIt() {
        SculkRenderCapabilitySet capabilities = SculkRenderCapabilitySet.fromMetadata(
            metadata("blaze3d-pipeline", "unknown", "", SculkRenderFeatureState.UNSUPPORTED),
            Set.of()
        );
        AtomicBoolean invoked = new AtomicBoolean();

        SculkRenderFeatureDecision decision = capabilities.decision(
            SculkRenderFeature.WORLD_SUPERSAMPLING
        );

        assertEquals(SculkRenderFeatureState.UNSUPPORTED, decision.state());
        assertFalse(decision.permitsUse());
        assertFalse(decision.runIfPermitted(() -> invoked.set(true)));
        assertFalse(invoked.get());
    }

    @Test
    void experimentalFeatureRequiresItsDeclaredRuntimeCapability() {
        Map<String, String> experimental = metadata(
            "renderpearl",
            "unknown",
            "glsl-150,glsl-330",
            SculkRenderFeatureState.UNSUPPORTED
        );
        experimental.put(
            SculkRenderFeature.WORLD_SUPERSAMPLING.metadataProperty(),
            SculkRenderFeatureState.EXPERIMENTAL.metadataValue()
        );

        assertThrows(
            IllegalArgumentException.class,
            () -> SculkRenderCapabilitySet.fromMetadata(experimental, Set.of())
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> SculkRenderCapabilitySet.fromMetadata(
                metadata("blaze3d-pipeline", "unknown", "", SculkRenderFeatureState.UNSUPPORTED),
                Set.of("client.rendering.world-supersampling")
            )
        );
    }

    @Test
    void stableConfigurationsExposeTheSameExperimentalFeatures() throws Exception {
        for (String stableVersion : List.of("26.1", "26.1.1", "26.1.2", "26.2")) {
            Properties stableProperties = properties(stableVersion);
            SculkRenderCapabilitySet stable = fromProperties(stableProperties);
            assertEquals("blaze3d-pipeline", stable.rendererApi(), stableVersion);
            assertEquals("unknown", stable.rendererBackend(), stableVersion);
            assertEquals(Set.of("glsl-150", "glsl-330"), stable.shaderDialects(), stableVersion);
            for (SculkRenderFeature feature : SculkRenderFeature.values()) {
                SculkRenderFeatureState expected = feature == SculkRenderFeature.EXTENDED_DISTANCE_SECTION_FADE
                    ? SculkRenderFeatureState.UNSUPPORTED : SculkRenderFeatureState.EXPERIMENTAL;
                assertEquals(
                    expected,
                    stable.decision(feature).state(),
                    stableVersion + " " + feature.metadataName()
                );
                assertEquals(expected != SculkRenderFeatureState.UNSUPPORTED,
                    stable.permits(feature), stableVersion + " " + feature.metadataName());
            }
            assertTrue(
                stable.runtimeCapabilityIds().contains("client.rendering.world-supersampling"),
                stableVersion
            );
            assertTrue(
                stable.runtimeCapabilityIds().contains("client.rendering.distant-rendering"),
                stableVersion
            );
        }

        SculkRenderCapabilitySet preview = fromProperties(properties("26.3"));
        assertEquals("renderpearl", preview.rendererApi());
        assertEquals("unknown", preview.rendererBackend());
        assertEquals(Set.of("glsl-150", "glsl-330"), preview.shaderDialects());
        for (SculkRenderFeature feature : SculkRenderFeature.values()) {
            SculkRenderFeatureState expected = feature == SculkRenderFeature.EXTENDED_DISTANCE_SECTION_FADE
                ? SculkRenderFeatureState.UNSUPPORTED
                : SculkRenderFeatureState.EXPERIMENTAL;
            assertEquals(expected, preview.decision(feature).state());
            assertEquals(expected != SculkRenderFeatureState.UNSUPPORTED, preview.permits(feature));
        }
        AtomicBoolean invoked = new AtomicBoolean();
        assertTrue(
            preview.decision(SculkRenderFeature.WORLD_SUPERSAMPLING)
                .runIfPermitted(() -> invoked.set(true))
        );
        assertTrue(invoked.get());
    }

    @Test
    void missingOrInvalidRenderMetadataFailsClosed() {
        Map<String, String> missingBackend = metadata(
            "blaze3d-pipeline",
            "unknown",
            "",
            SculkRenderFeatureState.UNSUPPORTED
        );
        missingBackend.remove(SculkRenderCapabilitySet.RENDERER_BACKEND_PROPERTY);
        assertThrows(
            IllegalArgumentException.class,
            () -> SculkRenderCapabilitySet.fromMetadata(missingBackend, Set.of())
        );

        Map<String, String> invalidState = metadata(
            "blaze3d-pipeline",
            "unknown",
            "",
            SculkRenderFeatureState.UNSUPPORTED
        );
        invalidState.put(SculkRenderFeature.DISTANT_RENDERING.metadataProperty(), "available");
        assertThrows(
            IllegalArgumentException.class,
            () -> SculkRenderCapabilitySet.fromMetadata(invalidState, Set.of())
        );

        Map<String, String> unknownFeature = metadata(
            "blaze3d-pipeline",
            "unknown",
            "",
            SculkRenderFeatureState.UNSUPPORTED
        );
        unknownFeature.put("renderFeature.future-assumption", "supported");
        assertThrows(
            IllegalArgumentException.class,
            () -> SculkRenderCapabilitySet.fromMetadata(unknownFeature, Set.of())
        );
    }

    private static Map<String, String> metadata(
        final String rendererApi,
        final String rendererBackend,
        final String shaderDialects,
        final SculkRenderFeatureState state
    ) {
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put(SculkRenderCapabilitySet.RENDERER_API_PROPERTY, rendererApi);
        metadata.put(SculkRenderCapabilitySet.RENDERER_BACKEND_PROPERTY, rendererBackend);
        metadata.put(SculkRenderCapabilitySet.SHADER_DIALECTS_PROPERTY, shaderDialects);
        for (SculkRenderFeature feature : SculkRenderFeature.values()) {
            metadata.put(feature.metadataProperty(), state.metadataValue());
        }
        return metadata;
    }

    private static Properties properties(final String version) throws IOException {
        Properties properties = new Properties();
        Path path = Path.of("patches", "client", version, "runtime.properties");
        try (InputStream input = Files.newInputStream(path)) {
            properties.load(input);
        }
        return properties;
    }

    private static SculkRenderCapabilitySet fromProperties(final Properties properties) {
        Map<String, String> metadata = new LinkedHashMap<>();
        for (String key : properties.stringPropertyNames()) {
            metadata.put(key, properties.getProperty(key));
        }
        Set<String> runtimeCapabilities = new LinkedHashSet<>(Arrays.asList(
            properties.getProperty("capabilities", "").split(",")
        ));
        return SculkRenderCapabilitySet.fromMetadata(metadata, runtimeCapabilities);
    }
}
