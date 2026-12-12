package io.sculk.patcher.server;

import io.sculk.patcher.PatcherException;
import java.util.Locale;

public enum ServerLauncherPlatform {
    WINDOWS("run-sculk.ps1"),
    UNIX("run-sculk.sh");

    private final String scriptName;

    ServerLauncherPlatform(final String scriptName) {
        this.scriptName = scriptName;
    }

    public String scriptName() {
        return this.scriptName;
    }

    public static ServerLauncherPlatform current() {
        String operatingSystem = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (operatingSystem.contains("windows")) {
            return WINDOWS;
        }
        if (operatingSystem.contains("linux") || operatingSystem.contains("mac")
            || operatingSystem.contains("darwin")) {
            return UNIX;
        }
        throw new PatcherException("Unsupported server launcher platform: " + operatingSystem);
    }
}
