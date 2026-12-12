package io.sculk.patcher.patch;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.PatcherException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class CopyOwnedFileExactReplacementJUnitTest {
    @Test
    void replacesAnExistingEntryOnlyWhenItsExactSha256Matches(
        @TempDir final Path temporaryDirectory
    ) throws Exception {
        byte[] vanillaBytes = "vanilla-resource".getBytes(StandardCharsets.UTF_8);
        byte[] replacementBytes = "sculk-resource".getBytes(StandardCharsets.UTF_8);
        Path vanilla = Files.write(
            temporaryDirectory.resolve("vanilla.glsl"),
            vanillaBytes
        );
        Path replacement = Files.write(
            temporaryDirectory.resolve("replacement.glsl"),
            replacementBytes
        );
        Path unexpected = Files.writeString(
            temporaryDirectory.resolve("unexpected.glsl"),
            "unexpected-resource"
        );
        String target = "assets/minecraft/shaders/include/texture_sampling.glsl";
        Map<String, ArchiveEntryContent> entries = new HashMap<>();

        RuntimeAssembler.addOwnedSource(
            entries,
            vanilla,
            target,
            false,
            Optional.empty()
        );
        RuntimeAssembler.addOwnedSource(
            entries,
            replacement,
            target,
            false,
            Optional.of(sha256(vanillaBytes))
        );

        PatcherException staleHash = assertThrows(
            PatcherException.class,
            () -> RuntimeAssembler.addOwnedSource(
                entries,
                unexpected,
                target,
                false,
                Optional.of(sha256(vanillaBytes))
            )
        );
        assertTrue(staleHash.getMessage().contains("SHA-256 mismatch"));

        RuntimeAssembler.addOwnedSource(
            entries,
            unexpected,
            target,
            false,
            Optional.of(sha256(replacementBytes))
        );
        PatcherException implicitOverwrite = assertThrows(
            PatcherException.class,
            () -> RuntimeAssembler.addOwnedSource(
                entries,
                vanilla,
                target,
                false,
                Optional.empty()
            )
        );
        assertTrue(implicitOverwrite.getMessage().contains("Duplicate jar entry"));
    }

    private static String sha256(final byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest(bytes)
        );
    }
}
