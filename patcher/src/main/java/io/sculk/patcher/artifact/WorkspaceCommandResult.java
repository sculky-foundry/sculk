package io.sculk.patcher.artifact;

public record WorkspaceCommandResult<T>(T value, WorkspaceHygieneReport cleanupReport) {
}
