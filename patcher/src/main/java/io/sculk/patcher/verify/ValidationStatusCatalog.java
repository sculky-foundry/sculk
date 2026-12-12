package io.sculk.patcher.verify;

import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.manifest.UnsupportedVersionException;
import java.util.List;
import java.util.Optional;

public record ValidationStatusCatalog(List<ValidationStatusEntry> entries) {
    public ValidationStatusCatalog {
        entries = List.copyOf(entries);
    }

    public List<String> versions() {
        return this.entries.stream()
            .map(ValidationStatusEntry::version)
            .distinct()
            .toList();
    }

    public ValidationStatusEntry require(final String version, final RuntimeTarget target) {
        return this.find(version, target)
            .orElseThrow(() -> new UnsupportedVersionException("Missing Sculk validation status for " + version + " " + target.id()));
    }

    public Optional<ValidationStatusEntry> find(final String version, final RuntimeTarget target) {
        return this.entries.stream()
            .filter(entry -> version.equals(entry.version()) && target == entry.target())
            .findFirst();
    }
}
