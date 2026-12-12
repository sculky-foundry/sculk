package io.sculk.overlay.server;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

public final class SculkServerStartupBootstrap {
    private static final long BYTES_PER_MB = 1024L * 1024L;
    private static volatile MemorySettings memorySettings = MemorySettings.fromMaximumHeap(Runtime.getRuntime().maxMemory());

    private SculkServerStartupBootstrap() {
    }

    public static void run() {
        Path workDirectory = Path.of(System.getProperty("user.dir", "."));
        if (!normalizeEulaFile(workDirectory)) {
            throw new IllegalStateException("Sculk server EULA.md is set to EULA=FALSE.");
        }
        memorySettings = MemorySettings.fromMaximumHeap(Runtime.getRuntime().maxMemory());
        memorySettings.storeSystemProperties();
    }

    public static MemorySettings memorySettings() {
        return memorySettings;
    }

    static boolean normalizeEulaFile(final Path workDirectory) {
        Path sculkEula = workDirectory.resolve("EULA.md");
        try {
            String value = Files.exists(sculkEula)
                ? Files.readString(sculkEula, StandardCharsets.UTF_8).trim().toUpperCase(Locale.ROOT)
                : "EULA=FALSE";
            if (!"EULA=TRUE".equals(value) && !"EULA=FALSE".equals(value)) {
                throw new IllegalStateException(
                    "Sculk server EULA.md must contain exactly EULA=TRUE or EULA=FALSE."
                );
            }
            Files.writeString(sculkEula, value + "\n", StandardCharsets.UTF_8);
            return "EULA=TRUE".equals(value);
        } catch (IOException exception) {
            throw new IllegalStateException("Unable to normalise Sculk server EULA.md.", exception);
        }
    }

    public record MemorySettings(int maximumMemoryMb, int reservedMemoryMb, int workingMemoryMb) {
        private static MemorySettings fromMaximumHeap(long maximumHeapBytes) {
            int maximumMb = Math.max(1, (int) (maximumHeapBytes / BYTES_PER_MB));
            int reserveMb = clamp(roundDownToMemoryStep(maximumMb / 4), 256, 2048);
            int workingMb = Math.max(256, maximumMb - reserveMb);
            return new MemorySettings(maximumMb, reserveMb, workingMb);
        }

        private void storeSystemProperties() {
            System.setProperty("sculk.server.memory.maximumMb", Integer.toString(maximumMemoryMb));
            System.setProperty("sculk.server.memory.reservedMb", Integer.toString(reservedMemoryMb));
            System.setProperty("sculk.server.memory.workingMb", Integer.toString(workingMemoryMb));
        }

        private static int roundDownToMemoryStep(int value) {
            return Math.max(256, (value / 256) * 256);
        }

        private static int clamp(int value, int minimum, int maximum) {
            return Math.max(minimum, Math.min(maximum, value));
        }
    }
}
