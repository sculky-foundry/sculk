package io.sculk.patcher.artifact;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.PatcherException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(10)
final class WorkspaceHygieneMainJUnitTest {
    @TempDir
    Path workspace;

    @Test
    void retainsOnlyExplicitRuntimeVersionsAndStillRemovesOperationResidue() throws Exception {
        Path retained = write(".generated/runtime/26.4/client/sculk-26.4-client.jar");
        Path stale = write(".generated/runtime/26.3/server/sculk-26.3-server.jar");
        Path temporary = write("_/orphan/client.jar");
        WorkspaceHygieneMain.main(new String[] {
            "--workspace", this.workspace.toString(), "--mode", "hygiene", "--apply",
            "--retain-runtime-version", "26.4"
        });
        assertTrue(Files.exists(retained));
        assertFalse(Files.exists(stale));
        assertFalse(Files.exists(temporary));
        assertFalse(Files.exists(this.workspace.resolve("_")));
        WorkspaceHygieneMain.main(new String[] {
            "--workspace", this.workspace.toString(), "--mode", "verify", "--retain-runtime-version", "26.4"
        });
        assertThrows(PatcherException.class, () -> WorkspaceHygieneMain.main(new String[] {
            "--workspace", this.workspace.toString(), "--mode", "verify"
        }));
    }

    @Test
    void explicitCleanupCannotRaceAnActiveCommand() throws Exception {
        Path active = write("_/sessions/current/client.jar");
        var manager = new WorkspaceArtifactManager(this.workspace, new io.sculk.patcher.io.WorkspacePathValidator());
        try (var lock = manager.acquireWorkspaceLock()) {
            assertThrows(PatcherException.class, () -> WorkspaceHygieneMain.main(new String[] {
                "--workspace", this.workspace.toString(), "--mode", "hygiene", "--apply"
            }));
            assertTrue(Files.exists(active));
        }
    }

    @Test
    void rejectsRetentionOutsideAnExactRuntimeVersionBeforeFilesystemMutation() throws Exception {
        Path retained = write(".generated/runtime/26.4/client/sculk-26.4-client.jar");
        assertThrows(PatcherException.class, () -> WorkspaceHygieneMain.main(new String[] {
            "--workspace", this.workspace.toString(), "--mode", "hygiene", "--apply",
            "--retain-runtime-version", "../../outside"
        }));
        assertTrue(Files.exists(retained));
    }

    private Path write(final String relative) throws Exception {
        Path path = this.workspace.resolve(relative);
        Files.createDirectories(path.getParent());
        Files.writeString(path, "synthetic test artefact");
        return path;
    }
}
