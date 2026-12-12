package io.sculk.patcher.patch;

import io.sculk.patcher.RuntimeComponent;
import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.adapter.ExactMinecraftAdapter;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

public record PatchSetManifest(
    String minecraftVersion,
    RuntimeTarget target,
    RuntimeComponent component,
    String expectedOfficialJarSha1,
    String patchSetId,
    long expectedOfficialJarSize,
    List<PatchStep> steps,
    Optional<ExactMinecraftAdapter> exactAdapter
) {
    public PatchSetManifest {
        expectedOfficialJarSha1 = expectedOfficialJarSha1.toLowerCase(Locale.ROOT);
        steps = List.copyOf(steps);
        exactAdapter = exactAdapter == null ? Optional.empty() : exactAdapter;
        if (exactAdapter.isPresent()) {
            ExactMinecraftAdapter adapter = exactAdapter.orElseThrow();
            if (!adapter.identity().minecraftVersion().equals(minecraftVersion)
                || adapter.identity().target() != target
                || adapter.identity().component() != component
                || !adapter.artifact().expectedOfficialJarSha1().equals(expectedOfficialJarSha1)
                || !adapter.artifact().patchSetId().equals(patchSetId)
                || adapter.artifact().expectedOfficialJarSize() != expectedOfficialJarSize) {
                throw new IllegalArgumentException("Exact Minecraft adapter does not match patch-set manifest identity");
            }
        }
    }

    public PatchSetManifest(
        final String minecraftVersion,
        final RuntimeTarget target,
        final RuntimeComponent component,
        final String expectedOfficialJarSha1,
        final String patchSetId,
        final long expectedOfficialJarSize,
        final List<PatchStep> steps
    ) {
        this(
            minecraftVersion,
            target,
            component,
            expectedOfficialJarSha1,
            patchSetId,
            expectedOfficialJarSize,
            steps,
            Optional.empty()
        );
    }
}
