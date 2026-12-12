package io.sculk.patcher.io;

import io.sculk.patcher.PatcherException;
import java.io.IOException;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

public final class WorkspacePathValidator {
    public Path resolveInside(final Path workspace, final Path requestedPath) {
        Path workspaceRoot = workspace.toAbsolutePath().normalize();
        this.rejectLinkedWorkspaceRoot(workspaceRoot);
        Path resolved = this.resolveLexicallyInside(workspaceRoot, requestedPath);

        this.verifyExistingAncestorsStayInside(workspaceRoot, resolved, requestedPath);
        return resolved;
    }

    public Path revalidateForMutation(final Path workspace, final Path requestedPath) {
        Path workspaceRoot = workspace.toAbsolutePath().normalize();
        Path resolved = this.resolveInside(workspaceRoot, requestedPath);
        this.rejectLinkedSegments(workspaceRoot, resolved, false);
        this.verifyExistingAncestorsStayInside(workspaceRoot, resolved, requestedPath);
        return resolved;
    }

    public Path revalidateForDeletion(final Path workspace, final Path requestedPath) {
        Path workspaceRoot = workspace.toAbsolutePath().normalize();
        this.rejectLinkedWorkspaceRoot(workspaceRoot);
        Path resolved = this.resolveLexicallyInside(workspaceRoot, requestedPath);
        this.rejectLinkedSegments(workspaceRoot, resolved, true);
        Path existingFinal = Files.exists(resolved, LinkOption.NOFOLLOW_LINKS) ? resolved : null;
        boolean finalLink = existingFinal != null && this.isLinkLike(existingFinal);
        this.verifyExistingAncestorsStayInside(
            workspaceRoot,
            finalLink ? resolved.getParent() : resolved,
            requestedPath
        );
        return resolved;
    }

    private Path resolveLexicallyInside(final Path workspaceRoot, final Path requestedPath) {
        Path resolved = requestedPath.isAbsolute()
            ? requestedPath.toAbsolutePath().normalize()
            : workspaceRoot.resolve(requestedPath).normalize();
        if (!resolved.startsWith(workspaceRoot)) {
            throw new PatcherException("Path escapes the Sculk workspace: " + requestedPath);
        }
        return resolved;
    }

    private boolean isLinkLike(final Path path) {
        try {
            BasicFileAttributes attributes = Files.readAttributes(
                path,
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            return attributes.isSymbolicLink() || attributes.isOther();
        } catch (IOException exception) {
            throw new PatcherException("Failed to inspect Sculk deletion target: " + path, exception);
        }
    }

    private void rejectLinkedWorkspaceRoot(final Path workspaceRoot) {
        if (!Files.exists(workspaceRoot, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try {
            BasicFileAttributes attributes = Files.readAttributes(
                workspaceRoot,
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            if (!attributes.isDirectory() || attributes.isSymbolicLink() || attributes.isOther()) {
                throw new PatcherException("Sculk workspace root must be a real directory: " + workspaceRoot);
            }
        } catch (IOException exception) {
            throw new PatcherException("Failed to validate Sculk workspace root: " + workspaceRoot, exception);
        }
    }

    private void rejectLinkedSegments(
        final Path workspaceRoot,
        final Path resolved,
        final boolean allowFinalLink
    ) {
        Path current = workspaceRoot;
        Path relative = workspaceRoot.relativize(resolved);
        for (int index = 0; index < relative.getNameCount(); index++) {
            current = current.resolve(relative.getName(index));
            if (!Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
                return;
            }
            boolean finalSegment = index == relative.getNameCount() - 1;
            try {
                BasicFileAttributes attributes = Files.readAttributes(
                    current,
                    BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS
                );
                if (attributes.isSymbolicLink() || attributes.isOther()) {
                    if (allowFinalLink && finalSegment) {
                        return;
                    }
                    throw new PatcherException("Linked path is not permitted for a Sculk workspace mutation: " + current);
                }
                if (!finalSegment && !attributes.isDirectory()) {
                    throw new PatcherException("Non-directory path blocks a Sculk workspace mutation: " + current);
                }
            } catch (IOException exception) {
                throw new PatcherException("Failed to revalidate Sculk workspace mutation path: " + current, exception);
            }
        }
    }

    private void verifyExistingAncestorsStayInside(final Path workspaceRoot, final Path resolved, final Path requestedPath) {
        try {
            Path workspaceAnchor = this.nearestExistingAncestor(workspaceRoot);
            Path requestedAnchor = this.nearestExistingAncestor(resolved);
            if (workspaceAnchor == null || requestedAnchor == null) {
                return;
            }

            Path workspaceReal = workspaceAnchor.toRealPath();
            Path requestedReal = requestedAnchor.toRealPath();
            if (!requestedReal.startsWith(workspaceReal)) {
                throw new PatcherException("Path escapes the Sculk workspace through an existing link: " + requestedPath);
            }
        } catch (IOException exception) {
            throw new PatcherException("Failed to validate workspace path: " + requestedPath, exception);
        }
    }

    private Path nearestExistingAncestor(final Path path) {
        Path current = path;
        while (current != null && !Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
            current = current.getParent();
        }

        return current;
    }
}
