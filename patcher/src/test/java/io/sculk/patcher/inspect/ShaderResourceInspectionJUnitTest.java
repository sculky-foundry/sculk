package io.sculk.patcher.inspect;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(10)
final class ShaderResourceInspectionJUnitTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void inspectionListsSortedShaderNamesAndReadsOnlyTheExactResource() throws Exception {
        Path archive = temporaryDirectory.resolve("synthetic.zip");
        try (var output = new ZipOutputStream(Files.newOutputStream(archive))) {
            for (String entry : java.util.List.of("assets/minecraft/shaders/core/z.fsh",
                "assets/minecraft/shaders/core/a.fsh", "unrelated.txt")) {
                output.putNextEntry(new ZipEntry(entry));
                output.write("abc".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                output.closeEntry();
            }
        }
        assertEquals("assets/minecraft/shaders/core/a.fsh\nassets/minecraft/shaders/core/z.fsh",
            ShaderResourceInspectionMain.inspect(archive, "assets/minecraft/shaders/core/"));
        assertTrue(ShaderResourceInspectionMain.inspect(archive, "assets/minecraft/shaders/core/a.fsh")
            .contains("sha256=ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad\nabc"));
        assertThrows(IllegalArgumentException.class,
            () -> ShaderResourceInspectionMain.inspect(archive, "assets/minecraft/shaders/missing.fsh"));
        assertThrows(IllegalArgumentException.class,
            () -> ShaderResourceInspectionMain.inspect(archive, "assets/minecraft/shaders/../unrelated.txt"));
        assertThrows(IllegalArgumentException.class,
            () -> ShaderResourceInspectionMain.inspect(archive, "unrelated.txt"));
    }

    @Test
    void oversizedShaderIsRejectedWithoutExtraction() throws Exception {
        Path archive = temporaryDirectory.resolve("oversized.zip");
        try (var output = new ZipOutputStream(Files.newOutputStream(archive))) {
            output.putNextEntry(new ZipEntry("assets/minecraft/shaders/core/large.fsh"));
            output.write(new byte[1024 * 1024 + 1]);
            output.closeEntry();
        }
        assertThrows(IllegalArgumentException.class,
            () -> ShaderResourceInspectionMain.inspect(archive, "assets/minecraft/shaders/core/large.fsh"));
        try (var files = Files.list(temporaryDirectory)) {
            assertEquals(1L, files.count());
        }
    }
}
