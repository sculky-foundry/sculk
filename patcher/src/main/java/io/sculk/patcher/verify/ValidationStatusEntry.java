package io.sculk.patcher.verify;

import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.release.ReleaseStatus;
import java.util.Optional;

public record ValidationStatusEntry(
    String version,
    RuntimeTarget target,
    ReleaseStatus status,
    Optional<String> evidenceIdentitySHA256,
    boolean preview,
    String officialSourceVersion
) {
    public ValidationStatusEntry {
        if (version == null || version.isBlank()
            || status == null
            || officialSourceVersion == null || officialSourceVersion.isBlank()) {
            throw new IllegalArgumentException("Invalid validation status identity");
        }
        evidenceIdentitySHA256 = evidenceIdentitySHA256 == null
            ? Optional.empty()
            : evidenceIdentitySHA256;
        evidenceIdentitySHA256.ifPresent(identity -> {
            if (!identity.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("Invalid validation evidence identity");
            }
        });
        if (status.isAtLeast(ReleaseStatus.BUILDS) && evidenceIdentitySHA256.isEmpty()) {
            throw new IllegalArgumentException(
                "Status " + status.id() + " requires content-addressed validation evidence"
            );
        }
    }
}
