package io.sculk.patcher.io;

import io.sculk.patcher.mojang.DownloadDescriptor;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.StandardCopyOption;
import java.util.UUID;

public final class OfficialJarDownloader {
    private final HTTPResourceClient httpClient;
    private final SHA1Verifier sha1Verifier;
    private final WorkspacePathValidator pathValidator;

    public OfficialJarDownloader(
        final HTTPResourceClient httpClient,
        final SHA1Verifier sha1Verifier,
        final WorkspacePathValidator pathValidator
    ) {
        this.httpClient = httpClient;
        this.sha1Verifier = sha1Verifier;
        this.pathValidator = pathValidator;
    }

    public Path downloadVerified(final Path workspace, final DownloadDescriptor descriptor, final Path destination) throws IOException, InterruptedException {
        Path target = this.pathValidator.resolveInside(workspace, destination);
        Files.createDirectories(target.getParent());
        Path staged = this.pathValidator.resolveInside(
            workspace,
            target.resolveSibling(target.getFileName() + ".verified-" + UUID.randomUUID() + ".tmp")
        );
        Throwable primaryFailure = null;
        try {
            this.httpClient.downloadTo(descriptor.url(), staged);
            this.sha1Verifier.verify(staged, descriptor.sha1(), descriptor.size());
            moveReplacing(staged, target);
            this.sha1Verifier.verify(target, descriptor.sha1(), descriptor.size());
            return target;
        } catch (IOException | InterruptedException | RuntimeException failure) {
            primaryFailure = failure;
            throw failure;
        } finally {
            try {
                Files.deleteIfExists(staged);
            } catch (IOException cleanupFailure) {
                if (primaryFailure != null) {
                    primaryFailure.addSuppressed(cleanupFailure);
                } else {
                    throw cleanupFailure;
                }
            }
        }
    }

    private static void moveReplacing(final Path source, final Path target) throws IOException {
        try {
            Files.move(
                source,
                target,
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            );
        } catch (AtomicMoveNotSupportedException | UnsupportedOperationException exception) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
