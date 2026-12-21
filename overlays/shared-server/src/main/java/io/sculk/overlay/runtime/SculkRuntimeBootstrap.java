package io.sculk.overlay.runtime;

import io.sculk.overlay.logicalserver.runtime.SculkLogicalServerParallelRuntimeManager;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;

public final class SculkRuntimeBootstrap {
    private static final String METADATA_RESOURCE = "META-INF/sculk/runtime.properties";
    private static final Set<String> REQUIRED_CAPABILITIES = Set.of(
        "runtime.bootstrap",
        "patcher.verified",
        "server.lifecycle",
        "server.startup.memory",
        "logical-server.parallel-runtime",
        "logical-server.distance-64-foundation"
    );
    private static final SculkLogicalServerParallelRuntimeManager PARALLEL_RUNTIME =
        new SculkLogicalServerParallelRuntimeManager("dedicated-logical-server", "server");
    private static volatile SculkRuntimeContext context;

    private SculkRuntimeBootstrap() {
    }

    public static SculkRuntimeContext bootstrap() {
        SculkRuntimeContext loaded = loadContext();
        synchronized (SculkRuntimeBootstrap.class) {
            if (context == null) {
                context = loaded;
                io.sculk.overlay.logicalserver.runtime.SculkLogicalServerDiagnostics.info(
                    "SERVER_RUNTIME_ACTIVE",
                    "dedicated-logical-server",
                    loaded.minecraftVersion(),
                    "server",
                    "process",
                    "Dedicated server runtime bootstrap completed",
                    "sculkVersion",
                    loaded.sculkVersion(),
                    "patchSet",
                    loaded.patchSetId(),
                    "capabilities",
                    String.join(",", loaded.capabilities())
                );
                return context;
            }
            if (!context.sameMetadata(loaded)) {
                throw new IllegalStateException("Conflicting Sculk server runtime metadata during duplicate bootstrap");
            }
            return context;
        }
    }

    public static SculkRuntimeContext context() {
        SculkRuntimeContext current = context;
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

    private static SculkRuntimeContext loadContext() {
        try (InputStream input = SculkRuntimeBootstrap.class.getClassLoader().getResourceAsStream(METADATA_RESOURCE)) {
            if (input == null) {
                throw new IllegalStateException("Missing Sculk server runtime metadata: " + METADATA_RESOURCE);
            }
            Properties properties = new Properties();
            properties.load(input);
            return new SculkRuntimeContext(
                required(properties, "side"),
                required(properties, "minecraftVersion"),
                required(properties, "sculkVersion"),
                required(properties, "patchSetId"),
                Instant.now(),
                capabilities(properties)
            );
        } catch (IOException exception) {
            throw new IllegalStateException("Failed to load Sculk server runtime metadata", exception);
        }
    }

    static List<String> capabilities(final Properties properties) {
        Set<String> capabilities = new LinkedHashSet<>();
        for (String part : required(properties, "capabilities").split(",")) {
            String capability = part.trim();
            if (!capability.isEmpty()) {
                capabilities.add(capability);
            }
        }
        if (!capabilities.equals(REQUIRED_CAPABILITIES)) {
            throw new IllegalStateException("Incomplete Sculk server capability set: " + capabilities);
        }
        return List.copyOf(capabilities);
    }

    private static String required(final Properties properties, final String key) {
        String value = properties.getProperty(key);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Missing Sculk server runtime metadata field: " + key);
        }
        return value;
    }
}
