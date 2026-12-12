package io.sculk.patcher.capability;

import io.sculk.patcher.adapter.ExactMinecraftAdapterCatalog;
import io.sculk.patcher.adapter.MinecraftCompatibilityMatrixWriter;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.manifest.SupportedVersions;
import io.sculk.patcher.manifest.SupportedVersionsLoader;
import java.nio.file.Path;

public final class TargetParityMain {
    private TargetParityMain() {
    }

    public static void main(final String[] args) {
        Path workspace = args.length == 0
            ? Path.of("").toAbsolutePath().normalize()
            : Path.of(args[0]).toAbsolutePath().normalize();
        WorkspacePathValidator paths = new WorkspacePathValidator();
        SupportedVersions versions = new SupportedVersionsLoader().load(
            paths.resolveInside(workspace, Path.of("manifests", "supported-versions.json"))
        );
        TargetCapabilityCatalog capabilities = new TargetCapabilityCatalogLoader().load(
            paths.resolveInside(workspace, Path.of("manifests", "target-capabilities.json"))
        );
        ExactMinecraftAdapterCatalog adapters = ExactMinecraftAdapterCatalog.load(workspace, versions, paths);
        Path matrixPath = args.length < 2
            ? paths.resolveInside(workspace, Path.of("build", "reports", "sculk", "minecraft-compatibility-matrix.json"))
            : paths.resolveInside(workspace, Path.of(args[1]).toAbsolutePath().normalize());
        new MinecraftCompatibilityMatrixWriter().write(matrixPath, versions, adapters);
        TargetParityResult result = new TargetParityVerifier(paths).verify(
            workspace,
            versions,
            capabilities,
            adapters,
            matrixPath
        );
        System.out.print(result.describe());
    }
}
