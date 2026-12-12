package io.sculk.patcher.install;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.manifest.SupportedVersion;
import io.sculk.patcher.manifest.SupportedVersions;
import io.sculk.patcher.mojang.DownloadDescriptor;
import io.sculk.patcher.mojang.MojangVersionMetadata;
import io.sculk.patcher.mojang.VersionMetadataResolver;
import io.sculk.patcher.release.MinecraftSourceChannel;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.EnumMap;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Set;

public final class InstallPlanner {
    private final SupportedVersions supportedVersions;
    private final VersionMetadataResolver metadataResolver;
    private final WorkspacePathValidator pathValidator;

    public InstallPlanner(
        final SupportedVersions supportedVersions,
        final VersionMetadataResolver metadataResolver,
        final WorkspacePathValidator pathValidator
    ) {
        this.supportedVersions = supportedVersions;
        this.metadataResolver = metadataResolver;
        this.pathValidator = pathValidator;
    }

    public InstallPlan plan(final InstallRequest request) {
        try {
            List<RuntimeTarget> orderedTargets = request.targets().stream()
                .sorted(Comparator.comparing(RuntimeTarget::id))
                .toList();
            if (orderedTargets.isEmpty()) {
                throw new PatcherException("At least one runtime target is required");
            }
            Map<RuntimeTarget, SupportedVersion> supportedByTarget = new EnumMap<>(RuntimeTarget.class);
            Map<RuntimeTarget, String> sourceByTarget = new LinkedHashMap<>();
            for (RuntimeTarget target : orderedTargets) {
                SupportedVersion supported = this.supportedVersions.requireSupported(
                    request.version(),
                    target,
                    request.experimentalMode()
                );
                supportedByTarget.put(target, supported);
                sourceByTarget.put(target, supported.sourceVersionFor(request.version()));
            }
            Set<String> sourceVersions = Set.copyOf(sourceByTarget.values());
            if (sourceVersions.size() != 1) {
                throw new PatcherException(
                    "Requested Sculk targets resolve to different official Minecraft sources: "
                        + sourceByTarget
                );
            }
            String sourceVersion = sourceVersions.iterator().next();
            MojangVersionMetadata metadata = this.metadataResolver.resolve(sourceVersion, request.experimentalMode());
            MinecraftSourceChannel.requireMetadataAgreement(sourceVersion, metadata.type());
            List<InstallPlan.Step> steps = new ArrayList<>();
            for (RuntimeTarget target : orderedTargets) {
                if (!request.experimentalMode() && !"release".equals(metadata.type())) {
                    throw new PatcherException("Minecraft " + sourceVersion + " is not an official release. Use --experimental to continue.");
                }

                DownloadDescriptor download = metadata.requireDownload(target.mojangSide());
                steps.add(new InstallPlan.Step(
                    target,
                    target.mojangSide(),
                    download,
                    supportedByTarget.get(target).compositionFor(target)
                ));
            }

            return new InstallPlan(
                request.version(),
                sourceVersion,
                request.experimentalMode(),
                request.mode(),
                steps
            );
        } catch (IOException exception) {
            throw new PatcherException("Failed to resolve Minecraft metadata for " + request.version(), exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new PatcherException("Interrupted while resolving Minecraft metadata for " + request.version(), exception);
        }
    }
}
