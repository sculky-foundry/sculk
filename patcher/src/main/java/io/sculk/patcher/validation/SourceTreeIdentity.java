package io.sculk.patcher.validation;

import java.util.Optional;

public record SourceTreeIdentity(
    Optional<String> commitSHA,
    WorkingTreeState workingTreeState,
    String canonicalSourceSHA256
) {
    public SourceTreeIdentity {
        commitSHA = commitSHA == null ? Optional.empty() : commitSHA;
        if (commitSHA.isPresent() && !commitSHA.orElseThrow().matches("[0-9a-f]{40}")) {
            throw new IllegalArgumentException("Invalid source commit SHA");
        }
        if (workingTreeState == null
            || canonicalSourceSHA256 == null
            || !canonicalSourceSHA256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Invalid canonical source identity");
        }
        if ((commitSHA.isEmpty()) != (workingTreeState == WorkingTreeState.UNAVAILABLE)) {
            throw new IllegalArgumentException(
                "Git working-tree state must agree with source commit availability"
            );
        }
    }

    public boolean cleanCommit() {
        return this.commitSHA.isPresent() && this.workingTreeState == WorkingTreeState.CLEAN;
    }

    public enum WorkingTreeState {
        CLEAN("clean"),
        DIRTY("dirty"),
        UNAVAILABLE("unavailable");

        private final String id;

        WorkingTreeState(final String id) {
            this.id = id;
        }

        public String id() {
            return this.id;
        }
    }
}
