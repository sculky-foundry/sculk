package io.sculk.patcher.patch;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeComponent;
import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.artifact.OfficialArtifactSession;
import io.sculk.patcher.io.SHA1Verifier;
import io.sculk.patcher.io.SHA256Hasher;
import io.sculk.patcher.io.DirectoryTreeSHA256Hasher;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.manifest.SupportedVersion;
import io.sculk.patcher.manifest.SupportedVersions;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

public final class PatchDryRunExecutor {
    private final SupportedVersions supportedVersions;
    private final PatchSetManifestLoader manifestLoader;
    private final SHA1Verifier sha1Verifier;
    private final WorkspacePathValidator pathValidator;
    private final OfficialArtifactSession artifactSession;

    public PatchDryRunExecutor(
        final SupportedVersions supportedVersions,
        final PatchSetManifestLoader manifestLoader,
        final SHA1Verifier sha1Verifier,
        final WorkspacePathValidator pathValidator
    ) {
        this(supportedVersions, manifestLoader, sha1Verifier, pathValidator, null);
    }

    public PatchDryRunExecutor(
        final SupportedVersions supportedVersions,
        final PatchSetManifestLoader manifestLoader,
        final SHA1Verifier sha1Verifier,
        final WorkspacePathValidator pathValidator,
        final OfficialArtifactSession artifactSession
    ) {
        this.supportedVersions = supportedVersions;
        this.manifestLoader = manifestLoader;
        this.sha1Verifier = sha1Verifier;
        this.pathValidator = pathValidator;
        this.artifactSession = artifactSession;
    }

    public PatchDryRunResult plan(final PatchDryRunRequest request) {
        List<PatchDryRunResult.SidePlan> sidePlans = new ArrayList<>();
        for (RuntimeTarget target : request.targets().stream().sorted(Comparator.comparing(RuntimeTarget::id)).toList()) {
            SupportedVersion supported = this.supportedVersions.requireSupported(
                request.version(),
                target,
                request.experimentalMode()
            );
            for (SupportedVersion.ComponentPatchSet componentPatchSet : supported.compositionFor(target)) {
                sidePlans.add(this.planComponent(request, supported, target, componentPatchSet));
            }
        }

        return new PatchDryRunResult(request.version(), sidePlans);
    }

    private PatchDryRunResult.SidePlan planComponent(
        final PatchDryRunRequest request,
        final SupportedVersion supported,
        final RuntimeTarget target,
        final SupportedVersion.ComponentPatchSet componentPatchSet
    ) {
        RuntimeComponent component = componentPatchSet.component();
        String sourceVersion = supported.sourceVersionFor(request.version());
        Path patchSetDirectory = this.pathValidator.resolveInside(request.workspace(), componentPatchSet.patchSet());
        PatchSetManifest manifest = this.manifestLoader.load(request.workspace(), patchSetDirectory);
        io.sculk.patcher.adapter.ExactMinecraftAdapter exactAdapter = manifest.exactAdapter()
            .orElseThrow(() -> new PatcherException(
                "Patch planning requires a verified exact Minecraft adapter: " + patchSetDirectory
            ));

        if (!request.version().equals(manifest.minecraftVersion())) {
            throw new PatcherException("Patch-set Minecraft version mismatch for " + target.id() + ": expected "
                + request.version() + ", manifest contains " + manifest.minecraftVersion());
        }

        if (manifest.target() != target) {
            throw new PatcherException("Patch-set target mismatch for " + request.version() + ": expected "
                + target.id() + ", manifest contains " + manifest.target().id());
        }
        if (manifest.component() != component) {
            throw new PatcherException("Patch-set component mismatch for " + request.version() + ": expected "
                + component.id() + ", manifest contains " + manifest.component().id());
        }
        if (!sourceVersion.equals(exactAdapter.identity().officialSourceVersion())
            || exactAdapter.identity().target() != target
            || exactAdapter.identity().component() != component
            || exactAdapter.identity().side() != target.mojangSide()) {
            throw new PatcherException(
                "Exact Minecraft adapter identity mismatch for patch plan: expected "
                    + request.version() + "|" + sourceVersion + "|" + target.id() + "|"
                    + component.id() + "|" + target.mojangSide().id() + ", found "
                    + exactAdapter.identity().canonicalKey()
            );
        }

        if (this.artifactSession == null) {
            throw new PatcherException("Patch dry run requires an active official-artefact session");
        }
        String expectedSha1 = manifest.expectedOfficialJarSha1().toLowerCase(Locale.ROOT);
        Path officialJar = this.artifactSession.requireAcquired(
            sourceVersion,
            target.mojangSide(),
            expectedSha1,
            manifest.expectedOfficialJarSize()
        );
        String actualSha1 = this.sha1Verifier.sha1(officialJar);
        if (!actualSha1.equals(expectedSha1)) {
            throw new PatcherException("Leased official jar SHA-1 does not match patch manifest for "
                + request.version() + " " + target.id() + ": expected " + expectedSha1 + ", got " + actualSha1);
        }

        try {
            long actualSize = Files.size(officialJar);
            if (actualSize != manifest.expectedOfficialJarSize()) {
                throw new PatcherException("Leased official jar size does not match patch manifest for "
                    + request.version() + " " + target.id() + ": expected " + manifest.expectedOfficialJarSize()
                    + ", got " + actualSize);
            }
        } catch (IOException exception) {
            throw new PatcherException("Failed to read leased official jar size: " + officialJar, exception);
        }

        return new PatchDryRunResult.SidePlan(
            target,
            component,
            target.mojangSide(),
            sourceVersion,
            officialJar,
            actualSha1,
            new SHA256Hasher().sha256(officialJar),
            patchSetDirectory,
            manifest.patchSetId(),
            new DirectoryTreeSHA256Hasher().sha256(
                this.pathValidator.resolveInside(request.workspace(), Path.of("patches"))
            ),
            this.overlaySourceSHA256(request.workspace()),
            manifest.expectedOfficialJarSize(),
            manifest.steps(),
            java.util.Optional.of(exactAdapter.identity()),
            java.util.Optional.of(exactAdapter.fingerprintSha256())
        );
    }

    private String overlaySourceSHA256(final Path workspace) {
        Path overlays = this.pathValidator.resolveInside(workspace, Path.of("overlays"));
        return new DirectoryTreeSHA256Hasher().sha256(overlays);
    }
}
