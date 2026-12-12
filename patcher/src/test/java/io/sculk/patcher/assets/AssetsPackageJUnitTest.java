package io.sculk.patcher.assets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import io.sculk.patcher.PatcherException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class AssetsPackageJUnitTest {
    @TempDir Path root;

    @Test void unpackCommandIsNotAvailable() {
        assertThrows(IllegalArgumentException.class, () -> AssetsPackage.main(new String[]{"unpack", root.toString()}));
        assertFalse(Files.exists(root.resolve(".assets")));
    }

    @Test void deterministicRoundTripAndIdempotence() throws Exception {
        Path source = root.resolve("source");
        Files.createDirectories(source.resolve(".assets/brand"));
        Files.writeString(source.resolve(".assets/brand/logo.svg"), "owned media");
        AssetsPackage.pack(source);
        byte[] first = Files.readAllBytes(source.resolve("assets.sculk"));
        AssetsPackage.pack(source);
        assertArrayEquals(first, Files.readAllBytes(source.resolve("assets.sculk")));
        Path target = Files.createDirectory(root.resolve("target"));
        Files.copy(source.resolve("assets.sculk"), target.resolve("assets.sculk"));
        AssetsPackage.read(target);
        AssetsPackage.read(target);
        assertEquals("owned media", new String(AssetsPackage.read(target).get("brand/logo.svg"), java.nio.charset.StandardCharsets.UTF_8));
        assertFalse(Files.exists(target.resolve(".assets")));
    }

    @Test void brandConsumerReadsRealPackageWithoutExtracting() throws Exception {
        Files.copy(Path.of("assets.sculk"), root.resolve("assets.sculk"));
        AssetsPackage.main(new String[]{"verify", root.toString()});
        var assets = new BrandAssets(new io.sculk.patcher.io.WorkspacePathValidator());
        assertEquals("icons/launcher/sculk-launcher-icon.png", assets.launcherIcon(root).orElseThrow().entry());
        assertEquals("icons/minecraft/server-icon.png", assets.minecraftServerIcon(root).orElseThrow().entry());
        assets.windowsIcon(root).orElseThrow();
        assertFalse(Files.exists(root.resolve(".assets")));
        Path output = Files.createDirectory(root.resolve("server-output"));
        new ServerIconInstaller(new io.sculk.patcher.io.WorkspacePathValidator()).copyIfAvailable(root, output);
        assertArrayEquals(assets.minecraftServerIcon(root).orElseThrow().bytes(), Files.readAllBytes(output.resolve("server-icon.png")));
        assertFalse(Files.exists(root.resolve(".assets")));
    }

    @Test void localEditsAreNeverOverwritten() throws Exception {
        archive("logo.svg", "original".getBytes());
        AssetsPackage.read(root);
        Files.createDirectory(root.resolve(".assets"));
        Files.writeString(root.resolve(".assets/logo.svg"), "user edit");
        assertEquals("original", new String(AssetsPackage.read(root).get("logo.svg"), java.nio.charset.StandardCharsets.UTF_8));
        assertEquals("user edit", Files.readString(root.resolve(".assets/logo.svg")));
        AssetsPackage.pack(root);
        AssetsPackage.read(root);
    }

    @Test void traversalAndNonMediaNeverPublish() throws Exception {
        for (String name : new String[]{"../outside.png", "/absolute.png", "x\\escape.png", "CON.png", "runtime.jar",
            "secrets.private.pem", "client/26.4/other.zip", "client/font/other.ttf"}) {
            archive(name, new byte[]{1});
            assertThrows(PatcherException.class, () -> AssetsPackage.read(root));
            assertFalse(Files.exists(root.resolve(".assets")));
        }
    }

    @Test void clientResourcesMustBePresentAndUseTheirRequiredFormats() throws Exception {
        String font = "client/font/MinecraftFive-Regular.ttf";
        String pack = "client/26.4/Sculk.zip";
        archive("brand/logo.svg", new byte[]{1});
        assertThrows(PatcherException.class, () -> AssetsPackage.resource(root, font, false));
        assertThrows(PatcherException.class, () -> AssetsPackage.resource(root, pack, false));
        archive(font, "OTTO".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        assertThrows(PatcherException.class, () -> AssetsPackage.read(root));
        archive(pack, new byte[]{1, 2, 3, 4});
        assertThrows(PatcherException.class, () -> AssetsPackage.read(root));
    }

    @Test void caseCollisionsAreRejected() throws Exception {
        try (var output = new ZipOutputStream(Files.newOutputStream(root.resolve("assets.sculk")))) {
            for (String name : new String[]{"logo.png", "Logo.png"}) {
                output.putNextEntry(new ZipEntry(name)); output.write(1); output.closeEntry();
            }
        }
        assertThrows(PatcherException.class, () -> AssetsPackage.read(root));
        assertFalse(Files.exists(root.resolve(".assets")));
    }

    @Test void compressedOversizeAndMalformedPackagesAreRejected() throws Exception {
        archive("logo.png", new byte[32 * 1024 * 1024 + 1]);
        assertThrows(PatcherException.class, () -> AssetsPackage.read(root));
        Files.writeString(root.resolve("assets.sculk"), "not a zip");
        assertThrows(PatcherException.class, () -> AssetsPackage.read(root));
        assertFalse(Files.exists(root.resolve(".assets")));
    }

    @Test void linkedDirectoryCannotRedirectExtractionOrPacking() throws Exception {
        Path outside = Files.createDirectory(root.resolve("outside"));
        Path workspace = Files.createDirectory(root.resolve("workspace"));
        try { Files.createSymbolicLink(workspace.resolve(".assets"), outside); }
        catch (java.io.IOException exception) { org.junit.jupiter.api.Assumptions.assumeTrue(false, "Links unavailable"); }
        archive("logo.svg", new byte[]{1});
        Files.copy(root.resolve("assets.sculk"), workspace.resolve("assets.sculk"));
        AssetsPackage.read(workspace);
        assertThrows(PatcherException.class, () -> AssetsPackage.pack(workspace));
        assertFalse(Files.exists(outside.resolve("logo.svg")));
    }

    private void archive(String name, byte[] bytes) throws Exception {
        try (var output = new ZipOutputStream(Files.newOutputStream(root.resolve("assets.sculk")))) {
            output.putNextEntry(new ZipEntry(name)); output.write(bytes); output.closeEntry();
        }
    }

    @Test void previewInvertsEveryRgbChannelAndPreservesAlphaWithoutExtraction() throws Exception {
        var source = new java.awt.image.BufferedImage(3, 1, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        int[] pixels = {0x00123456, 0x8076AB00, 0xFF20F8FF};
        for (int x = 0; x < pixels.length; x++) source.setRGB(x, 0, pixels[x]);
        var encoded = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(source, "png", encoded);
        archive("brand/sculk-atlas.png", encoded.toByteArray());
        assertArrayEquals(encoded.toByteArray(), AssetsPackage.resource(root, "brand/sculk-atlas.png", false).bytes());
        byte[] preview = AssetsPackage.resource(root, "brand/sculk-atlas.png", true).bytes();
        var inverted = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(preview));
        for (int x = 0; x < pixels.length; x++) {
            assertEquals((pixels[x] & 0xFF000000) | (~pixels[x] & 0x00FFFFFF), inverted.getRGB(x, 0));
        }
        assertArrayEquals(preview, AssetsPackage.resource(root, "brand/sculk-atlas.png", true).bytes());
        try (var files = Files.list(root)) {
            assertEquals(java.util.List.of(root.resolve("assets.sculk")), files.toList());
        }
    }

    @Test void missingAndMalformedAtlasFailsWithoutAFileFallback() throws Exception {
        archive("brand/sculk-atlas.png", "invalid PNG".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertThrows(PatcherException.class, () -> AssetsPackage.resource(root, "brand/missing.png", false));
        assertThrows(PatcherException.class, () -> AssetsPackage.resource(root, "brand/sculk-atlas.png", true));
        assertFalse(Files.exists(root.resolve(".assets")));
    }
}
