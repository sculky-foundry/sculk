package io.sculk.patcher.server;

import java.nio.file.Path;
import java.util.Optional;

public record ServerInstallRequest(
    String minecraftVersion,
    String officialSourceVersion,
    Path workspace,
    Path sourceRuntimeJar,
    Path sourceBuildReport,
    String runtimeSHA256,
    Path serverDirectory,
    Optional<Path> javaHome,
    boolean acceptMinecraftEula,
    ServerLauncherPlatform platform
) {
    public ServerInstallRequest {
        if (minecraftVersion == null || minecraftVersion.isBlank()) {
            throw new IllegalArgumentException("Minecraft version is required");
        }
        if (officialSourceVersion == null || officialSourceVersion.isBlank()) {
            throw new IllegalArgumentException("Exact official source version is required");
        }
        workspace = workspace.toAbsolutePath().normalize();
        sourceRuntimeJar = sourceRuntimeJar.toAbsolutePath().normalize();
        sourceBuildReport = sourceBuildReport.toAbsolutePath().normalize();
        if (runtimeSHA256 == null || !runtimeSHA256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Runtime SHA-256 is invalid");
        }
        serverDirectory = serverDirectory.toAbsolutePath().normalize();
        javaHome = javaHome == null
            ? Optional.empty()
            : javaHome.map(path -> path.toAbsolutePath().normalize());
        if (platform == null) {
            throw new IllegalArgumentException("Server launcher platform is required");
        }
    }
}
