package io.sculk.patcher.release;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.SculkBuildVersion;
import io.sculk.patcher.adapter.ExactMinecraftAdapterCatalog;
import io.sculk.patcher.artifact.ArtifactRetentionPolicy;
import io.sculk.patcher.artifact.WorkspaceHygienePolicy;
import io.sculk.patcher.io.SHA256Hasher;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.json.JSONValue;
import io.sculk.patcher.json.JSONWriter;
import io.sculk.patcher.manifest.SupportedVersion;
import io.sculk.patcher.manifest.SupportedVersions;
import io.sculk.patcher.manifest.SupportedVersionsLoader;
import io.sculk.patcher.verify.SculkRemovePlanResult;
import io.sculk.patcher.verify.SculkRemovePlanner;
import io.sculk.patcher.verify.SculkRepairPlanResult;
import io.sculk.patcher.verify.SculkRepairPlanner;
import io.sculk.patcher.verify.SculkVerifyRequest;
import io.sculk.patcher.verify.SculkVerifyResult;
import io.sculk.patcher.verify.SculkVerifier;
import io.sculk.patcher.verify.ValidationStatusCatalog;
import io.sculk.patcher.verify.ValidationStatusEntry;
import io.sculk.patcher.verify.VerificationFinding;
import io.sculk.patcher.verify.VerificationSeverity;
import io.sculk.patcher.validation.CanonicalSourceIdentityService;
import io.sculk.patcher.validation.SourceTreeIdentity;
import io.sculk.patcher.launcher.SculkLauncherVersionIDs;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

public final class ReleaseStatusService {
    private final SculkVerifier verifier;
    private final ValidationStatusCatalog validationStatus;
    private final ManualSmokeEvidenceCatalog smokeEvidence;
    private final SculkRepairPlanner repairPlanner = new SculkRepairPlanner();
    private final SculkRemovePlanner removePlanner;
    private final WorkspacePathValidator pathValidator;
    private final ReleaseLicenseGate licenseGate;
    private final Clock clock;

    public ReleaseStatusService(
        final SculkVerifier verifier,
        final ValidationStatusCatalog validationStatus,
        final ManualSmokeEvidenceCatalog smokeEvidence,
        final WorkspacePathValidator pathValidator,
        final Clock clock
    ) {
        this.verifier = verifier;
        this.validationStatus = validationStatus;
        this.smokeEvidence = smokeEvidence;
        this.removePlanner = new SculkRemovePlanner(validationStatus, pathValidator);
        this.pathValidator = pathValidator;
        this.licenseGate = new ReleaseLicenseGate(pathValidator, new SHA256Hasher());
        this.clock = clock;
    }

    public ReleaseStatusResult evaluate(final ReleaseStatusRequest request) {
        validateVersionId(request.version());
        ValidationStatusEntry validation = this.validationStatus.require(request.version(), request.target());
        SculkVerifyResult verify = this.verifier.verify(new SculkVerifyRequest(
            Optional.of(request.version()),
            EnumSet.of(request.target()),
            request.experimentalMode(),
            request.workspace(),
            request.minecraftDirectory(),
            false
        ));
        SculkRepairPlanResult repairPlan = this.repairPlanner.plan(verify);
        SculkRemovePlanResult removePlan = this.removePlanner.plan(Optional.of(request.version()), request.minecraftDirectory());
        ReleaseStatusResult.VerificationSummary summary = summary(verify);
        List<String> blockers = new ArrayList<>();
        List<String> warnings = new ArrayList<>();

        blockers.addAll(this.licenseGate.evaluate(request.workspace()).blockers());
        if (validation.status() != ReleaseStatus.VALIDATED) {
            blockers.add("target validation status is " + validation.status().id());
        }
        if (summary.fail() > 0) {
            blockers.add("verify has failures");
        }
        if (summary.warn() > 0) {
            warnings.add("verify has warnings");
        }
        if (!repairPlan.actions().isEmpty()) {
            blockers.add("repair-plan reports required action");
        }

        CanonicalSourceIdentityService sourceIdentityService = new CanonicalSourceIdentityService();
        SourceTreeIdentity sourceIdentity;
        try {
            sourceIdentity = sourceIdentityService.identify(request.workspace());
            if (!sourceIdentity.cleanCommit()) {
                blockers.add("release-status requires an exact clean committed source identity");
            }
        } catch (PatcherException exception) {
            blockers.add("canonical source identity is unavailable: " + exception.getMessage());
            sourceIdentity = null;
        }
        String smokeSummary = this.manualSmokeSummary(
            request,
            sourceIdentity,
            sourceIdentityService,
            blockers
        );
        String removeSummary = this.removeSummary(removePlan, blockers);
        try {
            new WorkspaceHygienePolicy(request.workspace(), this.pathValidator).verifyClean(
                "release-status",
                ArtifactRetentionPolicy.KEEP_EXPLICIT_DEBUG_EVIDENCE,
                Set.of(this.reportPath(request.workspace(), request.version(), request.target()))
            );
        } catch (RuntimeException exception) {
            blockers.add("workspace hygiene failed: " + exception.getMessage());
        }

        List<String> capabilities = this.capabilities(request);
        ReleaseReadinessStatus status = !blockers.isEmpty()
            ? ReleaseReadinessStatus.BLOCKED
            : warnings.isEmpty() ? ReleaseReadinessStatus.READY : ReleaseReadinessStatus.WARNING;
        Path reportPath = this.reportPath(request.workspace(), request.version(), request.target());
        ReleaseStatusResult result = new ReleaseStatusResult(
            request.version(),
            request.target(),
            Instant.now(this.clock),
            status,
            summary,
            validation.status().id(),
            sourceIdentity == null ? "" : sourceIdentity.commitSHA().orElse(""),
            sourceIdentity == null ? "unavailable" : sourceIdentity.workingTreeState().id(),
            sourceIdentity == null ? "" : sourceIdentity.canonicalSourceSHA256(),
            validation.evidenceIdentitySHA256().orElse(""),
            repairPlan.actions().isEmpty() ? "no actions required" : "actions required",
            removeSummary,
            smokeSummary,
            capabilities,
            blockers,
            warnings,
            reportPath
        );
        this.writeReport(result);
        return result;
    }

    private List<String> capabilities(final ReleaseStatusRequest request) {
        SupportedVersions supportedVersions = new SupportedVersionsLoader().load(
            this.pathValidator.resolveInside(request.workspace(), Path.of("manifests", "supported-versions.json"))
        );
        SupportedVersion version = supportedVersions.requireSupported(
            request.version(),
            request.target(),
            request.experimentalMode()
        );
        ExactMinecraftAdapterCatalog adapters = ExactMinecraftAdapterCatalog.load(
            request.workspace(),
            supportedVersions,
            this.pathValidator
        );
        return adapters.adaptersFor(version, request.target()).stream()
            .flatMap(adapter -> adapter.capabilities().stream())
            .distinct()
            .sorted()
            .toList();
    }

    private String manualSmokeSummary(
        final ReleaseStatusRequest request,
        final SourceTreeIdentity source,
        final CanonicalSourceIdentityService sourceIdentityService,
        final List<String> blockers
    ) {
        if (source == null) {
            return "stale or absent";
        }
        ValidationStatusEntry validation = this.validationStatus.require(request.version(), request.target());
        String expectedIdentity = validation.evidenceIdentitySHA256().orElse("");
        List<ManualSmokeEvidence> records = new ArrayList<>();
        List<String> missingHosts = new ArrayList<>();
        for (String platform : SmokeExecutionIdentity.REQUIRED_PLATFORMS) {
            List<ManualSmokeEvidence> matches = this.smokeEvidence.evidence().stream()
                .filter(entry -> request.version().equals(entry.minecraftVersion()))
                .filter(entry -> request.target() == entry.target())
                .filter(entry -> expectedIdentity.equals(entry.evidenceIdentitySHA256()))
                .filter(entry -> platform.equals(entry.platform()))
                .filter(entry -> entry.execution().isPresent() && entry.passed())
                .toList();
            if (matches.size() == 1) {
                records.add(matches.getFirst());
            } else {
                missingHosts.add(platform);
            }
        }
        if (!missingHosts.isEmpty()) {
            blockers.add("current content-addressed manual smoke evidence is missing or ambiguous for "
                + String.join(", ", missingHosts));
            return "incomplete host coverage";
        }
        Path runtime = this.runtimePath(request, validation);
        String runtimeSHA256 = Files.isRegularFile(runtime) ? new SHA256Hasher().sha256(runtime) : "";
        for (ManualSmokeEvidence exact : records) {
            boolean sourceMatches;
            try {
                sourceMatches = sourceIdentityService.verifiesProvenance(
                    request.workspace(), exact.sourceIdentity(), source);
            } catch (PatcherException exception) {
                sourceMatches = false;
            }
            boolean buildMatches = SculkBuildVersion.current().equals(exact.sculkVersion())
                && validation.officialSourceVersion().equals(exact.officialSourceVersion());
            if (!sourceMatches || !buildMatches || !exact.runtimeSHA256().equals(runtimeSHA256)) {
                blockers.add("manual smoke evidence identity differs from current source or built runtime for "
                    + exact.platform());
                return "stale";
            }
        }
        return "validated as " + expectedIdentity + " on " + String.join(", ", SmokeExecutionIdentity.REQUIRED_PLATFORMS);
    }

    private Path runtimePath(
        final ReleaseStatusRequest request,
        final ValidationStatusEntry validation
    ) {
        if (request.target() == io.sculk.patcher.RuntimeTarget.CLIENT) {
            String versionID = SculkLauncherVersionIDs.versionId(
                request.version(),
                validation.officialSourceVersion()
            );
            return this.pathValidator.resolveInside(
                request.minecraftDirectory(),
                Path.of("versions", versionID, versionID + ".jar")
            );
        }
        return this.pathValidator.resolveInside(
            request.workspace(),
            Path.of(
                ".generated",
                "runtime",
                request.version(),
                request.target().id(),
                "sculk-" + request.version() + "-" + request.target().id() + ".jar"
            )
        );
    }

    private String removeSummary(final SculkRemovePlanResult removePlan, final List<String> blockers) {
        boolean safe = removePlan.entries().stream()
            .filter(entry -> "would-remove".equals(entry.action()))
            .allMatch(entry -> "launcher-profile".equals(entry.scope()) || "launcher-version-folder".equals(entry.scope()));
        boolean excludesWorlds = removePlan.entries().stream()
            .anyMatch(entry -> "worlds".equals(entry.scope()) && "never-remove".equals(entry.action()));
        boolean excludesVanilla = removePlan.entries().stream()
            .anyMatch(entry -> "vanilla-versions".equals(entry.scope()) && "never-remove".equals(entry.action()));
        boolean hasAmbiguousOwnership = removePlan.entries().stream()
            .anyMatch(entry -> "blocked".equals(entry.action()));
        if (safe && excludesWorlds && excludesVanilla && !hasAmbiguousOwnership) {
            return "safe scoped removal plan available";
        }
        blockers.add("remove dry-run safety proof failed");
        return "unsafe";
    }

    private static ReleaseStatusResult.VerificationSummary summary(final SculkVerifyResult verify) {
        return new ReleaseStatusResult.VerificationSummary(
            count(verify, VerificationSeverity.PASS),
            count(verify, VerificationSeverity.WARN),
            count(verify, VerificationSeverity.FAIL)
        );
    }

    private static long count(final SculkVerifyResult verify, final VerificationSeverity severity) {
        return verify.targets().stream()
            .flatMap(target -> target.findings().stream())
            .map(VerificationFinding::severity)
            .filter(severity::equals)
            .count();
    }

    private Path reportPath(final Path workspace, final String version, final io.sculk.patcher.RuntimeTarget target) {
        return this.pathValidator.resolveInside(
            workspace,
            Path.of("build", "reports", "sculk", "release-status-" + version + "-" + target.id() + ".json")
        );
    }

    private void writeReport(final ReleaseStatusResult result) {
        try {
            Files.createDirectories(result.reportPath().getParent());
            Files.writeString(result.reportPath(), JSONWriter.write(this.reportJson(result)));
        } catch (IOException exception) {
            throw new PatcherException("Failed to write Sculk release status report", exception);
        }
    }

    private JSONValue reportJson(final ReleaseStatusResult result) {
        Map<String, JSONValue> root = new LinkedHashMap<>();
        root.put("schemaVersion", new JSONValue.JSONNumber("1"));
        root.put("productName", new JSONValue.JSONString("Sculk"));
        root.put("version", new JSONValue.JSONString(result.version()));
        root.put("target", new JSONValue.JSONString(result.target().id()));
        root.put("generatedAt", new JSONValue.JSONString(result.generatedAt().toString()));
        root.put("validationStatus", new JSONValue.JSONString(result.validationStatus()));
        Map<String, JSONValue> sourceIdentity = new LinkedHashMap<>();
        sourceIdentity.put(
            "commitSha",
            result.sourceCommitSHA().isBlank()
                ? JSONValue.JSONNull.INSTANCE
                : new JSONValue.JSONString(result.sourceCommitSHA())
        );
        sourceIdentity.put("workingTreeState", new JSONValue.JSONString(result.workingTreeState()));
        sourceIdentity.put(
            "canonicalSourceSha256",
            result.canonicalSourceSHA256().isBlank()
                ? JSONValue.JSONNull.INSTANCE
                : new JSONValue.JSONString(result.canonicalSourceSHA256())
        );
        root.put("sourceIdentity", new JSONValue.JSONObject(sourceIdentity));
        root.put(
            "evidenceIdentitySha256",
            result.evidenceIdentitySHA256().isBlank()
                ? JSONValue.JSONNull.INSTANCE
                : new JSONValue.JSONString(result.evidenceIdentitySHA256())
        );
        root.put("finalStatus", new JSONValue.JSONString(result.finalStatus().name()));
        Map<String, JSONValue> verification = new LinkedHashMap<>();
        verification.put("pass", new JSONValue.JSONNumber(Long.toString(result.verificationSummary().pass())));
        verification.put("warn", new JSONValue.JSONNumber(Long.toString(result.verificationSummary().warn())));
        verification.put("fail", new JSONValue.JSONNumber(Long.toString(result.verificationSummary().fail())));
        root.put("verificationSummary", new JSONValue.JSONObject(verification));
        root.put("repairPlanSummary", new JSONValue.JSONString(result.repairPlanSummary()));
        root.put("removalSafetySummary", new JSONValue.JSONString(result.removeDryRunSummary()));
        root.put("manualSmokeSummary", new JSONValue.JSONString(result.manualSmokeSummary()));
        root.put("capabilities", stringArray(result.capabilities()));
        root.put("blockers", stringArray(result.blockers()));
        root.put("warnings", stringArray(result.warnings()));
        return new JSONValue.JSONObject(root);
    }

    private static JSONValue.JSONArray stringArray(final List<String> values) {
        return new JSONValue.JSONArray(values.stream()
            .sorted(Comparator.naturalOrder())
            .map(JSONValue.JSONString::new)
            .map(JSONValue.class::cast)
            .toList());
    }

    private static void validateVersionId(final String version) {
        if (version == null || version.isBlank() || version.contains("/") || version.contains("\\") || version.contains("..")) {
            throw new PatcherException("Unsafe Sculk release version id");
        }
    }
}
