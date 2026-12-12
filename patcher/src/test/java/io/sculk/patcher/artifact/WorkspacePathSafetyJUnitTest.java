package io.sculk.patcher.artifact;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.io.WorkspacePathValidator;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class WorkspacePathSafetyJUnitTest {
    @TempDir
    Path tempRoot;

    @Test
    void rejectsASymlinkedWorkspaceRoot() throws Exception {
        Path outside = Files.createDirectories(this.tempRoot.resolve("outside-root"));
        Path workspaceLink = this.tempRoot.resolve("workspace-link");
        createSymbolicLinkOrSkip(workspaceLink, outside);

        assertThrows(
            PatcherException.class,
            () -> new WorkspaceArtifactManager(workspaceLink, new WorkspacePathValidator())
        );
    }

    @Test
    void detectsAdversarialIntermediateDirectoryReplacementBeforeMutation() throws Exception {
        Path workspace = Files.createDirectories(this.tempRoot.resolve("replacement-workspace"));
        Path target = Files.createDirectories(workspace.resolve("_").resolve("transactions").resolve("session"));
        Path outside = Files.createDirectories(this.tempRoot.resolve("replacement-outside"));
        Path outsideTarget = Files.createDirectories(outside.resolve("transactions").resolve("session"));
        Path sentinel = Files.writeString(outsideTarget.resolve("sentinel.txt"), "keep");
        WorkspacePathValidator validator = new WorkspacePathValidator();
        validator.revalidateForMutation(workspace, target);

        Files.move(workspace.resolve("_"), workspace.resolve("_-original"));
        createSymbolicLinkOrSkip(workspace.resolve("_"), outside);

        assertThrows(PatcherException.class, () -> validator.revalidateForMutation(workspace, target));
        assertThrows(
            PatcherException.class,
            () -> new WorkspaceTreeDeleter(workspace, validator).deleteOwnedTree(workspace, target)
        );
        assertTrue(Files.isRegularFile(sentinel));
    }

    @Test
    void workspaceMutationLockFailsClosedInsteadOfWaitingForAnotherOwner() throws Exception {
        Path workspace = Files.createDirectories(this.tempRoot.resolve("lock-workspace"));
        WorkspacePathValidator validator = new WorkspacePathValidator();

        try (WorkspaceMutationLock ignored = WorkspaceMutationLock.acquire(workspace, validator)) {
            assertThrows(PatcherException.class, () -> WorkspaceMutationLock.acquire(workspace, validator));
        }
        assertDoesNotThrow(() -> {
            try (WorkspaceMutationLock ignored = WorkspaceMutationLock.acquire(workspace, validator)) {
                // The prior owner released the bounded command-wide lock.
            }
        });
    }

    @Test
    void treeDeletionRemovesALinkWithoutFollowingIt() throws Exception {
        Path workspace = Files.createDirectories(this.tempRoot.resolve("delete-workspace"));
        Path session = Files.createDirectories(workspace.resolve("_").resolve("transactions").resolve("session"));
        Path outside = Files.createDirectories(this.tempRoot.resolve("delete-outside"));
        Path sentinel = Files.writeString(outside.resolve("sentinel.txt"), "keep");
        createSymbolicLinkOrSkip(session.resolve("outside-link"), outside);

        new WorkspaceTreeDeleter(workspace, new WorkspacePathValidator()).deleteOwnedTree(workspace, session);

        assertTrue(Files.notExists(session));
        assertTrue(Files.isRegularFile(sentinel));
    }

    private static void createSymbolicLinkOrSkip(final Path link, final Path target) {
        try {
            Files.createSymbolicLink(link, target);
        } catch (IOException | UnsupportedOperationException | SecurityException unavailable) {
            Assumptions.assumeTrue(false, "Symbolic links are unavailable: " + unavailable.getMessage());
        }
    }
}
