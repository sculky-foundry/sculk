package io.sculk.patcher.verify;

import io.sculk.patcher.RuntimeTarget;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

public record SculkVerifyResult(List<TargetResult> targets) {
    public SculkVerifyResult {
        targets = List.copyOf(targets);
    }

    public boolean failed() {
        return this.targets.stream().anyMatch(TargetResult::failed);
    }

    public String describe() {
        StringBuilder builder = new StringBuilder();
        builder.append("Sculk verify").append(System.lineSeparator());
        for (TargetResult target : this.targets) {
            builder.append(System.lineSeparator())
                .append("version=").append(target.version()).append(System.lineSeparator())
                .append("target=").append(target.target().id()).append(System.lineSeparator());
            for (VerificationFinding finding : target.findings()) {
                builder.append(finding.severity())
                    .append(" component=").append(finding.component())
                    .append(" reason=").append(finding.reason())
                    .append(" expected=").append(finding.expected())
                    .append(" actual=").append(finding.actual())
                    .append(System.lineSeparator());
            }
        }

        Map<VerificationSeverity, Long> counts = this.targets.stream()
            .flatMap(target -> target.findings().stream())
            .collect(Collectors.groupingBy(VerificationFinding::severity, Collectors.counting()));
        builder.append(System.lineSeparator())
            .append("summary=")
            .append("PASS=").append(counts.getOrDefault(VerificationSeverity.PASS, 0L)).append(",")
            .append("WARN=").append(counts.getOrDefault(VerificationSeverity.WARN, 0L)).append(",")
            .append("FAIL=").append(counts.getOrDefault(VerificationSeverity.FAIL, 0L))
            .append(System.lineSeparator());
        return builder.toString();
    }

    public record TargetResult(String version, RuntimeTarget target, List<VerificationFinding> findings) {
        public TargetResult {
            findings = List.copyOf(findings);
        }

        public boolean failed() {
            return this.findings.stream().anyMatch(VerificationFinding::failed);
        }
    }
}
