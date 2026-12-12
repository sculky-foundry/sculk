package io.sculk.overlay.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class SculkServerStartupBootstrapJUnitTest {
    @TempDir
    Path workDirectory;

    @Test
    void canonicalEulaNeverCreatesVanillaLowercaseFile() throws Exception {
        assertFalse(SculkServerStartupBootstrap.normalizeEulaFile(this.workDirectory));
        assertEquals("EULA=FALSE\n", Files.readString(this.workDirectory.resolve("EULA.md")));
        assertFalse(Files.exists(this.workDirectory.resolve("eula.txt")));

        Files.writeString(this.workDirectory.resolve("EULA.md"), "eula=true\n");

        assertTrue(SculkServerStartupBootstrap.normalizeEulaFile(this.workDirectory));
        assertEquals("EULA=TRUE\n", Files.readString(this.workDirectory.resolve("EULA.md")));
        assertFalse(Files.exists(this.workDirectory.resolve("eula.txt")));
    }

    @Test
    void invalidEulaContentFailsClosedWithoutCreatingVanillaFile() throws Exception {
        Files.writeString(this.workDirectory.resolve("EULA.md"), "accepted=yes\n");

        assertThrows(
            IllegalStateException.class,
            () -> SculkServerStartupBootstrap.normalizeEulaFile(this.workDirectory)
        );
        assertFalse(Files.exists(this.workDirectory.resolve("eula.txt")));
    }
}
