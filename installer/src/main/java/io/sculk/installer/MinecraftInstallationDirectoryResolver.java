package io.sculk.installer;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;

public final class MinecraftInstallationDirectoryResolver {
    public Path resolve() {
        return this.resolve(
            System.getProperty("os.name", ""),
            System.getenv(),
            Path.of(System.getProperty("user.home"))
        );
    }

    Path resolve(
        final String operatingSystemName,
        final Map<String, String> environment,
        final Path userHome
    ) {
        String normalizedOS = operatingSystemName.toLowerCase(Locale.ROOT);
        if (normalizedOS.contains("win")) {
            String appData = environment.get("APPDATA");
            if (appData == null || appData.isBlank()) {
                throw new IllegalStateException(
                    "APPDATA is required to locate the Windows Minecraft installation"
                );
            }
            return Path.of(appData, ".minecraft").toAbsolutePath().normalize();
        }
        Path normalizedHome = userHome.toAbsolutePath().normalize();
        if (normalizedOS.contains("mac") || normalizedOS.contains("darwin")) {
            return normalizedHome
                .resolve("Library")
                .resolve("Application Support")
                .resolve("minecraft");
        }
        return normalizedHome.resolve(".minecraft");
    }
}
