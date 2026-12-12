package io.sculk.patcher.server;

import java.nio.file.Path;

public record ServerInstallResult(
    String minecraftVersion,
    Path serverDirectory,
    Path runtimeJar,
    String runtimeSHA256,
    Path installManifest,
    String transactionID,
    boolean atomicPublication,
    boolean existingEulaPreserved
) {
    public String describe() {
        return """
            Sculk server install
            version=%s
            target=server
            serverDirectory=%s
            runtimeJar=%s
            runtimeSha256=%s
            installManifest=%s
            transactionId=%s
            atomicPublication=%s
            existingEulaPreserved=%s
            writes=true
            """.formatted(
            this.minecraftVersion,
            this.serverDirectory,
            this.runtimeJar,
            this.runtimeSHA256,
            this.installManifest,
            this.transactionID,
            this.atomicPublication,
            this.existingEulaPreserved
        );
    }
}
