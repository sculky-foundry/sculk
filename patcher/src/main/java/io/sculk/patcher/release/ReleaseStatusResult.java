package io.sculk.patcher.release;

import io.sculk.patcher.RuntimeTarget;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

public record ReleaseStatusResult(
    String version,
    RuntimeTarget target,
    Instant generatedAt,
    ReleaseReadinessStatus finalStatus,
    VerificationSummary verificationSummary,
    String validationStatus,
    String sourceCommitSHA,
    String workingTreeState,
    String canonicalSourceSHA256,
    String evidenceIdentitySHA256,
    String repairPlanSummary,
    String removeDryRunSummary,
    String manualSmokeSummary,
    List<String> capabilities,
    List<String> blockers,
    List<String> warnings,
    Path reportPath
) {
    public ReleaseStatusResult {
        capabilities = List.copyOf(capabilities);
        blockers = List.copyOf(blockers);
        warnings = List.copyOf(warnings);
    }

    public String describe() {
        return """
            Sculk release status
            Version: %s
            Target: %s
            Validation: %s
            Source commit: %s
            Working tree: %s
            Canonical source SHA-256: %s
            Evidence identity SHA-256: %s
            Verify: PASS=%d WARN=%d FAIL=%d
            Repair plan: %s
            Remove dry-run: %s
            Manual smoke: %s
            Capabilities: %s
            Final status: %s
            Report: %s
            """.formatted(
            this.version,
            this.target.id(),
            this.validationStatus,
            this.sourceCommitSHA.isBlank() ? "unavailable" : this.sourceCommitSHA,
            this.workingTreeState,
            this.canonicalSourceSHA256.isBlank() ? "unavailable" : this.canonicalSourceSHA256,
            this.evidenceIdentitySHA256.isBlank() ? "absent" : this.evidenceIdentitySHA256,
            this.verificationSummary.pass(),
            this.verificationSummary.warn(),
            this.verificationSummary.fail(),
            this.repairPlanSummary,
            this.removeDryRunSummary,
            this.manualSmokeSummary,
            String.join(", ", this.capabilities),
            this.finalStatus,
            this.reportPath
        );
    }

    public record VerificationSummary(long pass, long warn, long fail) {
    }
}
