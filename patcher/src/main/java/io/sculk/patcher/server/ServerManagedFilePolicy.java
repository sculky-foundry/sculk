package io.sculk.patcher.server;

import io.sculk.patcher.PatcherException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

public final class ServerManagedFilePolicy {
    public static final String INSTALL_MANIFEST = ".sculk/install.json";
    public static final String EULA_FILE = "EULA.md";
    public static final String SERVER_PROPERTIES = "server.properties";
    public static final String SERVER_ICON = "server-icon.png";
    public static final String CHECKSUMS = "SHA256SUMS";

    private static final Set<String> USER_DATA_NAMES = Set.of(
        EULA_FILE,
        "world",
        SERVER_PROPERTIES,
        "ops.json",
        "whitelist.json",
        "banned-ips.json",
        "banned-players.json",
        "logs",
        "backups"
    );

    public List<String> managedFiles(
        final String minecraftVersion,
        final ServerLauncherPlatform platform
    ) {
        return List.of(
            runtimeJarName(minecraftVersion),
            platform.scriptName(),
            SERVER_ICON,
            buildReportName(minecraftVersion),
            CHECKSUMS
        );
    }

    public Set<String> userDataNames() {
        return USER_DATA_NAMES;
    }

    public void requireSafeRelativePath(final String relativePath) {
        if (relativePath == null || relativePath.isBlank() || relativePath.indexOf('\\') >= 0) {
            throw new PatcherException("Invalid managed server path: " + relativePath);
        }
        Path parsed = Path.of(relativePath).normalize();
        if (parsed.isAbsolute() || parsed.startsWith("..")
            || !relativePath.equals(parsed.toString().replace('\\', '/'))) {
            throw new PatcherException("Managed server path escapes the instance: " + relativePath);
        }
    }

    public static String runtimeJarName(final String minecraftVersion) {
        return "sculk-" + minecraftVersion + "-server.jar";
    }

    public static String buildReportName(final String minecraftVersion) {
        return "sculk-" + minecraftVersion + "-server.build-report.txt";
    }

    public static String legacyLauncherName(final String minecraftVersion) {
        return "sculk-" + minecraftVersion + "-server.ps1";
    }
}
