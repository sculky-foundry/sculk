package io.sculk.patcher.artifact;

@FunctionalInterface
public interface CheckedArtifactAction<T> {
    T run(OfficialArtifactSession session) throws Exception;
}
