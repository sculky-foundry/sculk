package io.sculk.patcher.patch;

public record RuntimeClassFileVersionVerificationResult(
    int archiveCount,
    long entryCount,
    long classCount,
    int maximumClassFileMajorVersion
) {
    public RuntimeClassFileVersionVerificationResult {
        if (archiveCount < 1 || entryCount < 0L || classCount < 0L || maximumClassFileMajorVersion < 0) {
            throw new IllegalArgumentException("Invalid runtime class-file verification result");
        }
    }
}
