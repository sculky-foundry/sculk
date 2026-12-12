package io.sculk.patcher.assets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import io.sculk.patcher.PatcherException;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.file.Path;
import java.util.zip.CRC32;
import org.junit.jupiter.api.Test;

public final class PNGDecodeBudgetJUnitTest {
    @Test void dimensionsAreRejectedBeforeAnyPixelDecode() throws Exception {
        checkBudgets();
    }

    @Test void validServerIconStillDecodes() throws Exception {
        var bytes = new ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(64, 64,
            java.awt.image.BufferedImage.TYPE_INT_ARGB), "png", bytes);
        assertEquals(64, new PNGIconValidator().requireMinecraftServerIcon(
            new AssetResource(Path.of("synthetic.sculk"), "icon.png", bytes.toByteArray())).width());
    }

    public static void main(String[] args) throws Exception {
        checkBudgets();
        System.out.println("Bounded PNG header checks passed under the configured heap limit");
    }

    private static void checkBudgets() throws Exception {
        var validator = new PNGIconValidator();
        var huge = resource(10000, 10000);
        reject(() -> validator.requireMinecraftServerIcon(huge), "pixel budget");
        reject(() -> validator.requireMinecraftServerIcon(resource(2048, 2048)), "64x64");
        reject(() -> validator.requireLauncherIcon(resource(128, 128)), "256x256");
        reject(() -> validator.readAtlas(resource(2047, 2048)), "2048 x 2048");
    }

    private static void reject(org.junit.jupiter.api.function.Executable action, String message) {
        PatcherException failure = assertThrows(PatcherException.class, action);
        assertTrue(failure.getMessage().contains(message), failure.getMessage());
        assertEquals(null, failure.getCause(), "Must reject before entering the image decoder");
    }

    private static AssetResource resource(int width, int height) throws Exception {
        var bytes = new ByteArrayOutputStream();
        var output = new DataOutputStream(bytes);
        output.writeLong(0x89504E470D0A1A0AL);
        var header = new ByteArrayOutputStream();
        var fields = new DataOutputStream(header);
        fields.writeInt(width); fields.writeInt(height);
        fields.write(new byte[]{8, 6, 0, 0, 0});
        chunk(output, "IHDR", header.toByteArray());
        chunk(output, "IDAT", new byte[]{120, -100, 3, 0, 0, 0, 0, 1});
        chunk(output, "IEND", new byte[0]);
        return new AssetResource(Path.of("synthetic.sculk"), "icon.png", bytes.toByteArray());
    }

    private static void chunk(DataOutputStream output, String type, byte[] bytes) throws Exception {
        byte[] kind = type.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        var crc = new CRC32(); crc.update(kind); crc.update(bytes);
        output.writeInt(bytes.length); output.write(kind); output.write(bytes); output.writeInt((int) crc.getValue());
    }
}
