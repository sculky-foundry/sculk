package io.sculk.patcher.patch;

public record OverlayABIVerificationResult(int ownedClassesVerified, int minecraftMemberReferencesVerified) {
    public OverlayABIVerificationResult {
        if (ownedClassesVerified < 0 || minecraftMemberReferencesVerified < 0) {
            throw new IllegalArgumentException("Sculk overlay ABI verification counts must be non-negative");
        }
    }
}
