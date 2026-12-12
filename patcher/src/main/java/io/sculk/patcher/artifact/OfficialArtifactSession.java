package io.sculk.patcher.artifact;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeSide;
import io.sculk.patcher.SculkFailurePolicy;
import io.sculk.patcher.io.OfficialJarDownloader;
import io.sculk.patcher.io.SHA1Verifier;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.mojang.DownloadDescriptor;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class OfficialArtifactSession implements AutoCloseable {
    private final WorkspaceArtifactManager manager;
    private final Path sessionRoot;
    private final OfficialJarDownloader downloader;
    private final SHA1Verifier verifier;
    private final WorkspacePathValidator pathValidator;
    private final Map<OfficialArtifactKey, OfficialArtifactLease> leases = new LinkedHashMap<>();
    private final Map<Path, DownloadDescriptor> verificationLibraries = new LinkedHashMap<>();
    private final List<Path> supersededSnapshots = new ArrayList<>();
    private final FileChannel leaseChannel;
    private final FileLock leaseLock;
    private boolean closed;
    private int acquisitionCount;

    OfficialArtifactSession(
        final WorkspaceArtifactManager manager,
        final Path sessionRoot,
        final OfficialJarDownloader downloader,
        final SHA1Verifier verifier,
        final WorkspacePathValidator pathValidator
    ) {
        this.manager = manager;
        this.sessionRoot = sessionRoot;
        this.downloader = downloader;
        this.verifier = verifier;
        this.pathValidator = pathValidator;
        LeaseHandle leaseHandle = this.openLease();
        this.leaseChannel = leaseHandle.channel();
        this.leaseLock = leaseHandle.lock();
    }

    private LeaseHandle openLease() {
        FileChannel channel = null;
        try {
            this.pathValidator.revalidateForMutation(this.manager.workspace(), this.sessionRoot.getParent());
            Files.createDirectories(this.sessionRoot);
            this.pathValidator.revalidateForMutation(this.manager.workspace(), this.sessionRoot);
            Path leaseFile = this.pathValidator.resolveInside(this.sessionRoot, Path.of(".lease"));
            this.pathValidator.revalidateForMutation(this.manager.workspace(), leaseFile);
            channel = FileChannel.open(
                leaseFile,
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,
                java.nio.file.LinkOption.NOFOLLOW_LINKS
            );
            this.pathValidator.revalidateForMutation(this.manager.workspace(), leaseFile);
            return new LeaseHandle(channel, channel.lock());
        } catch (Throwable failure) {
            if (channel != null) {
                try {
                    channel.close();
                } catch (Throwable cleanupFailure) {
                    SculkFailurePolicy.attach(failure, cleanupFailure);
                }
            }
            try {
                this.manager.deleteSession(this.sessionRoot);
            } catch (Throwable cleanupFailure) {
                SculkFailurePolicy.attach(failure, cleanupFailure);
            }
            throw SculkFailurePolicy.propagate(
                failure,
                "Failed to open Sculk official-artefact session"
            );
        }
    }

    public Path acquire(
        final String officialSourceVersion,
        final RuntimeSide mojangSide,
        final DownloadDescriptor descriptor
    ) {
        this.requireOpen();
        OfficialArtifactKey key = new OfficialArtifactKey(officialSourceVersion, mojangSide);
        OfficialArtifactLease existing = this.leases.get(key);
        if (existing != null) {
            this.requireSameDescriptor(existing, descriptor);
            this.verifier.verify(existing.path(), descriptor.sha1(), descriptor.size());
            return existing.path();
        }

        Path target = this.pathValidator.resolveInside(
            this.sessionRoot,
            Path.of("official", sanitizeVersion(officialSourceVersion), mojangSide.id() + ".jar")
        );
        try {
            Path downloaded = this.downloader.downloadVerified(this.manager.workspace(), descriptor, target);
            this.verifier.verify(downloaded, descriptor.sha1(), descriptor.size());
            OfficialArtifactLease lease = new OfficialArtifactLease(
                key,
                downloaded,
                descriptor.sha1().toLowerCase(Locale.ROOT),
                descriptor.size()
            );
            this.leases.put(key, lease);
            this.acquisitionCount++;
            this.supersededSnapshots.addAll(this.manager.pruneSupersededSnapshots(
                this.pathValidator.resolveInside(this.manager.workspace(), Path.of(".cache", "mojang")),
                officialSourceVersion,
                this.leases.values().stream().map(OfficialArtifactLease::path).collect(java.util.stream.Collectors.toSet()),
                true
            ));
            return downloaded;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new PatcherException("Interrupted while acquiring official " + mojangSide.id() + " jar", exception);
        } catch (IOException exception) {
            throw new PatcherException("Failed to acquire official " + mojangSide.id() + " jar", exception);
        }
    }

    public Path requireAcquired(
        final String officialSourceVersion,
        final RuntimeSide mojangSide,
        final String expectedSHA1,
        final long expectedSize
    ) {
        this.requireOpen();
        OfficialArtifactKey key = new OfficialArtifactKey(officialSourceVersion, mojangSide);
        OfficialArtifactLease lease = this.leases.get(key);
        if (lease == null) {
            throw new PatcherException("Official artefact was not acquired in this session: " + key);
        }
        if (!lease.sha1().equals(expectedSHA1.toLowerCase(Locale.ROOT)) || lease.size() != expectedSize) {
            throw new PatcherException("Acquired official artefact does not match patch manifest: " + key);
        }
        this.verifier.verify(lease.path(), expectedSHA1, expectedSize);
        return lease.path();
    }

    public Path acquireVerificationLibrary(
        final String relativePath,
        final DownloadDescriptor descriptor
    ) {
        this.requireOpen();
        Path libraryRoot = this.pathValidator.resolveInside(
            this.sessionRoot,
            Path.of("verification-libraries")
        );
        Path target = this.pathValidator.resolveInside(
            libraryRoot,
            Path.of(relativePath.replace('/', java.io.File.separatorChar))
        );
        DownloadDescriptor existing = this.verificationLibraries.get(target);
        if (existing != null) {
            if (!existing.equals(descriptor)) {
                throw new PatcherException(
                    "Conflicting verification-library descriptor for " + relativePath
                );
            }
            this.verifier.verify(target, descriptor.sha1(), descriptor.size());
            return target;
        }
        try {
            Path downloaded = this.downloader.downloadVerified(
                this.manager.workspace(),
                descriptor,
                target
            );
            this.verifier.verify(downloaded, descriptor.sha1(), descriptor.size());
            this.verificationLibraries.put(target, descriptor);
            return downloaded;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new PatcherException(
                "Interrupted while acquiring verification library " + relativePath,
                exception
            );
        } catch (IOException exception) {
            throw new PatcherException(
                "Failed to acquire verification library " + relativePath,
                exception
            );
        }
    }

    public int acquisitionCount() {
        return this.acquisitionCount;
    }

    public List<OfficialArtifactLease> leases() {
        return List.copyOf(this.leases.values());
    }

    public Path sessionRoot() {
        return this.sessionRoot;
    }

    public List<Path> supersededSnapshots() {
        return List.copyOf(this.supersededSnapshots);
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }
        this.closed = true;
        Throwable primary = null;
        try {
            this.leaseLock.release();
        } catch (IOException exception) {
            primary = exception;
        }
        try {
            this.leaseChannel.close();
        } catch (IOException exception) {
            if (primary == null) {
                primary = exception;
            } else {
                primary.addSuppressed(exception);
            }
        }
        try {
            this.manager.deleteSession(this.sessionRoot);
        } catch (RuntimeException exception) {
            if (primary == null) {
                primary = exception;
            } else {
                primary.addSuppressed(exception);
            }
        }
        if (primary != null) {
            throw new PatcherException("Failed to close Sculk official-artefact session", primary);
        }
    }

    private void requireSameDescriptor(
        final OfficialArtifactLease existing,
        final DownloadDescriptor descriptor
    ) {
        if (!existing.sha1().equals(descriptor.sha1().toLowerCase(Locale.ROOT))
            || existing.size() != descriptor.size()) {
            throw new PatcherException("Conflicting official artefact descriptor for " + existing.key());
        }
    }

    private void requireOpen() {
        if (this.closed) {
            throw new PatcherException("Official artefact session is closed");
        }
    }

    private static String sanitizeVersion(final String version) {
        if (!version.matches("[A-Za-z0-9._-]+")) {
            throw new PatcherException("Unsafe official source version: " + version);
        }
        return version;
    }

    public record OfficialArtifactLease(
        OfficialArtifactKey key,
        Path path,
        String sha1,
        long size
    ) {
    }

    private record LeaseHandle(FileChannel channel, FileLock lock) {
    }
}
