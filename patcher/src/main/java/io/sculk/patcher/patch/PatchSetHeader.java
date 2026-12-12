package io.sculk.patcher.patch;

import io.sculk.patcher.RuntimeComponent;
import io.sculk.patcher.RuntimeTarget;
import java.util.Locale;

public record PatchSetHeader(
    String minecraftVersion,
    String officialSourceVersion,
    RuntimeTarget target,
    RuntimeComponent component,
    String expectedOfficialJarSha1,
    String patchSetId,
    long expectedOfficialJarSize
) {
    public PatchSetHeader {
        if (officialSourceVersion == null || officialSourceVersion.isBlank()) {
            officialSourceVersion = minecraftVersion;
        }
        expectedOfficialJarSha1 = expectedOfficialJarSha1.toLowerCase(Locale.ROOT);
    }
}
