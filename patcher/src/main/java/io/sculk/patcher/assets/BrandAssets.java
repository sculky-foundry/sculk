package io.sculk.patcher.assets;

import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.launcher.SculkLauncherVersionIDs;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

public final class BrandAssets {
    public static final Path MINECRAFT_SERVER_ICON = Path.of("icons", "minecraft", "server-icon.png");
    public static final Path PREVIEW_MINECRAFT_SERVER_ICON = Path.of("icons", "minecraft", "server-icon-preview.png");
    public static final Path LAUNCHER_ICON = Path.of("icons", "launcher", "sculk-launcher-icon.png");
    public static final Path PREVIEW_LAUNCHER_ICON = Path.of("icons", "launcher", "sculk-launcher-icon-preview.png");
    public static final Path WINDOWS_ICON_DIRECTORY = Path.of("icons", "windows");
    public static final Path WINDOWS_ICON = WINDOWS_ICON_DIRECTORY.resolve("sculk.ico");

    private final WorkspacePathValidator pathValidator;
    private final PNGIconValidator iconValidator;
    private final ICOIconValidator icoIconValidator;

    public BrandAssets(final WorkspacePathValidator pathValidator) {
        this(pathValidator, new PNGIconValidator(), new ICOIconValidator());
    }

    public BrandAssets(
        final WorkspacePathValidator pathValidator,
        final PNGIconValidator iconValidator,
        final ICOIconValidator icoIconValidator
    ) {
        this.pathValidator = pathValidator;
        this.iconValidator = iconValidator;
        this.icoIconValidator = icoIconValidator;
    }

    public Optional<AssetResource> minecraftServerIcon(final Path workspace) {
        return this.minecraftServerIcon(workspace, "");
    }

    public Optional<AssetResource> minecraftServerIcon(final Path workspace, final String sourceVersion) {
        Optional<AssetResource> icon = resource(workspace, minecraftServerIconPath(sourceVersion));
        icon.ifPresent(this.iconValidator::requireMinecraftServerIcon);
        return icon;
    }

    private static Path minecraftServerIconPath(final String sourceVersion) {
        return !sourceVersion.isEmpty() && SculkLauncherVersionIDs.previewSource(sourceVersion) ? PREVIEW_MINECRAFT_SERVER_ICON : MINECRAFT_SERVER_ICON;
    }

    public Optional<AssetResource> launcherIcon(final Path workspace) {
        return this.launcherIcon(workspace, "");
    }

    public Optional<AssetResource> launcherIcon(final Path workspace, final String sourceVersion) {
        return this.launcherIcon(workspace, launcherIconPath(sourceVersion));
    }

    public Optional<AssetResource> launcherIcon(final Path workspace, final String version, final String sourceVersion) {
        return this.launcherIcon(workspace, launcherIconPath(version, sourceVersion));
    }

    private Optional<AssetResource> launcherIcon(final Path workspace, final Path member) {
        Optional<AssetResource> icon = resource(workspace, member);
        icon.ifPresent(this.iconValidator::requireLauncherIcon);
        return icon;
    }

    private static Path launcherIconPath(final String sourceVersion) {
        return !sourceVersion.isEmpty() && SculkLauncherVersionIDs.previewSource(sourceVersion) ? PREVIEW_LAUNCHER_ICON : LAUNCHER_ICON;
    }

    private static Path launcherIconPath(final String version, final String sourceVersion) {
        return SculkLauncherVersionIDs.previewSource(sourceVersion) ? PREVIEW_LAUNCHER_ICON : LAUNCHER_ICON;
    }

    public Optional<AssetResource> windowsIcon(final Path workspace) {
        Optional<AssetResource> icon = resource(workspace, WINDOWS_ICON);
        icon.ifPresent(this.icoIconValidator::requireWindowsAppIcon);
        return icon;
    }

    private Optional<AssetResource> resource(final Path workspace, final Path member) {
        Path archive = this.pathValidator.revalidateForMutation(workspace, Path.of("assets.sculk"));
        if (!Files.exists(archive, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return Optional.empty();
        String name = member.toString().replace('\\', '/');
        return Optional.ofNullable(AssetsPackage.read(workspace).get(name))
            .map(bytes -> new AssetResource(archive, name, bytes));
    }
}
