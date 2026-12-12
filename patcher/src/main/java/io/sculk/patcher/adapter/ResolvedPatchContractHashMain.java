package io.sculk.patcher.adapter;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.manifest.SupportedVersion;
import io.sculk.patcher.manifest.SupportedVersions;
import io.sculk.patcher.manifest.SupportedVersionsLoader;
import java.nio.file.Path;

public final class ResolvedPatchContractHashMain {
    private ResolvedPatchContractHashMain() {
    }

    public static void main(final String[] args) {
        Path workspace = args.length == 0
            ? Path.of("").toAbsolutePath().normalize()
            : Path.of(args[0]).toAbsolutePath().normalize();
        WorkspacePathValidator paths = new WorkspacePathValidator();
        SupportedVersions versions = new SupportedVersionsLoader().load(
            paths.resolveInside(workspace, Path.of("manifests", "supported-versions.json"))
        );
        ExactMinecraftAdapterLoader loader = new ExactMinecraftAdapterLoader(paths);
        for (SupportedVersion version : versions.versions()) {
            for (RuntimeTarget target : RuntimeTarget.values()) {
                for (SupportedVersion.ComponentPatchSet patchSet : version.compositionFor(target)) {
                    String hash = loader.computeResolvedContractSha256(workspace, patchSet.patchSet());
                    System.out.println(
                        version.id() + "|" + version.sourceVersionFor(version.id()) + "|" + target.id()
                            + "|" + patchSet.component().id() + "|" + target.mojangSide().id() + "=" + hash
                    );
                }
            }
        }
    }
}
