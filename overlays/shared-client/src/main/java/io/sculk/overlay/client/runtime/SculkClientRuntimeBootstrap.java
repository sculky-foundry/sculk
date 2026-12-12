package io.sculk.overlay.client.runtime;

import io.sculk.overlay.client.diagnostics.SculkClientDiagnostics;
import io.sculk.overlay.client.render.SculkRenderCapabilitySet;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

public final class SculkClientRuntimeBootstrap {
    private static final String METADATA_RESOURCE = "META-INF/sculk/runtime.properties";
    private static volatile SculkClientRuntimeContext context;

    private SculkClientRuntimeBootstrap() {
    }

    public static SculkClientRuntimeContext bootstrap() {
        SculkClientRuntimeContext loaded = loadContext();
        synchronized (SculkClientRuntimeBootstrap.class) {
            if (context == null) {
                context = loaded;
                SculkClientDiagnostics.info(
                    "CLIENT_RUNTIME_ACTIVE",
                    "client-runtime",
                    loaded.minecraftVersion(),
                    "client",
                    "process",
                    "Client runtime bootstrap completed",
                    "sculkVersion",
                    loaded.sculkVersion(),
                    "patchSet",
                    loaded.patchSetId(),
                    "capabilities",
                    String.join(",", loaded.capabilities()),
                    "rendererApi",
                    loaded.renderCapabilities().rendererApi(),
                    "rendererBackend",
                    loaded.renderCapabilities().rendererBackend(),
                    "renderFeatures",
                    loaded.renderCapabilities().featureStates().toString()
                );
                return context;
            }
            if (!context.sameMetadata(loaded)) {
                throw new IllegalStateException("Conflicting Sculk client runtime metadata during duplicate bootstrap");
            }
            return context;
        }
    }

    public static SculkClientRuntimeContext context() {
        SculkClientRuntimeContext current = context;
        return current == null ? bootstrap() : current;
    }

    private static SculkClientRuntimeContext loadContext() {
        Properties properties = new Properties();
        try (InputStream input = SculkClientRuntimeBootstrap.class.getClassLoader().getResourceAsStream(METADATA_RESOURCE)) {
            if (input == null) {
                throw new IllegalStateException("Missing Sculk client runtime metadata resource: " + METADATA_RESOURCE);
            }
            properties.load(input);
        } catch (IOException exception) {
            throw new IllegalStateException("Failed to read Sculk client runtime metadata", exception);
        }
        List<String> runtimeCapabilities = capabilities(properties);
        return new SculkClientRuntimeContext(
            required(properties, "side"),
            required(properties, "minecraftVersion"),
            required(properties, "sculkVersion"),
            required(properties, "patchSetId"),
            Instant.now(),
            runtimeCapabilities,
            renderCapabilities(properties, runtimeCapabilities)
        );
    }

    private static SculkRenderCapabilitySet renderCapabilities(
        final Properties properties,
        final List<String> runtimeCapabilities
    ) {
        Map<String, String> metadata = new LinkedHashMap<>();
        for (String key : properties.stringPropertyNames()) {
            metadata.put(key, properties.getProperty(key));
        }
        try {
            return SculkRenderCapabilitySet.fromMetadata(
                metadata,
                new LinkedHashSet<>(runtimeCapabilities)
            );
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException("Invalid Sculk client render metadata", exception);
        }
    }

    private static List<String> capabilities(final Properties properties) {
        Set<String> values = new LinkedHashSet<>();
        for (String part : required(properties, "capabilities").split(",")) {
            String capability = part.trim();
            if (!capability.isEmpty() && !values.add(capability)) {
                throw new IllegalStateException(
                    "Duplicate Sculk client runtime capability: " + capability
                );
            }
        }
        if (!values.contains(SculkClientCapabilities.RUNTIME_BOOTSTRAP)
            || !values.contains(SculkClientCapabilities.PATCHER_VERIFIED)) {
            throw new IllegalStateException("Sculk client metadata is missing required bootstrap capabilities");
        }
        return List.copyOf(values);
    }

    private static String required(final Properties properties, final String key) {
        String value = properties.getProperty(key);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Missing Sculk client runtime metadata field: " + key);
        }
        return value;
    }
}
