package io.sculk.patcher.artifact;

public enum ArtifactRetentionPolicy {
    /** No new output from this command; earlier verified outputs retain their ownership. */
    KEEP_NO_LOCAL_OUTPUT,
    KEEP_REQUESTED_RUNTIME_OUTPUT,
    KEEP_EXPLICIT_DEBUG_EVIDENCE
}
