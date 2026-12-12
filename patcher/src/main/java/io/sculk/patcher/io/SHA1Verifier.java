package io.sculk.patcher.io;

import io.sculk.patcher.PatcherException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;

public final class SHA1Verifier {
    private static final int BUFFER_SIZE = 16 * 1024;

    public String sha1(final Path file) {
        try (InputStream input = Files.newInputStream(file)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            byte[] buffer = new byte[BUFFER_SIZE];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                digest.update(buffer, 0, read);
            }

            return HexFormat.of().formatHex(digest.digest());
        } catch (IOException | NoSuchAlgorithmException exception) {
            throw new PatcherException("Failed to calculate SHA-1 for " + file, exception);
        }
    }

    public void verify(final Path file, final String expectedSha1, final long expectedSize) {
        try {
            long actualSize = Files.size(file);
            if (actualSize != expectedSize) {
                throw new PatcherException("Size mismatch for " + file + ": expected " + expectedSize + ", got " + actualSize);
            }

            String actualSha1 = this.sha1(file);
            if (!actualSha1.equals(expectedSha1.toLowerCase(Locale.ROOT))) {
                throw new PatcherException("SHA-1 mismatch for " + file + ": expected " + expectedSha1 + ", got " + actualSha1);
            }
        } catch (IOException exception) {
            throw new PatcherException("Failed to verify downloaded file " + file, exception);
        }
    }
}
