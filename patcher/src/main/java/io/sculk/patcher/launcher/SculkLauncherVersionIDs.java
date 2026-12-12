package io.sculk.patcher.launcher;

import io.sculk.patcher.release.MinecraftSourceChannel;

public final class SculkLauncherVersionIDs {
    private SculkLauncherVersionIDs() {
    }

    public static String displayVersion(final String minecraftVersion) {
        LauncherProfilePlanner.validateVersionId(minecraftVersion);
        return minecraftVersion
            .replaceFirst("-snapshot-\\d+$", "")
            .replaceFirst("-pre-release-\\d+$", "")
            .replaceFirst("-pre-\\d+$", "")
            .replaceFirst("-rc-\\d+$", "");
    }

    public static String versionId(final String minecraftVersion) {
        return "sculk-" + displayVersion(minecraftVersion);
    }

    public static String versionId(final String minecraftVersion, final String sourceVersion) {
        LauncherProfilePlanner.validateVersionId(minecraftVersion);
        LauncherProfilePlanner.validateVersionId(sourceVersion);
        String suffix = previewSource(sourceVersion) ? "-preview" : "";
        return "sculk-" + displayVersion(minecraftVersion) + suffix;
    }

    public static String legacyVersionId(final String minecraftVersion) {
        LauncherProfilePlanner.validateVersionId(minecraftVersion);
        return "sculk-" + minecraftVersion;
    }

    public static String profileName(final String minecraftVersion) {
        return "Sculk " + displayVersion(minecraftVersion);
    }

    public static String profileName(final String minecraftVersion, final String sourceVersion) {
        LauncherProfilePlanner.validateVersionId(minecraftVersion);
        LauncherProfilePlanner.validateVersionId(sourceVersion);
        String suffix = previewSource(sourceVersion) ? " Preview" : "";
        return "Sculk " + displayVersion(minecraftVersion) + suffix;
    }

    public static String legacyProfileName(final String minecraftVersion) {
        LauncherProfilePlanner.validateVersionId(minecraftVersion);
        return "Sculk " + minecraftVersion;
    }

    public static boolean previewSource(final String sourceVersion) {
        LauncherProfilePlanner.validateVersionId(sourceVersion);
        return MinecraftSourceChannel.fromVersionId(sourceVersion) == MinecraftSourceChannel.PREVIEW;
    }

    public static String launcherVersionType(final String sourceVersion) {
        return previewSource(sourceVersion) ? "snapshot" : "release";
    }
}
