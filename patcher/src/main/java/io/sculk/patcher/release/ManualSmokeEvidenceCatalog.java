package io.sculk.patcher.release;

import io.sculk.patcher.RuntimeTarget;
import java.util.List;
import java.util.Optional;

public record ManualSmokeEvidenceCatalog(List<ManualSmokeEvidence> evidence) {
    public ManualSmokeEvidenceCatalog {
        evidence = List.copyOf(evidence);
    }

    public Optional<ManualSmokeEvidence> find(
        final String minecraftVersion,
        final RuntimeTarget target
    ) {
        List<ManualSmokeEvidence> matches = this.evidence.stream()
            .filter(entry -> minecraftVersion.equals(entry.minecraftVersion()))
            .filter(entry -> target == entry.target())
            .toList();
        return matches.size() == 1 ? Optional.of(matches.getFirst()) : Optional.empty();
    }

    public Optional<ManualSmokeEvidence> findExact(
        final String sculkVersion, final String evidenceIdentitySHA256, final String minecraftVersion,
        final RuntimeTarget target, final String runtimeSHA256, final String platform
    ) {
        return new ManualSmokeEvidenceCatalog(this.evidence.stream()
            .filter(entry -> platform.equals(entry.platform())).toList())
            .findExact(sculkVersion, evidenceIdentitySHA256, minecraftVersion, target, runtimeSHA256);
    }

    public Optional<ManualSmokeEvidence> findExact(
        final String sculkVersion,
        final String evidenceIdentitySHA256,
        final String minecraftVersion,
        final RuntimeTarget target,
        final String runtimeSHA256
    ) {
        List<ManualSmokeEvidence> matches = this.evidence.stream()
            .filter(entry -> sculkVersion.equals(entry.sculkVersion()))
            .filter(entry -> evidenceIdentitySHA256.equals(entry.evidenceIdentitySHA256()))
            .filter(entry -> minecraftVersion.equals(entry.minecraftVersion()))
            .filter(entry -> target == entry.target())
            .filter(entry -> runtimeSHA256.equals(entry.runtimeSHA256()))
            .toList();
        return matches.size() == 1 ? Optional.of(matches.getFirst()) : Optional.empty();
    }
}
