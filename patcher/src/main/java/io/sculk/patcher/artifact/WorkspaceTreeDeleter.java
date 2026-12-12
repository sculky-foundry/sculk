package io.sculk.patcher.artifact;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.io.WorkspacePathValidator;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

final class WorkspaceTreeDeleter {
    private final Path workspace;
    private final WorkspacePathValidator pathValidator;

    WorkspaceTreeDeleter(final Path workspace, final WorkspacePathValidator pathValidator) {
        this.workspace = workspace.toAbsolutePath().normalize();
        this.pathValidator = pathValidator;
    }

    void deleteOwnedTree(final Path boundary, final Path target) {
        Path checkedBoundary = this.pathValidator.revalidateForMutation(this.workspace, boundary);
        Path checkedTarget = this.pathValidator.resolveInside(checkedBoundary, target);
        if (checkedTarget.equals(this.workspace)) {
            throw new PatcherException("Refusing to delete the Sculk workspace root");
        }
        if (!Files.exists(checkedTarget, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }

        Path parent = checkedTarget.getParent();
        Path name = checkedTarget.getFileName();
        this.pathValidator.revalidateForMutation(this.workspace, parent);
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(parent)) {
            if (stream instanceof SecureDirectoryStream<?> secureStream) {
                @SuppressWarnings("unchecked")
                SecureDirectoryStream<Path> secureParent = (SecureDirectoryStream<Path>) secureStream;
                this.deleteSecurely(secureParent, name);
                return;
            }
        } catch (IOException exception) {
            throw new PatcherException("Failed to securely remove owned Sculk artefact path " + checkedTarget, exception);
        }

        this.deleteWithRevalidation(checkedBoundary, checkedTarget);
    }

    private void deleteSecurely(final SecureDirectoryStream<Path> parent, final Path name) throws IOException {
        BasicFileAttributeView view = parent.getFileAttributeView(
            name,
            BasicFileAttributeView.class,
            LinkOption.NOFOLLOW_LINKS
        );
        if (view == null) {
            throw new IOException("Secure directory provider did not expose basic attributes for " + name);
        }
        BasicFileAttributes attributes;
        try {
            attributes = view.readAttributes();
        } catch (java.nio.file.NoSuchFileException ignored) {
            return;
        }
        if (!attributes.isDirectory() || attributes.isSymbolicLink() || attributes.isOther()) {
            parent.deleteFile(name);
            return;
        }

        try (SecureDirectoryStream<Path> child = parent.newDirectoryStream(name, LinkOption.NOFOLLOW_LINKS)) {
            List<Path> children = new ArrayList<>();
            for (Path entry : child) {
                children.add(entry.getFileName());
            }
            children.sort(Comparator.comparing(Path::toString));
            for (Path entry : children) {
                this.deleteSecurely(child, entry);
            }
        }
        parent.deleteDirectory(name);
    }

    private void deleteWithRevalidation(final Path boundary, final Path target) {
        try (Stream<Path> paths = Files.walk(target)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Path lexicalPath = path.toAbsolutePath().normalize();
                if (!lexicalPath.startsWith(boundary)) {
                    throw new PatcherException("Owned deletion path escaped its validated boundary: " + lexicalPath);
                }
                Path checked = this.pathValidator.revalidateForDeletion(this.workspace, lexicalPath);
                Files.deleteIfExists(checked);
            }
        } catch (IOException exception) {
            throw new PatcherException("Failed to remove owned Sculk artefact path " + target, exception);
        }
    }
}
