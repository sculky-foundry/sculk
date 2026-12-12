package io.sculk.patcher.artifact;

import io.sculk.patcher.RuntimeSide;

public record OfficialArtifactKey(String officialSourceVersion, RuntimeSide mojangSide) {
    public OfficialArtifactKey {
        if (officialSourceVersion == null || officialSourceVersion.isBlank()) {
            throw new IllegalArgumentException("Official source version must not be blank");
        }
        if (mojangSide == null) {
            throw new IllegalArgumentException("Mojang side must not be null");
        }
    }
}
