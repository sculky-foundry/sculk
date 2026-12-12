package io.sculk.patcher.io;

import io.sculk.patcher.PatcherException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;

public final class DirectoryTreeSHA256Hasher {
    private static final int BUFFER_SIZE = 16 * 1024;

    public String sha256(final Path directory) {
        Path root = directory.toAbsolutePath().normalize();
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            throw new PatcherException("Cannot hash missing directory tree: " + root);
        }

        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            List<Path> entries;
            try (Stream<Path> paths = Files.walk(root)) {
                entries = paths
                    .filter(path -> !path.equals(root))
                    .sorted(Comparator.comparing(path -> portableRelativePath(root, path)))
                    .toList();
            }

            for (Path entry : entries) {
                BasicFileAttributes attributes = Files.readAttributes(
                    entry,
                    BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS
                );
                if (attributes.isSymbolicLink() || attributes.isOther()) {
                    throw new PatcherException(
                        "Directory tree contains an unsupported entry: " + entry
                    );
                }

                digest.update(attributes.isDirectory() ? (byte) 'D' : (byte) 'F');
                updateBytes(digest, portableRelativePath(root, entry).getBytes(StandardCharsets.UTF_8));
                if (attributes.isRegularFile()) {
                    digest.update(ByteBuffer.allocate(Long.BYTES).putLong(attributes.size()).array());
                    long readTotal = 0L;
                    byte[] buffer = new byte[BUFFER_SIZE];
                    try (InputStream input = Files.newInputStream(entry)) {
                        int read;
                        while ((read = input.read(buffer)) != -1) {
                            if (read == 0) {
                                continue;
                            }
                            digest.update(buffer, 0, read);
                            readTotal += read;
                        }
                    }
                    if (readTotal != attributes.size()) {
                        throw new PatcherException(
                            "Directory tree changed while hashing: " + entry
                        );
                    }
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (IOException | NoSuchAlgorithmException exception) {
            throw new PatcherException("Failed to calculate directory SHA-256 for " + root, exception);
        }
    }

    private static String portableRelativePath(final Path root, final Path entry) {
        return root.relativize(entry).toString().replace('\\', '/');
    }

    private static void updateBytes(final MessageDigest digest, final byte[] bytes) {
        digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
        digest.update(bytes);
    }
}
