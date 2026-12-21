package io.sculk.overlay.integrated.runtime;

import io.sculk.overlay.logicalserver.runtime.SculkLogicalServerParallelRuntimeManager;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;

public final class SculkIntegratedServerRuntimeBootstrap {
    private static final String METADATA_RESOURCE = "META-INF/sculk/integrated-logical-server-runtime.properties";
    private static final String TARGET = "client";
    private static final String COMPONENT = "integrated-logical-server";
    private static final Set<String> ALLOWED_CAPABILITIES = Set.of(
        "runtime.bootstrap",
        "patcher.verified",
        "client.integrated-logical-server.lifecycle",
        "logical-server.parallel-runtime",
        "logical-server.distance-64-foundation"
    );
    private static final SculkLogicalServerParallelRuntimeManager PARALLEL_RUNTIME =
        new SculkLogicalServerParallelRuntimeManager(COMPONENT, TARGET);
    private static volatile SculkIntegratedServerRuntimeContext context;

    private SculkIntegratedServerRuntimeBootstrap() {
    }

    public static SculkIntegratedServerRuntimeContext bootstrap() {
        SculkIntegratedServerRuntimeContext loaded = loadContext();
        synchronized (SculkIntegratedServerRuntimeBootstrap.class) {
            if (context == null) {
                context = loaded;
                io.sculk.overlay.logicalserver.runtime.SculkLogicalServerDiagnostics.info(
                    "INTEGRATED_SERVER_RUNTIME_ACTIVE",
                    COMPONENT,
                    loaded.minecraftVersion(),
                    TARGET,
                    "process",
                    "Integrated logical-server runtime bootstrap completed",
                    "patchSet",
                    loaded.patchSetId()
                );
                return context;
            }
            if (!context.sameMetadata(loaded)) {
                throw new IllegalStateException("Conflicting Sculk integrated logical-server metadata during duplicate bootstrap");
            }
            return context;
        }
    }

    public static SculkIntegratedServerRuntimeContext context() {
        SculkIntegratedServerRuntimeContext current = context;
        return current == null ? bootstrap() : current;
    }

    public static void startParallelRuntime() {
        PARALLEL_RUNTIME.startSession(bootstrap().minecraftVersion());
    }

    public static void drainParallelRuntime() {
        PARALLEL_RUNTIME.drainOwnerThreadCommits();
    }

    public static void finishServerTick() {
        PARALLEL_RUNTIME.finishTick(false);
    }

    public static void pauseServerTick() {
        PARALLEL_RUNTIME.finishTick(true);
    }

    public static void stopParallelRuntime() {
        PARALLEL_RUNTIME.stopSession();
    }

    private static SculkIntegratedServerRuntimeContext loadContext() {
        try (InputStream input = SculkIntegratedServerRuntimeBootstrap.class.getClassLoader().getResourceAsStream(METADATA_RESOURCE)) {
            if (input == null) {
                throw new IllegalStateException("Missing Sculk integrated logical-server metadata: " + METADATA_RESOURCE);
            }
            Properties properties = new Properties();
            properties.load(input);
            String target = required(properties, "target");
            String component = required(properties, "component");
            if (!TARGET.equals(target) || !COMPONENT.equals(component)) {
                throw new IllegalStateException("Invalid Sculk integrated logical-server target composition");
            }
            return new SculkIntegratedServerRuntimeContext(
                target,
                component,
                required(properties, "minecraftVersion"),
                required(properties, "sculkVersion"),
                required(properties, "patchSetId"),
                Instant.now(),
                capabilities(properties)
            );
        } catch (IOException exception) {
            throw new IllegalStateException("Failed to load Sculk integrated logical-server metadata", exception);
        }
    }

    static List<String> capabilities(final Properties properties) {
        Set<String> capabilities = new LinkedHashSet<>();
        for (String part : required(properties, "capabilities").split(",")) {
            String capability = part.trim();
            if (!capability.isEmpty()) {
                if (!ALLOWED_CAPABILITIES.contains(capability)) {
                    throw new IllegalStateException("Unsupported Sculk integrated logical-server capability: " + capability);
                }
                capabilities.add(capability);
            }
        }
        if (!capabilities.equals(ALLOWED_CAPABILITIES)) {
            throw new IllegalStateException("Incomplete Sculk integrated logical-server capability set");
        }
        return List.copyOf(capabilities);
    }

    private static String required(final Properties properties, final String key) {
        String value = properties.getProperty(key);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Missing Sculk integrated logical-server metadata field: " + key);
        }
        return value;
    }
}
