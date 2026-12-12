package io.sculk.patcher.assets;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.io.WorkspacePathValidator;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Optional;

public final class ServerIconInstaller {
    private final WorkspacePathValidator pathValidator;
    private final BrandAssets brandAssets;
    private final PNGIconValidator iconValidator;

    public ServerIconInstaller(final WorkspacePathValidator pathValidator) {
        this(pathValidator, new BrandAssets(pathValidator), new PNGIconValidator());
    }

    ServerIconInstaller(
        final WorkspacePathValidator pathValidator,
        final BrandAssets brandAssets,
        final PNGIconValidator iconValidator
    ) {
        this.pathValidator = pathValidator;
        this.brandAssets = brandAssets;
        this.iconValidator = iconValidator;
    }

    public ServerIconInstallPlan plan(final Path workspace, final Path serverOutputDirectory) {
        return this.plan(workspace, serverOutputDirectory, "");
    }

    public ServerIconInstallPlan plan(final Path workspace, final Path serverOutputDirectory, final String sourceVersion) {
        Path safeOutputDirectory = this.pathValidator.resolveInside(workspace, serverOutputDirectory);
        Path targetIcon = this.pathValidator.resolveInside(safeOutputDirectory, Path.of("server-icon.png"));
        Optional<AssetResource> sourceIcon = this.brandAssets.minecraftServerIcon(workspace, sourceVersion);
        if (sourceIcon.isEmpty()) {
            return new ServerIconInstallPlan(Optional.empty(), targetIcon, Optional.empty(), false);
        }

        PNGIconInfo info = this.iconValidator.requireMinecraftServerIcon(sourceIcon.orElseThrow());
        return new ServerIconInstallPlan(sourceIcon, targetIcon, Optional.of(info), true);
    }

    public Optional<ServerIconInstallPlan> copyIfAvailable(final Path workspace, final Path serverOutputDirectory) {
        return this.copyIfAvailable(workspace, serverOutputDirectory, "");
    }

    public Optional<ServerIconInstallPlan> copyIfAvailable(final Path workspace, final Path serverOutputDirectory, final String sourceVersion) {
        ServerIconInstallPlan plan = this.plan(workspace, serverOutputDirectory, sourceVersion);
        if (!plan.copyPlanned()) {
            return Optional.empty();
        }

        try {
            Files.createDirectories(plan.targetIcon().getParent());
            Path temp = this.pathValidator.resolveInside(
                plan.targetIcon().getParent(),
                Path.of(plan.targetIcon().getFileName() + ".sculk.tmp")
            );
            Files.deleteIfExists(temp);
            Files.write(temp, plan.sourceIcon().orElseThrow().bytes());
            try {
                Files.move(temp, plan.targetIcon(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(temp, plan.targetIcon(), StandardCopyOption.REPLACE_EXISTING);
            }
            return Optional.of(plan);
        } catch (IOException exception) {
            throw new PatcherException("Failed to copy Sculk Minecraft server icon into generated server output", exception);
        }
    }
}
