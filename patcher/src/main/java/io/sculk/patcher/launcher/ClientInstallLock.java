package io.sculk.patcher.launcher;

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

final class ClientInstallLock implements AutoCloseable {
    private static final String LOCK_FILE_NAME = ".sculk-client-install.lock";

    private final FileChannel channel;
    private final FileLock lock;

    private ClientInstallLock(final FileChannel channel, final FileLock lock) {
        this.channel = channel;
        this.lock = lock;
    }

    static ClientInstallLock acquire(final Path minecraftDirectory) {
        Path root = minecraftDirectory.toAbsolutePath().normalize();
        try {
            if (Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
                requireSafeDirectory(root);
            } else {
                Files.createDirectories(root);
                requireSafeDirectory(root);
            }
            Path lockPath = path(root);
            rejectUnsafeExistingLock(lockPath);
            FileChannel channel = FileChannel.open(
                lockPath,
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS
            );
            try {
                requireSafeRegularFile(lockPath);
                FileLock lock;
                try {
                    lock = channel.tryLock();
                } catch (OverlappingFileLockException exception) {
                    lock = null;
                }
                if (lock == null) {
                    throw new PatcherException(
                        "Another Sculk process holds the client installation lock: " + root
                    );
                }
                return new ClientInstallLock(channel, lock);
            } catch (Throwable failure) {
                try {
                    channel.close();
                } catch (Throwable closeFailure) {
                    failure.addSuppressed(closeFailure);
                }
                throw SculkFailurePolicy.propagate(
                    failure,
                    "Failed to acquire Sculk client installation lock"
                );
            }
        } catch (PatcherException exception) {
            throw exception;
        } catch (IOException exception) {
            throw new PatcherException("Failed to acquire Sculk client installation lock", exception);
        }
    }

    static Path path(final Path minecraftDirectory) {
        Path root = minecraftDirectory.toAbsolutePath().normalize();
        Path lockPath = root.resolve(LOCK_FILE_NAME).normalize();
        if (!root.equals(lockPath.getParent())) {
            throw new PatcherException("Unsafe Sculk client installation lock path: " + lockPath);
        }
        return lockPath;
    }

    private static void rejectUnsafeExistingLock(final Path path) {
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            requireSafeRegularFile(path);
        }
    }

    private static void requireSafeDirectory(final Path path) {
        BasicFileAttributes attributes = attributes(path, "client installation destination");
        if (!attributes.isDirectory() || attributes.isSymbolicLink() || attributes.isOther()) {
            throw new PatcherException(
                "Sculk client installation destination is not an owned directory: " + path
            );
        }
    }

    private static void requireSafeRegularFile(final Path path) {
        BasicFileAttributes attributes = attributes(path, "client installation lock");
        if (!attributes.isRegularFile() || attributes.isSymbolicLink() || attributes.isOther()) {
            throw new PatcherException(
                "Sculk client installation lock is not an owned regular file: " + path
            );
        }
    }

    private static BasicFileAttributes attributes(final Path path, final String description) {
        try {
            return Files.readAttributes(
                path,
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
        } catch (IOException exception) {
            throw new PatcherException("Failed to validate Sculk " + description, exception);
        }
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
                "Failed to release Sculk client installation lock"
            );
        }
    }
}
