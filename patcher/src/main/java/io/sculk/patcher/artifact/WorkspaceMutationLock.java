package io.sculk.patcher.artifact;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.SculkFailurePolicy;
import io.sculk.patcher.io.WorkspacePathValidator;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

final class WorkspaceMutationLock implements AutoCloseable {
    private static final Path LOCK_PATH = Path.of("build", "locks", "sculk", "workspace-artifacts.lock");

    private final Path path;
    private final FileChannel channel;
    private final FileLock lock;

    private WorkspaceMutationLock(final Path path, final FileChannel channel, final FileLock lock) {
        this.path = path;
        this.channel = channel;
        this.lock = lock;
    }

    static WorkspaceMutationLock acquire(final Path workspace, final WorkspacePathValidator pathValidator) {
        Path lockPath = pathValidator.resolveInside(workspace, LOCK_PATH);
        FileChannel channel = null;
        try {
            pathValidator.revalidateForMutation(workspace, workspace);
            Files.createDirectories(lockPath.getParent());
            pathValidator.revalidateForMutation(workspace, lockPath.getParent());
            pathValidator.revalidateForMutation(workspace, lockPath);
            channel = FileChannel.open(
                lockPath,
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,
                java.nio.file.LinkOption.NOFOLLOW_LINKS
            );
            pathValidator.revalidateForMutation(workspace, lockPath);
            FileLock lock = channel.tryLock();
            if (lock == null) {
                throw new PatcherException("Another Sculk artefact command owns the workspace lock: " + lockPath);
            }
            return new WorkspaceMutationLock(lockPath, channel, lock);
        } catch (OverlappingFileLockException exception) {
            closeAfterAcquireFailure(channel, exception);
            throw new PatcherException("Another Sculk artefact command owns the workspace lock: " + lockPath, exception);
        } catch (IOException | RuntimeException | Error failure) {
            closeAfterAcquireFailure(channel, failure);
            throw SculkFailurePolicy.propagate(failure, "Failed to acquire Sculk workspace mutation lock " + lockPath);
        }
    }

    @Override
    public void close() {
        Throwable primary = null;
        try {
            this.lock.release();
        } catch (Throwable failure) {
            primary = failure;
        }
        try {
            this.channel.close();
        } catch (Throwable failure) {
            primary = SculkFailurePolicy.attach(primary, failure);
        }
        if (primary != null) {
            throw SculkFailurePolicy.propagate(primary, "Failed to release Sculk workspace mutation lock " + this.path);
        }
    }

    private static void closeAfterAcquireFailure(final FileChannel channel, final Throwable primary) {
        if (channel == null) {
            return;
        }
        try {
            channel.close();
        } catch (Throwable cleanupFailure) {
            SculkFailurePolicy.attach(primary, cleanupFailure);
        }
    }
}
