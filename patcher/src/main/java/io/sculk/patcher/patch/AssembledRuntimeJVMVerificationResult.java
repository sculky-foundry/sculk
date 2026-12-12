package io.sculk.patcher.patch;

import java.util.List;

public record AssembledRuntimeJVMVerificationResult(String scope, List<String> verifiedClassEntries) {
    public AssembledRuntimeJVMVerificationResult {
        if (scope == null || scope.isBlank()) {
            throw new IllegalArgumentException("Assembled runtime JVM verification requires a scope");
        }
        verifiedClassEntries = List.copyOf(verifiedClassEntries);
    }
}
