package io.sculk.overlay.client.render;

import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public record SculkRenderCapabilitySet(
    String rendererApi,
    String rendererBackend,
    Set<String> shaderDialects,
    Map<SculkRenderFeature, SculkRenderFeatureState> featureStates,
    Set<String> runtimeCapabilityIds
) {
    public static final String RENDERER_API_PROPERTY = "rendererApi";
    public static final String RENDERER_BACKEND_PROPERTY = "rendererBackend";
    public static final String SHADER_DIALECTS_PROPERTY = "shaderDialects";

    private static final Set<String> KNOWN_RENDERER_APIS = Set.of(
        "blaze3d-pipeline",
        "renderpearl",
        "renderpearl-minecraft-pipeline"
    );

    public SculkRenderCapabilitySet {
        rendererApi = requireRendererApi(rendererApi);
        rendererBackend = requireExactValue(rendererBackend, RENDERER_BACKEND_PROPERTY);
        shaderDialects = immutableExactValues(shaderDialects, SHADER_DIALECTS_PROPERTY);
        featureStates = immutableFeatureStates(featureStates);
        runtimeCapabilityIds = immutableExactValues(runtimeCapabilityIds, "runtime capability");
        validateRuntimeCapabilityLinks(featureStates, runtimeCapabilityIds);
    }

    public static SculkRenderCapabilitySet fromMetadata(
        final Map<String, String> metadata,
        final Set<String> runtimeCapabilityIds
    ) {
        Objects.requireNonNull(metadata, "metadata");
        rejectUnknownFeatureMetadata(metadata);
        EnumMap<SculkRenderFeature, SculkRenderFeatureState> featureStates =
            new EnumMap<>(SculkRenderFeature.class);
        for (SculkRenderFeature feature : SculkRenderFeature.values()) {
            featureStates.put(
                feature,
                SculkRenderFeatureState.fromMetadataValue(
                    required(metadata, feature.metadataProperty())
                )
            );
        }
        return new SculkRenderCapabilitySet(
            required(metadata, RENDERER_API_PROPERTY),
            required(metadata, RENDERER_BACKEND_PROPERTY),
            shaderDialects(metadata),
            featureStates,
            runtimeCapabilityIds
        );
    }

    public SculkRenderFeatureDecision decision(final SculkRenderFeature feature) {
        Objects.requireNonNull(feature, "feature");
        return new SculkRenderFeatureDecision(feature, this.featureStates.get(feature));
    }

    public boolean permits(final SculkRenderFeature feature) {
        return decision(feature).permitsUse();
    }

    private static void rejectUnknownFeatureMetadata(final Map<String, String> metadata) {
        Set<String> knownProperties = new LinkedHashSet<>();
        for (SculkRenderFeature feature : SculkRenderFeature.values()) {
            knownProperties.add(feature.metadataProperty());
        }
        for (String key : metadata.keySet()) {
            if (key.startsWith("renderFeature.") && !knownProperties.contains(key)) {
                throw new IllegalArgumentException("Unknown Sculk render feature metadata: " + key);
            }
        }
    }

    private static String requireRendererApi(final String rendererApi) {
        String exact = requireExactValue(rendererApi, RENDERER_API_PROPERTY);
        if (!KNOWN_RENDERER_APIS.contains(exact)) {
            throw new IllegalArgumentException("Unknown Sculk renderer API: " + exact);
        }
        return exact;
    }

    private static String requireExactValue(final String value, final String name) {
        if (value == null || value.isBlank() || !value.equals(value.trim())) {
            throw new IllegalArgumentException("Invalid Sculk render metadata value for " + name);
        }
        return value;
    }

    private static Set<String> immutableExactValues(final Set<String> values, final String name) {
        Objects.requireNonNull(values, name);
        LinkedHashSet<String> copy = new LinkedHashSet<>();
        for (String value : values) {
            String exact = requireExactValue(value, name);
            if (!copy.add(exact)) {
                throw new IllegalArgumentException(
                    "Duplicate Sculk render metadata value for " + name + ": " + exact
                );
            }
        }
        return Collections.unmodifiableSet(copy);
    }

    private static Map<SculkRenderFeature, SculkRenderFeatureState> immutableFeatureStates(
        final Map<SculkRenderFeature, SculkRenderFeatureState> featureStates
    ) {
        Objects.requireNonNull(featureStates, "featureStates");
        EnumMap<SculkRenderFeature, SculkRenderFeatureState> copy =
            new EnumMap<>(SculkRenderFeature.class);
        copy.putAll(featureStates);
        for (SculkRenderFeature feature : SculkRenderFeature.values()) {
            if (!copy.containsKey(feature) || copy.get(feature) == null) {
                throw new IllegalArgumentException(
                    "Missing Sculk render feature metadata: " + feature.metadataProperty()
                );
            }
        }
        if (copy.size() != SculkRenderFeature.values().length) {
            throw new IllegalArgumentException("Unexpected Sculk render feature metadata");
        }
        return Collections.unmodifiableMap(copy);
    }

    private static void validateRuntimeCapabilityLinks(
        final Map<SculkRenderFeature, SculkRenderFeatureState> featureStates,
        final Set<String> runtimeCapabilityIds
    ) {
        for (SculkRenderFeature feature : SculkRenderFeature.values()) {
            feature.runtimeCapabilityId().ifPresent(capabilityId -> {
                boolean statePermitsUse = featureStates.get(feature).permitsUse();
                boolean capabilityDeclared = runtimeCapabilityIds.contains(capabilityId);
                if (statePermitsUse != capabilityDeclared) {
                    throw new IllegalArgumentException(
                        "Render feature " + feature.metadataName()
                            + (statePermitsUse ? " requires runtime capability " : " rejects runtime capability ")
                            + capabilityId
                    );
                }
            });
        }
    }

    private static Set<String> shaderDialects(final Map<String, String> metadata) {
        if (!metadata.containsKey(SHADER_DIALECTS_PROPERTY)) {
            throw new IllegalArgumentException(
                "Missing Sculk render metadata: " + SHADER_DIALECTS_PROPERTY
            );
        }
        String value = metadata.get(SHADER_DIALECTS_PROPERTY);
        if (value == null) {
            throw new IllegalArgumentException(
                "Missing Sculk render metadata: " + SHADER_DIALECTS_PROPERTY
            );
        }
        if (value.isEmpty()) {
            return Set.of();
        }
        LinkedHashSet<String> dialects = new LinkedHashSet<>();
        for (String dialect : value.split(",", -1)) {
            String exact = requireExactValue(dialect, SHADER_DIALECTS_PROPERTY);
            if (!dialects.add(exact)) {
                throw new IllegalArgumentException("Duplicate Sculk shader dialect: " + exact);
            }
        }
        return dialects;
    }

    private static String required(final Map<String, String> metadata, final String key) {
        if (!metadata.containsKey(key)) {
            throw new IllegalArgumentException("Missing Sculk render metadata: " + key);
        }
        return requireExactValue(metadata.get(key), key);
    }
}
