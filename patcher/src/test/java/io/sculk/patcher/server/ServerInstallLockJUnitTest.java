package io.sculk.patcher.server;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.PatcherException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Locale;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Tag("unit")
@Timeout(30)
final class ServerInstallLockJUnitTest {
    @TempDir
    Path root;

    @Test
    void lockFilePersistsAfterReleaseAndCanBeReacquired() throws Exception {
        Path destination = this.destination();
        Files.createDirectories(destination.getParent());
        Path lockPath = ServerInstallLock.sibling(destination, ".sculk-install.lock");

        try (ServerInstallLock ignored = ServerInstallLock.acquire(destination)) {
            assertTrue(Files.isRegularFile(lockPath));
        }

        assertTrue(
            Files.isRegularFile(lockPath),
            "server coordination lockfile must remain persistent after release"
        );

        try (ServerInstallLock ignored = ServerInstallLock.acquire(destination)) {
            assertTrue(Files.isRegularFile(lockPath));
        }

        assertTrue(Files.isRegularFile(lockPath));
    }

    @Test
    void concurrentAcquisitionFailsClosed() throws Exception {
        Path destination = this.destination();
        Files.createDirectories(destination.getParent());

        try (ServerInstallLock ignored = ServerInstallLock.acquire(destination)) {
            assertThrows(
                PatcherException.class,
                () -> ServerInstallLock.acquire(destination)
            );
        }
    }

    @Test
    void nonRegularExistingLockFailsClosed() throws Exception {
        Path destination = this.destination();
        Files.createDirectories(destination.getParent());
        Path lockPath = ServerInstallLock.sibling(destination, ".sculk-install.lock");
        Files.createDirectories(lockPath);

        assertThrows(
            PatcherException.class,
            () -> ServerInstallLock.acquire(destination)
        );
    }

    @Test
    void persistentPathPreventsOldInodeNewInodeSplitBrainOnPosix() throws Exception {
        Assumptions.assumeFalse(
            System.getProperty("os.name", "")
                .toLowerCase(Locale.ROOT)
                .contains("win"),
            "POSIX inode replacement regression is not meaningful on Windows"
        );

        Path destination = this.destination();
        Files.createDirectories(destination.getParent());
        Path lockPath = ServerInstallLock.sibling(destination, ".sculk-install.lock");

        FileChannel secondChannel = null;
        FileLock secondLock = null;
        try {
            try (ServerInstallLock first = ServerInstallLock.acquire(destination)) {
                secondChannel = FileChannel.open(
                    lockPath,
                    StandardOpenOption.WRITE
                );
            }

            assertTrue(
                Files.isRegularFile(lockPath),
                "closing the first lock must not unlink the persistent coordination file"
            );

            try {
                secondLock = secondChannel.tryLock();
            } catch (OverlappingFileLockException exception) {
                throw new AssertionError(
                    "second channel should acquire the released persistent lock",
                    exception
                );
            }
            assertTrue(secondLock != null);

            assertThrows(
                PatcherException.class,
                () -> ServerInstallLock.acquire(destination),
                "a third acquirer must observe the same locked persistent inode"
            );
        } finally {
            if (secondLock != null && secondLock.isValid()) {
                secondLock.release();
            }
            if (secondChannel != null) {
                secondChannel.close();
            }
        }
    }

    private Path destination() {
        return this.root.resolve(Path.of("server", "sculk-26.2-server"));
    }
}
