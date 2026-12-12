package io.sculk.patcher.verify;

public record VerificationFinding(
    VerificationSeverity severity,
    String component,
    String reason,
    String expected,
    String actual
) {
    public boolean failed() {
        return this.severity == VerificationSeverity.FAIL;
    }
}
