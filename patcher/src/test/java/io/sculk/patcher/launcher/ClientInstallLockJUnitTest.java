package io.sculk.patcher.launcher;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.PatcherException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Tag("unit")
@Timeout(30)
final class ClientInstallLockJUnitTest {
    @TempDir
    Path root;

    @Test
    void lockFilePersistsAfterReleaseAndCanBeReacquired() throws Exception {
        Path minecraft = this.root.resolve(".minecraft");
        Path lockPath = ClientInstallLock.path(minecraft);

        try (ClientInstallLock ignored = ClientInstallLock.acquire(minecraft)) {
            assertTrue(Files.isRegularFile(lockPath));
        }

        assertTrue(Files.isRegularFile(lockPath));

        try (ClientInstallLock ignored = ClientInstallLock.acquire(minecraft)) {
            assertTrue(Files.isRegularFile(lockPath));
        }

        assertTrue(Files.isRegularFile(lockPath));
    }

    @Test
    void concurrentAcquisitionFailsClosed() {
        Path minecraft = this.root.resolve(".minecraft");

        try (ClientInstallLock ignored = ClientInstallLock.acquire(minecraft)) {
            assertThrows(
                PatcherException.class,
                () -> ClientInstallLock.acquire(minecraft)
            );
        }
    }

    @Test
    void unsafeExistingLockDirectoryFailsClosed() throws Exception {
        Path minecraft = this.root.resolve(".minecraft");
        Files.createDirectories(minecraft);
        Files.createDirectory(ClientInstallLock.path(minecraft));

        assertThrows(
            PatcherException.class,
            () -> ClientInstallLock.acquire(minecraft)
        );
    }

    @Test
    void missingMinecraftDirectoryIsCreatedOnlyForTheOwnedLockRoot() throws Exception {
        Path minecraft = this.root.resolve(Path.of("nested", ".minecraft"));

        try (ClientInstallLock ignored = ClientInstallLock.acquire(minecraft)) {
            assertTrue(Files.isDirectory(minecraft));
            assertTrue(Files.isRegularFile(ClientInstallLock.path(minecraft)));
        }
    }
}
