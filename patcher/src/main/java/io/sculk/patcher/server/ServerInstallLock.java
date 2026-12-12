package io.sculk.patcher.server;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.SculkFailurePolicy;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;

final class ServerInstallLock implements AutoCloseable {
    private final FileChannel channel;
    private final FileLock lock;

    private ServerInstallLock(
        final FileChannel channel,
        final FileLock lock
    ) {
        this.channel = channel;
        this.lock = lock;
    }

    static ServerInstallLock acquire(final Path serverDirectory) {
        Path path = sibling(serverDirectory, ".sculk-install.lock");
        try {
            rejectLinkedExistingLock(path);
            FileChannel channel = FileChannel.open(
                path,
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS
            );
            FileLock lock;
            try {
                lock = channel.tryLock();
            } catch (OverlappingFileLockException exception) {
                lock = null;
            }
            if (lock == null) {
                channel.close();
                throw new PatcherException(
                    "Another Sculk process holds the server installation lock: " + serverDirectory
                );
            }
            return new ServerInstallLock(channel, lock);
        } catch (IOException exception) {
            throw new PatcherException("Failed to acquire Sculk server installation lock", exception);
        }
    }

    private static void rejectLinkedExistingLock(final Path path) {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try {
            BasicFileAttributes attributes = Files.readAttributes(
                path,
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            if (!attributes.isRegularFile() || attributes.isSymbolicLink() || attributes.isOther()) {
                throw new PatcherException("Sculk server installation lock is not an owned regular file: " + path);
            }
        } catch (java.nio.file.NoSuchFileException ignored) {
            // The lock was removed between inspection and open; FileChannel creates a fresh lock file.
        } catch (PatcherException exception) {
            throw exception;
        } catch (IOException | UnsupportedOperationException | IllegalArgumentException exception) {
            throw new PatcherException("Failed to validate Sculk server installation lock", exception);
        }
    }

    static Path sibling(final Path serverDirectory, final String suffix) {
        Path target = serverDirectory.toAbsolutePath().normalize();
        return target.getParent().resolve("." + target.getFileName() + suffix);
    }

    @Override
    public void close() {
        Throwable failure = null;
        try {
            this.lock.release();
        } catch (Throwable caught) {
            failure = caught;
        }
        try {
            this.channel.close();
        } catch (Throwable caught) {
            failure = SculkFailurePolicy.attach(failure, caught);
        }
        if (failure != null) {
            throw SculkFailurePolicy.propagate(
                failure,
                "Failed to release Sculk server installation lock"
            );
        }
    }
}
