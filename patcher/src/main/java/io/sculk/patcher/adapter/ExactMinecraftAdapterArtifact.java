package io.sculk.patcher.adapter;

import io.sculk.patcher.PatcherException;
import java.util.Locale;

public record ExactMinecraftAdapterArtifact(
    String patchSetId,
    String expectedOfficialJarSha1,
    long expectedOfficialJarSize
) {
    public ExactMinecraftAdapterArtifact {
        if (patchSetId == null || patchSetId.isBlank()) {
            throw new PatcherException("Exact adapter patch-set id must not be blank");
        }
        expectedOfficialJarSha1 = expectedOfficialJarSha1.toLowerCase(Locale.ROOT);
        if (!expectedOfficialJarSha1.matches("[0-9a-f]{40}")) {
            throw new PatcherException("Exact adapter official jar SHA-1 must be 40 hexadecimal characters");
        }
        if (expectedOfficialJarSize <= 0L) {
            throw new PatcherException("Exact adapter official jar size must be positive");
        }
    }
}
