package io.sculk.patcher.release;

import io.sculk.patcher.RuntimeTarget;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import io.sculk.patcher.validation.SourceTreeIdentity;
import io.sculk.patcher.validation.SourceTreeIdentity.WorkingTreeState;
import io.sculk.patcher.validation.ValidationIdentity;

public record ManualSmokeEvidence(
    String sculkVersion,
    Optional<String> sourceCommitSHA,
    String workingTreeState,
    String canonicalSourceSHA256,
    String minecraftVersion,
    String officialSourceVersion,
    RuntimeTarget target,
    String officialInputSHA256,
    String patchSetSHA256,
    String overlaySourceSHA256,
    String runtimeSHA256,
    String javaVendor,
    String javaVersion,
    String automatedVerification,
    String evidenceIdentitySHA256,
    String platform,
    String status,
    Instant observedAt,
    List<String> observed,
    Optional<String> launcherRuntimeVersion,
    Optional<String> integratedLogicalServerStatus,
    Optional<String> reportReference,
    String reason,
    Optional<SmokeExecutionIdentity> execution,
    Optional<String> executionIdentitySHA256
) {
    private static final Set<String> STATUSES = Set.of(
        "pending",
        "pass",
        "failed",
        "retest-required"
    );

    public ManualSmokeEvidence {
        if (sculkVersion == null || !sculkVersion.matches("\\d+\\.\\d+\\.\\d+")
            || sourceCommitSHA == null
            || sourceCommitSHA.filter(value -> !value.matches("[0-9a-f]{40}")).isPresent()
            || !Set.of("clean", "dirty", "unavailable").contains(workingTreeState)
            || canonicalSourceSHA256 == null || !canonicalSourceSHA256.matches("[0-9a-f]{64}")
            || minecraftVersion == null || minecraftVersion.isBlank()
            || officialSourceVersion == null || officialSourceVersion.isBlank()
            || target == null
            || officialInputSHA256 == null || !officialInputSHA256.matches("[0-9a-f]{64}")
            || patchSetSHA256 == null || !patchSetSHA256.matches("[0-9a-f]{64}")
            || overlaySourceSHA256 == null || !overlaySourceSHA256.matches("[0-9a-f]{64}")
            || runtimeSHA256 == null || !runtimeSHA256.matches("[0-9a-f]{64}")
            || javaVendor == null || javaVendor.isBlank()
            || javaVersion == null || javaVersion.isBlank()
            || !"passed".equals(automatedVerification)
            || evidenceIdentitySHA256 == null || !evidenceIdentitySHA256.matches("[0-9a-f]{64}")
            || platform == null || !platform.matches(
                "(win32|linux|darwin)-(x64|arm64)"
            )
            || !STATUSES.contains(status)
            || reason == null) {
            throw new IllegalArgumentException("Invalid exact Sculk manual smoke evidence");
        }
        if (execution == null || executionIdentitySHA256 == null
            || execution.isPresent() != executionIdentitySHA256.isPresent()
            || ("pass".equals(status) && execution.isEmpty())) {
            throw new IllegalArgumentException("Passing smoke requires actual game JVM execution identity");
        }
        if (execution.isPresent() && (!platform.equals(execution.get().platform())
            || !execution.get().bind(evidenceIdentitySHA256).equals(executionIdentitySHA256.orElseThrow()))) {
            throw new IllegalArgumentException("Smoke execution identity does not match its content");
        }
        observed = List.copyOf(observed);
        sourceCommitSHA = optional(sourceCommitSHA);
        launcherRuntimeVersion = optional(launcherRuntimeVersion);
        integratedLogicalServerStatus = optional(integratedLogicalServerStatus);
        reportReference = optional(reportReference);
        if ("pass".equals(status) && observedAt == null) {
            throw new IllegalArgumentException("Passing smoke evidence requires observedAt");
        }
        if ("pass".equals(status) && observedAt.isAfter(Instant.now().plusSeconds(300))) {
            throw new IllegalArgumentException("Passing smoke evidence cannot be observed in the future");
        }
        if ("pass".equals(status) && observed.isEmpty()) {
            throw new IllegalArgumentException("Passing smoke evidence requires observations");
        }
        if ("pass".equals(status) && reportReference.isEmpty()) {
            throw new IllegalArgumentException("Passing smoke evidence requires report identity");
        }
        if ("pass".equals(status) && target == RuntimeTarget.CLIENT
            && (launcherRuntimeVersion.isEmpty()
                || !integratedLogicalServerStatus.filter("pass"::equals).isPresent())) {
            throw new IllegalArgumentException(
                "Passing client smoke evidence requires launcher, integrated-server, and report identity"
            );
        }
        WorkingTreeState sourceState = java.util.Arrays.stream(WorkingTreeState.values())
            .filter(candidate -> candidate.id().equals(workingTreeState))
            .findFirst()
            .orElseThrow(() -> new IllegalArgumentException("Invalid smoke working-tree state"));
        ValidationIdentity.ManualSmokeResult smokeResult = switch (status) {
            case "pending" -> ValidationIdentity.ManualSmokeResult.NOT_RUN;
            case "pass" -> ValidationIdentity.ManualSmokeResult.PASSED;
            case "failed" -> ValidationIdentity.ManualSmokeResult.FAILED;
            case "retest-required" -> ValidationIdentity.ManualSmokeResult.RETEST_REQUIRED;
            default -> throw new IllegalArgumentException("Invalid manual smoke result");
        };
        ValidationIdentity identity = new ValidationIdentity(
            new SourceTreeIdentity(sourceCommitSHA, sourceState, canonicalSourceSHA256),
            minecraftVersion,
            officialSourceVersion,
            officialInputSHA256,
            patchSetSHA256,
            overlaySourceSHA256,
            target,
            javaVendor,
            javaVersion,
            runtimeSHA256,
            ValidationIdentity.AutomatedVerificationResult.parse(automatedVerification),
            smokeResult
        );
        if ("pass".equals(status) && !identity.source().cleanCommit()) {
            throw new IllegalArgumentException(
                "Passing smoke evidence requires a clean source-freeze commit"
            );
        }
        if (!evidenceIdentitySHA256.equals(identity.identitySHA256())) {
            throw new IllegalArgumentException("Manual smoke evidence identity does not match its content");
        }
    }

    public boolean passed() {
        return "pass".equals(status);
    }

    public SourceTreeIdentity sourceIdentity() {
        WorkingTreeState state = java.util.Arrays.stream(WorkingTreeState.values())
            .filter(candidate -> candidate.id().equals(this.workingTreeState))
            .findFirst()
            .orElseThrow();
        return new SourceTreeIdentity(
            this.sourceCommitSHA,
            state,
            this.canonicalSourceSHA256
        );
    }

    private static Optional<String> optional(final Optional<String> value) {
        if (value == null || value.isEmpty()) {
            return Optional.empty();
        }
        if (value.get().isBlank()) {
            throw new IllegalArgumentException("Optional smoke evidence identity must not be blank");
        }
        return value;
    }
}
