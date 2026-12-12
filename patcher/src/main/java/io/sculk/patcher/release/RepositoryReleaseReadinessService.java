package io.sculk.patcher.release;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.SculkBuildVersion;
import io.sculk.patcher.io.SHA256Hasher;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.json.JSONParser;
import io.sculk.patcher.json.JSONValue;
import io.sculk.patcher.manifest.InstallerStatus;
import io.sculk.patcher.manifest.SupportedVersion;
import io.sculk.patcher.manifest.SupportedVersions;
import io.sculk.patcher.manifest.SupportedVersionsLoader;
import io.sculk.patcher.verify.ValidationStatusCatalog;
import io.sculk.patcher.verify.ValidationStatusLoader;
import io.sculk.patcher.validation.CanonicalSourceIdentityService;
import io.sculk.patcher.validation.SourceTreeIdentity;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class RepositoryReleaseReadinessService {
    private static final Set<String> ARTIFACT_POLICY_FIELDS = Set.of(
        "schemaVersion",
        "publicTargets",
        "allowedReleaseArtifacts",
        "forbiddenReleaseArtifacts",
        "officialInputPolicy",
        "sourceArchivePolicy",
        "githubReleaseContainsPatchedMinecraftJars"
    );

    private final WorkspacePathValidator pathValidator;

    public RepositoryReleaseReadinessService(final WorkspacePathValidator pathValidator) {
        this.pathValidator = pathValidator;
    }

    public RepositoryReleaseReadinessResult evaluate(final RepositoryReleaseReadinessRequest request) {
        Accumulator result = new Accumulator();
        result.infrastructure("full-build", request.fullBuildPassed(), "full Gradle build completed");
        result.infrastructure("tests", request.testsPassed(), "repository test tasks completed");
        result.infrastructure(
            "java25-runtime-classfiles",
            request.java25RuntimeGatePassed(),
            "final runtime assembly enforces recursive classfile major <= 69 and its negative test completed"
        );
        result.infrastructure(
            "deterministic-packaging",
            request.deterministicPackagingPassed(),
            "reproducible archive configuration and deterministic packager tests completed"
        );
        result.infrastructure(
            "workspace-hygiene",
            request.workspaceHygienePassed(),
            "verifyNoMinecraftArtifacts completed for this task invocation"
        );

        SupportedVersions versions = this.loadSupportedVersions(request.workspace(), result);
        String recommended = versions == null ? null : versions.recommended().id();
        if (recommended != null) {
            result.pass("recommended", "recommended stable Minecraft version is " + recommended);
        }

        CanonicalSourceIdentityService sourceIdentityService = new CanonicalSourceIdentityService();
        SourceTreeIdentity actualSource;
        try {
            actualSource = sourceIdentityService.identify(request.workspace());
        } catch (PatcherException exception) {
            result.blockLocal(
                "source-identity",
                exception.getMessage(),
                "canonical source identity could not be calculated"
            );
            actualSource = null;
        }
        boolean exactSourceRevision = actualSource != null
            && request.sourceRevision().matches("[0-9a-f]{40}")
            && actualSource.commitSHA().filter(request.sourceRevision()::equals).isPresent();
        boolean cleanSource = actualSource != null
            && actualSource.cleanCommit();
        if (exactSourceRevision && cleanSource) {
            result.pass(
                "release-source-identity",
                "commit, clean working tree, and canonical source SHA-256 match the evaluated workspace"
            );
        } else {
            result.blockPublic(
                "release-source-identity",
                "source commit, cleanliness, or canonical SHA-256 does not match the evaluated workspace",
                "public distribution requires an exact clean content-addressed source identity"
            );
        }

        if (versions != null) {
            this.checkValidationAndSmoke(
                request.workspace(),
                versions,
                exactSourceRevision && cleanSource ? actualSource : null,
                sourceIdentityService,
                result
            );
        }
        this.checkLicense(request.workspace(), result);
        this.checkArtifactPolicy(request.workspace(), result);
        Map<String, String> hashes = this.checkArtifactHashes(request, result);

        return new RepositoryReleaseReadinessResult(
            SculkBuildVersion.current(),
            recommended,
            actualSource == null ? "" : actualSource.commitSHA().orElse(""),
            actualSource == null ? "unavailable" : actualSource.workingTreeState().id(),
            actualSource == null ? "" : actualSource.canonicalSourceSHA256(),
            result.localOperability(),
            result.publicDistribution(),
            result.checks,
            hashes
        );
    }

    private SupportedVersions loadSupportedVersions(final Path workspace, final Accumulator result) {
        Path manifest = this.pathValidator.resolveInside(workspace, Path.of("manifests", "supported-versions.json"));
        try {
            return new SupportedVersionsLoader().load(manifest);
        } catch (PatcherException exception) {
            result.blockLocal("supported-versions", "supported-version policy failed", exception.getMessage());
            return null;
        }
    }

    private void checkValidationAndSmoke(
        final Path workspace,
        final SupportedVersions versions,
        final SourceTreeIdentity sourceIdentity,
        final CanonicalSourceIdentityService sourceIdentityService,
        final Accumulator result
    ) {
        Path validationPath = this.pathValidator.resolveInside(
            workspace,
            Path.of("manifests", "validation-status.json")
        );
        Path smokePath = this.pathValidator.resolveInside(
            workspace,
            Path.of("manifests", "manual-smoke-evidence.json")
        );
        final ValidationStatusCatalog validation;
        final ManualSmokeEvidenceCatalog smoke;
        try {
            validation = new ValidationStatusLoader().load(validationPath);
            smoke = new ManualSmokeEvidenceLoader().load(smokePath);
        } catch (PatcherException exception) {
            result.blockPublic("runtime-evidence", "runtime evidence manifests are invalid", exception.getMessage());
            return;
        }

        List<String> validationMissing = new ArrayList<>();
        List<String> smokeMissing = new ArrayList<>();
        for (SupportedVersion version : stableSupportedVersions(versions)) {
            for (RuntimeTarget target : version.targets().stream().sorted(Comparator.comparing(RuntimeTarget::id)).toList()) {
                String identity = version.id() + " " + target.id();
                validation.find(version.id(), target)
                    .filter(entry -> entry.status() == ReleaseStatus.VALIDATED)
                    .filter(entry -> entry.evidenceIdentitySHA256().isPresent())
                    .ifPresentOrElse(ignored -> {
                    }, () -> validationMissing.add(identity));
                for (String platform : SmokeExecutionIdentity.REQUIRED_PLATFORMS) {
                    String expected = validation.find(version.id(), target)
                        .flatMap(entry -> entry.evidenceIdentitySHA256()).orElse("");
                    List<ManualSmokeEvidence> matches = smoke.evidence().stream()
                        .filter(entry -> SculkBuildVersion.current().equals(entry.sculkVersion()))
                        .filter(entry -> version.id().equals(entry.minecraftVersion()) && target == entry.target())
                        .filter(entry -> platform.equals(entry.platform()))
                        .filter(entry -> expected.equals(entry.evidenceIdentitySHA256()))
                        .filter(entry -> sourceIdentity != null && verifiesEvidenceProvenance(
                            workspace, sourceIdentityService, entry, sourceIdentity))
                        .filter(entry -> version.sourceVersionFor(version.id()).equals(entry.officialSourceVersion()))
                        .filter(entry -> entry.execution().isPresent())
                        .filter(ManualSmokeEvidence::passed).toList();
                    if (matches.size() != 1) smokeMissing.add(identity + " " + platform);
                }
            }
        }

        if (validationMissing.isEmpty()) {
            result.pass("validation-evidence", "all stable supported targets are validated");
        } else {
            result.blockPublic(
                "validation-evidence",
                "missing current validation for " + String.join(", ", validationMissing),
                "stable target validation evidence is incomplete"
            );
        }
        if (smokeMissing.isEmpty()) {
            result.pass("manual-smoke-evidence", "all stable supported targets have passing exact-target smoke evidence");
        } else {
            result.blockPublic(
                "manual-smoke-evidence",
                "missing current smoke evidence for " + String.join(", ", smokeMissing),
                "stable target manual smoke evidence is incomplete"
            );
        }
    }

    private static boolean verifiesEvidenceProvenance(
        final Path workspace,
        final CanonicalSourceIdentityService service,
        final ManualSmokeEvidence evidence,
        final SourceTreeIdentity releaseSource
    ) {
        try {
            return service.verifiesProvenance(
                workspace,
                evidence.sourceIdentity(),
                releaseSource
            );
        } catch (PatcherException exception) {
            return false;
        }
    }

    private void checkLicense(final Path workspace, final Accumulator result) {
        ReleaseLicenseGate.Result license = new ReleaseLicenseGate(
            this.pathValidator,
            new SHA256Hasher()
        ).evaluate(workspace);
        if (license.ready()) {
            result.pass("release-license", "owner-approved public-distribution licence is recorded");
        } else {
            result.blockPublic(
                "release-license",
                String.join("; ", license.blockers()),
                "release licence is not approved for publication"
            );
        }
    }

    private void checkArtifactPolicy(final Path workspace, final Accumulator result) {
        Path policyPath = this.pathValidator.resolveInside(
            workspace,
            Path.of("manifests", "release-artifact-policy.json")
        );
        try {
            JSONValue.JSONObject policy = JSONParser.parse(Files.readString(policyPath)).asObject();
            policy.requireOnlyFields(ARTIFACT_POLICY_FIELDS, "$releaseArtifactPolicy");
            if (policy.requiredLong("schemaVersion") != 1L) {
                throw new PatcherException("unsupported release artefact policy schema");
            }
            Set<String> targets = strings(policy.requiredArray("publicTargets"));
            if (!targets.equals(Set.of("client", "server"))) {
                throw new PatcherException("release artefact policy must expose exactly client and server");
            }
            if (policy.required("githubReleaseContainsPatchedMinecraftJars").asBoolean()) {
                throw new PatcherException("patched Minecraft jars are enabled for public release");
            }
            Set<String> forbidden = strings(policy.requiredArray("forbiddenReleaseArtifacts"));
            if (!forbidden.contains("official Mojang jars") || !forbidden.contains("patched Minecraft jars")) {
                throw new PatcherException("release artefact policy does not forbid Mojang and patched runtime jars");
            }
            if (!"ephemeral-lease".equals(policy.requiredString("officialInputPolicy"))
                || !"allowlist-only".equals(policy.requiredString("sourceArchivePolicy"))) {
                throw new PatcherException("release artefact lifecycle or source archive policy is unsafe");
            }
            result.pass("release-artifact-policy", "public release excludes Mojang and patched runtime jars");
        } catch (IOException | PatcherException | IllegalArgumentException | IllegalStateException exception) {
            result.blockLocal(
                "release-artifact-policy",
                "release artefact policy failed: " + exception.getMessage(),
                "release artefact policy is invalid"
            );
        }
    }

    private Map<String, String> checkArtifactHashes(
        final RepositoryReleaseReadinessRequest request,
        final Accumulator result
    ) {
        try {
            Map<String, String> hashes = new ReleaseArtifactChecksumVerifier(
                this.pathValidator,
                new SHA256Hasher()
            ).verify(request.workspace(), request.checksumManifest(), request.requiredArtifacts());
            result.pass("release-artifact-sha256", "verified SHA-256 for " + hashes.size() + " release artefacts");
            return hashes;
        } catch (PatcherException exception) {
            result.blockLocal(
                "release-artifact-sha256",
                exception.getMessage(),
                "release artefact SHA-256 verification failed"
            );
            return Map.of();
        }
    }

    private static List<SupportedVersion> stableSupportedVersions(final SupportedVersions versions) {
        return versions.versions().stream()
            .filter(SupportedVersion::releaseOnly)
            .filter(version -> version.installerStatus() == InstallerStatus.SUPPORTED
                || version.installerStatus() == InstallerStatus.RECOMMENDED)
            .sorted(Comparator.comparing(SupportedVersion::id))
            .toList();
    }

    private static Set<String> strings(final JSONValue.JSONArray values) {
        return values.values().stream().map(JSONValue::asString).collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    private static final class Accumulator {
        private final List<RepositoryReleaseReadinessResult.Check> checks = new ArrayList<>();
        private final List<String> localBlockers = new ArrayList<>();
        private final List<String> publicBlockers = new ArrayList<>();

        private void infrastructure(final String id, final boolean passed, final String detail) {
            if (passed) {
                this.pass(id, detail);
            } else {
                this.blockLocal(id, detail + " was not proven", id + " prerequisite did not complete");
            }
        }

        private void pass(final String id, final String detail) {
            this.checks.add(new RepositoryReleaseReadinessResult.Check(id, true, detail));
        }

        private void blockLocal(final String id, final String detail, final String blocker) {
            this.checks.add(new RepositoryReleaseReadinessResult.Check(id, false, detail));
            this.localBlockers.add(blocker);
            this.publicBlockers.add(blocker);
        }

        private void blockPublic(final String id, final String detail, final String blocker) {
            this.checks.add(new RepositoryReleaseReadinessResult.Check(id, false, detail));
            this.publicBlockers.add(blocker);
        }

        private RepositoryReleaseReadinessResult.Dimension localOperability() {
            return dimension(this.localBlockers);
        }

        private RepositoryReleaseReadinessResult.Dimension publicDistribution() {
            return dimension(this.publicBlockers);
        }

        private static RepositoryReleaseReadinessResult.Dimension dimension(final List<String> blockers) {
            return new RepositoryReleaseReadinessResult.Dimension(
                blockers.isEmpty() ? ReleaseReadinessStatus.READY : ReleaseReadinessStatus.BLOCKED,
                blockers
            );
        }
    }
}
