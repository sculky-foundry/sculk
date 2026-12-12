package io.sculk.patcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.sculk.patcher.io.DirectoryTreeSHA256Hasher;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Tag("unit")
@Timeout(10)
final class DirectoryTreeSHA256HasherJUnitTest {
    @TempDir
    Path root;

    @Test
    void equivalentTreesHaveStableHashesIndependentOfCreationOrder() throws Exception {
        Path first = this.root.resolve("first");
        Path second = this.root.resolve("second");
        Files.createDirectories(first.resolve("empty"));
        Files.createDirectories(first.resolve("nested"));
        Files.writeString(first.resolve("nested/b.txt"), "two");
        Files.writeString(first.resolve("a.txt"), "one");

        Files.createDirectories(second.resolve("nested"));
        Files.writeString(second.resolve("a.txt"), "one");
        Files.writeString(second.resolve("nested/b.txt"), "two");
        Files.createDirectories(second.resolve("empty"));

        DirectoryTreeSHA256Hasher hasher = new DirectoryTreeSHA256Hasher();
        assertEquals(hasher.sha256(first), hasher.sha256(second));
        assertEquals(hasher.sha256(first), hasher.sha256(first));
    }

    @Test
    void contentPathsAndEmptyDirectoriesAffectTheHash() throws Exception {
        Path first = this.root.resolve("content-first");
        Path second = this.root.resolve("content-second");
        Files.createDirectories(first.resolve("empty"));
        Files.createDirectories(second.resolve("other-empty"));
        Files.writeString(first.resolve("value.txt"), "one");
        Files.writeString(second.resolve("value.txt"), "two");

        DirectoryTreeSHA256Hasher hasher = new DirectoryTreeSHA256Hasher();
        assertNotEquals(hasher.sha256(first), hasher.sha256(second));
    }

    @Test
    void missingTreeFailsClosed() {
        assertThrows(
            PatcherException.class,
            () -> new DirectoryTreeSHA256Hasher().sha256(this.root.resolve("missing"))
        );
    }
}
