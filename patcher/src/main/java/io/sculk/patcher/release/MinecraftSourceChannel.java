package io.sculk.patcher.release;

import io.sculk.patcher.PatcherException;
import java.util.Locale;
import java.util.regex.Pattern;

public enum MinecraftSourceChannel {
    RELEASE("client-icons", "client-brand", "textures/gui/title/sculk.png", 0x081820, 0x20F8FF),
    PREVIEW("client-icons-preview", "client-brand-preview", "textures/gui/title/sculk-preview.png", 0xF7E7DF, 0xDF0700);

    private static final Pattern RELEASE_ID = Pattern.compile("^\\d+\\.\\d+(?:\\.\\d+)?$");
    private static final Pattern PREVIEW_ID = Pattern.compile(
        "^\\d+\\.\\d+(?:\\.\\d+)?-(?:snapshot-\\d+|pre-release-\\d+|pre-\\d+|rc-\\d+)$"
    );

    private final String clientIconSourceDirectory;
    private final String clientBrandSourceDirectory;
    private final String clientBrandTexturePath;
    private final int clientBrandBackgroundRgb;
    private final int clientBrandProgressRgb;

    MinecraftSourceChannel(
        final String clientIconSourceDirectory,
        final String clientBrandSourceDirectory,
        final String clientBrandTexturePath,
        final int clientBrandBackgroundRgb,
        final int clientBrandProgressRgb
    ) {
        this.clientIconSourceDirectory = clientIconSourceDirectory;
        this.clientBrandSourceDirectory = clientBrandSourceDirectory;
        this.clientBrandTexturePath = clientBrandTexturePath;
        this.clientBrandBackgroundRgb = clientBrandBackgroundRgb;
        this.clientBrandProgressRgb = clientBrandProgressRgb;
    }

    public String clientIconAssetDirectory() {
        return this == PREVIEW ? "icons/minecraft-client-preview" : "icons/minecraft-client";
    }

    public String clientIconSourceDirectory() {
        return this.clientIconSourceDirectory;
    }

    public String clientBrandSourceDirectory() {
        return this.clientBrandSourceDirectory;
    }

    public String clientBrandTexturePath() {
        return this.clientBrandTexturePath;
    }

    public int clientBrandBackgroundRgb() {
        return this.clientBrandBackgroundRgb;
    }

    public int clientBrandProgressRgb() {
        return this.clientBrandProgressRgb;
    }

    public boolean release() {
        return this == RELEASE;
    }

    public String displayVersion(final String minecraftVersion) {
        if (minecraftVersion == null || minecraftVersion.isBlank()) {
            throw new PatcherException("Minecraft target version must not be blank");
        }
        return minecraftVersion + (this == PREVIEW ? " Preview" : "");
    }

    public static MinecraftSourceChannel fromVersionId(final String sourceVersion) {
        if (sourceVersion == null || sourceVersion.isBlank()) {
            throw new PatcherException("Official Minecraft source version must not be blank");
        }

        String normalized = sourceVersion.toLowerCase(Locale.ROOT);
        if (RELEASE_ID.matcher(normalized).matches()) {
            return RELEASE;
        }
        if (PREVIEW_ID.matcher(normalized).matches()) {
            return PREVIEW;
        }

        throw new PatcherException(
            "Cannot classify official Minecraft source version as release or preview: " + sourceVersion
        );
    }

    public static MinecraftSourceChannel requireMetadataAgreement(
        final String sourceVersion,
        final String mojangType
    ) {
        MinecraftSourceChannel channel = fromVersionId(sourceVersion);
        MinecraftSourceChannel metadataChannel = switch (mojangType) {
            case "release" -> RELEASE;
            case "snapshot" -> PREVIEW;
            default -> throw new PatcherException(
                "Unsupported Mojang source type for " + sourceVersion + ": " + mojangType
            );
        };
        if (channel != metadataChannel) {
            throw new PatcherException(
                "Official Minecraft source channel mismatch for " + sourceVersion
                    + ": version id is " + channel.name().toLowerCase(Locale.ROOT)
                    + " but Mojang metadata is " + mojangType
            );
        }
        return channel;
    }
}
