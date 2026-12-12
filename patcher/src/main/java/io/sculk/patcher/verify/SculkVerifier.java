package io.sculk.patcher.verify;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.artifact.OfficialArtifactSession;
import io.sculk.patcher.assets.BrandAssets;
import io.sculk.patcher.io.SHA1Verifier;
import io.sculk.patcher.io.SHA256Hasher;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.launcher.ClientManagedInstallationClassifier;
import io.sculk.patcher.manifest.SupportedVersion;
import io.sculk.patcher.manifest.SupportedVersions;
import io.sculk.patcher.patch.PatchSetHeader;
import io.sculk.patcher.patch.PatchSetManifestLoader;
import io.sculk.patcher.validation.CanonicalSourceIdentityService;
import io.sculk.patcher.validation.RuntimeBuildEvidenceLoader;
import io.sculk.patcher.validation.RuntimeBuildEvidenceLoader.RuntimeBuildEvidence;
import io.sculk.patcher.validation.SourceTreeIdentity;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

public final class SculkVerifier {
    private final SupportedVersions supportedVersions;
    private final ValidationStatusCatalog validationStatus;
    private final PatchSetManifestLoader patchSetManifestLoader;
    private final SHA1Verifier sha1Verifier;
    private final SHA256Hasher sha256Hasher;
    private final WorkspacePathValidator pathValidator;
    private final BrandAssets brandAssets;
    private final OfficialArtifactSession artifactSession;

    public SculkVerifier(
        final SupportedVersions supportedVersions,
        final ValidationStatusCatalog validationStatus,
        final PatchSetManifestLoader patchSetManifestLoader,
        final SHA1Verifier sha1Verifier,
        final SHA256Hasher sha256Hasher,
        final WorkspacePathValidator pathValidator
    ) {
        this(supportedVersions, validationStatus, patchSetManifestLoader, sha1Verifier, sha256Hasher, pathValidator, null);
    }

    public SculkVerifier(
        final SupportedVersions supportedVersions,
        final ValidationStatusCatalog validationStatus,
        final PatchSetManifestLoader patchSetManifestLoader,
        final SHA1Verifier sha1Verifier,
        final SHA256Hasher sha256Hasher,
        final WorkspacePathValidator pathValidator,
        final OfficialArtifactSession artifactSession
    ) {
        this.supportedVersions = supportedVersions;
        this.validationStatus = validationStatus;
        this.patchSetManifestLoader = patchSetManifestLoader;
        this.sha1Verifier = sha1Verifier;
        this.sha256Hasher = sha256Hasher;
        this.pathValidator = pathValidator;
        this.brandAssets = new BrandAssets(pathValidator);
        this.artifactSession = artifactSession;
    }

    public SculkVerifyResult verify(final SculkVerifyRequest request) {
        List<String> versions = request.version().map(List::of).orElseGet(this.validationStatus::versions);
        Set<RuntimeTarget> targets = request.targets().isEmpty()
            ? EnumSet.allOf(RuntimeTarget.class)
            : request.targets();
        List<SculkVerifyResult.TargetResult> results = new ArrayList<>();
        for (String version : versions) {
            for (RuntimeTarget target : targets.stream().sorted(Comparator.comparing(RuntimeTarget::id)).toList()) {
                results.add(this.verifyTarget(request, version, target));
            }
        }
        return new SculkVerifyResult(results);
    }

    private SculkVerifyResult.TargetResult verifyTarget(
        final SculkVerifyRequest request,
        final String version,
        final RuntimeTarget target
    ) {
        List<VerificationFinding> findings = new ArrayList<>();
        SupportedVersion supported;
        try {
            supported = this.supportedVersions.requireSupported(version, target, request.experimentalMode());
            this.validationStatus.require(version, target);
            findings.add(pass("supported-version", "exact target is declared", version + "/" + target.id(), "present"));
        } catch (RuntimeException exception) {
            findings.add(fail("supported-version", "target is not declared", version + "/" + target.id(), exception.getMessage()));
            return new SculkVerifyResult.TargetResult(version, target, findings);
        }

        List<PatchSetHeader> headers = new ArrayList<>();
        for (SupportedVersion.ComponentPatchSet component : supported.compositionFor(target)) {
            PatchSetHeader header = this.patchSetManifestLoader.loadHeader(
                request.workspace(),
                this.pathValidator.resolveInside(request.workspace(), component.patchSet())
            );
            headers.add(header);
            if (!version.equals(header.minecraftVersion()) || target != header.target() || component.component() != header.component()) {
                findings.add(fail("patch-composition", "patch header differs from composition", component.component().id(), header.toString()));
            } else {
                findings.add(pass("patch-composition", "component patch header matches", component.component().id(), header.patchSetId()));
            }
        }
        this.verifyOfficialArtifact(supported, target, headers, findings);

        if (target == RuntimeTarget.CLIENT) {
            ClientManagedInstallationClassifier.Result ownership =
                new ClientManagedInstallationClassifier(this.pathValidator).classify(
                request.minecraftDirectory(),
                version,
                supported.sourceVersionFor(version),
                Optional.empty()
            );
            this.verifyClientOwnership(ownership, findings);
            if (ownership.status() == ClientManagedInstallationClassifier.Status.STRONGLY_MANAGED) {
                findings.addAll(new InstalledClientRuntimeVerifier(
                    this.pathValidator,
                    this.sha256Hasher
                ).verify(
                    request.workspace(),
                    request.minecraftDirectory(),
                    version,
                    supported.sourceVersionFor(version),
                    supported.compositionFor(target)
                ));
            }
        } else {
            this.verifyGeneratedRuntime(request.workspace(), version, target, findings);
            this.verifyServerIcon(request.workspace(), version, request.strict(), findings);
            findings.addAll(new InstalledServerRuntimeVerifier(this.sha256Hasher).verify(
                request.serverDirectory(),
                version
            ));
        }
        return new SculkVerifyResult.TargetResult(version, target, findings);
    }

    private void verifyOfficialArtifact(
        final SupportedVersion supported,
        final RuntimeTarget target,
        final List<PatchSetHeader> headers,
        final List<VerificationFinding> findings
    ) {
        if (headers.isEmpty()) {
            findings.add(fail("official-artifact", "composition has no patch headers", "one or more", "none"));
            return;
        }
        PatchSetHeader first = headers.getFirst();
        boolean consistent = headers.stream().allMatch(header ->
            first.expectedOfficialJarSha1().equals(header.expectedOfficialJarSha1())
                && first.expectedOfficialJarSize() == header.expectedOfficialJarSize()
                && first.officialSourceVersion().equals(header.officialSourceVersion())
        );
        if (!consistent) {
            findings.add(fail("official-artifact", "component descriptors disagree", "one official jar", "conflicting descriptors"));
            return;
        }
        if (this.artifactSession == null) {
            findings.add(warn("official-artifact", "no active artefact lease was supplied", "verified ephemeral lease", "not checked"));
            return;
        }
        Path jar = this.artifactSession.requireAcquired(
            supported.sourceVersionFor(first.minecraftVersion()),
            target.mojangSide(),
            first.expectedOfficialJarSha1(),
            first.expectedOfficialJarSize()
        );
        this.sha1Verifier.verify(jar, first.expectedOfficialJarSha1(), first.expectedOfficialJarSize());
        findings.add(pass("official-artifact", "ephemeral official input verified", first.expectedOfficialJarSha1(), "verified"));
    }

    private void verifyGeneratedRuntime(
        final Path workspace,
        final String version,
        final RuntimeTarget target,
        final List<VerificationFinding> findings
    ) {
        Path jar = this.runtimeJar(workspace, version, target);
        Path report = this.buildReport(workspace, version, target);
        if (!Files.isRegularFile(jar)) {
            findings.add(fail("generated-runtime", "requested runtime is missing", jar.toString(), "missing"));
            return;
        }
        if (!Files.isRegularFile(report)) {
            findings.add(fail("build-report", "build report is missing", report.toString(), "missing"));
            return;
        }
        try {
            String hash = this.sha256Hasher.sha256(jar);
            RuntimeBuildEvidence evidence = new RuntimeBuildEvidenceLoader().load(report);
            SourceTreeIdentity source = new CanonicalSourceIdentityService().identify(workspace);
            boolean currentIdentity = version.equals(evidence.identity().minecraftVersion())
                && target == evidence.identity().target()
                && hash.equals(evidence.identity().runtimeSHA256())
                && source.equals(evidence.identity().source())
                && System.getProperty("java.vendor").equals(evidence.identity().javaVendor())
                && System.getProperty("java.version").equals(evidence.identity().javaVersion());
            if (currentIdentity) {
                findings.add(pass("generated-runtime", "runtime and report hashes agree", hash, hash));
            } else {
                findings.add(fail(
                    "generated-runtime",
                    "runtime report does not match current source and output",
                    source.canonicalSourceSHA256() + "/" + hash,
                    "report mismatch or stale source identity"
                ));
            }
        } catch (PatcherException exception) {
            findings.add(fail("generated-runtime", "runtime report is unreadable", "readable", exception.getMessage()));
        }
    }

    private void verifyClientOwnership(
        final ClientManagedInstallationClassifier.Result ownership,
        final List<VerificationFinding> findings
    ) {
        switch (ownership.status()) {
            case STRONGLY_MANAGED -> {
                findings.add(pass(
                    "client-managed-ownership",
                    "launcher profile and version folder share exact Sculk publication identity",
                    ownership.versionID(),
                    ownership.publicationID().orElseThrow()
                ));
                findings.add(pass(
                    "launcher-version-folder",
                    "Sculk launcher version has strong managed identity",
                    ownership.versionID(),
                    "managed"
                ));
                findings.add(pass(
                    "launcher-profile",
                    "Sculk launcher profile has strong managed identity",
                    ownership.versionID(),
                    ownership.managedProfileKey().orElseThrow()
                ));
            }
            case STALE_MANAGED -> findings.add(fail(
                "installed-client-stale",
                "managed client installation is stale or incomplete",
                ownership.versionID(),
                ownership.detail()
            ));
            case USER_OWNED -> findings.add(fail(
                "installed-client-user-owned",
                "client collision is not Sculk-owned",
                "strong managed identity",
                ownership.detail()
            ));
            case AMBIGUOUS -> findings.add(fail(
                "installed-client-ambiguous",
                "client ownership is ambiguous",
                "unambiguous managed identity",
                ownership.detail()
            ));
            case MISSING -> findings.add(fail(
                "installed-client-missing",
                "managed client installation is missing",
                ownership.versionID(),
                "missing"
            ));
        }
    }

    private void verifyServerIcon(
        final Path workspace,
        final String version,
        final boolean strict,
        final List<VerificationFinding> findings
    ) {
        if (this.brandAssets.minecraftServerIcon(workspace, this.supportedVersions.requireSupported(version, RuntimeTarget.SERVER, true).sourceVersionFor(version)).isEmpty()) {
            findings.add(warn("server-icon-source", "optional server icon source is absent", "optional PNG", "missing"));
            return;
        }
        Path icon = this.pathValidator.resolveInside(
            workspace,
            Path.of(".generated", "runtime", version, RuntimeTarget.SERVER.id(), "server-icon.png")
        );
        if (Files.isRegularFile(icon)) {
            findings.add(pass("server-icon", "server icon is beside generated output", "server-icon.png", "present"));
        } else if (strict) {
            findings.add(fail("server-icon", "server icon is missing", "server-icon.png", "missing"));
        } else {
            findings.add(warn("server-icon", "server icon is missing", "server-icon.png", "missing"));
        }
    }

    private Path runtimeJar(final Path workspace, final String version, final RuntimeTarget target) {
        return this.pathValidator.resolveInside(
            workspace,
            Path.of(".generated", "runtime", version, target.id(), "sculk-" + version + "-" + target.id() + ".jar")
        );
    }

    private Path buildReport(final Path workspace, final String version, final RuntimeTarget target) {
        return this.pathValidator.resolveInside(
            workspace,
            Path.of(".generated", "runtime", version, target.id(), "sculk-" + version + "-" + target.id() + ".build-report.txt")
        );
    }

    private static VerificationFinding pass(final String component, final String reason, final String expected, final String actual) {
        return new VerificationFinding(VerificationSeverity.PASS, component, reason, expected, actual);
    }

    private static VerificationFinding warn(final String component, final String reason, final String expected, final String actual) {
        return new VerificationFinding(VerificationSeverity.WARN, component, reason, expected, actual);
    }

    private static VerificationFinding fail(final String component, final String reason, final String expected, final String actual) {
        return new VerificationFinding(VerificationSeverity.FAIL, component, reason, expected, actual);
    }
}
