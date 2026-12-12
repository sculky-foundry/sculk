package io.sculk.patcher.assets;

import io.sculk.patcher.PatcherException;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.Locale;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;

public final class PNGIconValidator {
    private static final long MAX_PIXELS = 2048L * 2048L;
    private static final int MAX_ENCODED_BYTES = 32 * 1024 * 1024;
    public PNGIconInfo inspect(final Path icon) {
        return inspect(icon, info -> { });
    }

    private PNGIconInfo inspect(final Path icon, final java.util.function.Consumer<PNGIconInfo> validate) {
        if (!Files.isRegularFile(icon)) {
            throw new PatcherException("Sculk icon does not exist: " + icon);
        }

        try {
            if (Files.size(icon) > MAX_ENCODED_BYTES) {
                throw new PatcherException("Sculk PNG exceeds the encoded size limit: " + icon);
            }
            return inspect(Files.readAllBytes(icon), icon, validate);
        } catch (IOException exception) {
            throw new PatcherException("Failed to read Sculk icon: " + icon, exception);
        }
    }

    public PNGIconInfo inspect(final AssetResource icon) {
        return inspect(icon.bytes(), icon.archive(), info -> { });
    }

    private PNGIconInfo inspect(final byte[] bytes, final Path icon,
                                final java.util.function.Consumer<PNGIconInfo> validate) {
        BufferedImage image = decode(bytes, icon, validate);
        return new PNGIconInfo(icon.toAbsolutePath().normalize(), image.getWidth(), image.getHeight(),
            image.getColorModel().hasAlpha());
    }

    public BufferedImage readAtlas(final AssetResource atlas) {
        return decode(atlas.bytes(), atlas.archive(), info -> {
            if (info.width() != 2048 || info.height() != 2048) {
                throw new PatcherException("Sculk startup atlas must be 2048 x 2048 pixels");
            }
        });
    }

    private BufferedImage decode(final byte[] bytes, final Path icon,
                                 final java.util.function.Consumer<PNGIconInfo> validate) {
        if (bytes.length > MAX_ENCODED_BYTES) {
            throw new PatcherException("Sculk PNG exceeds the encoded size limit: " + icon);
        }
        try (ImageInputStream input = new javax.imageio.stream.MemoryCacheImageInputStream(
            new java.io.ByteArrayInputStream(bytes))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                throw new PatcherException("Sculk icon is not a recognised image: " + icon);
            }

            ImageReader reader = readers.next();
            try {
                reader.setInput(input, true, true);
                String format = reader.getFormatName().toLowerCase(Locale.ROOT);
                if (!"png".equals(format)) {
                    throw new PatcherException("Sculk icon must be PNG: " + icon);
                }

                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width <= 0 || height <= 0 || width > 4096 || height > 4096
                    || (long) width * height > MAX_PIXELS) {
                    throw new PatcherException("Sculk PNG exceeds the decoded pixel budget: " + width + "x" + height);
                }
                validate.accept(new PNGIconInfo(icon.toAbsolutePath().normalize(), width, height, false));
                return reader.read(0);
            } finally {
                reader.dispose();
            }
        } catch (IOException exception) {
            throw new PatcherException("Failed to inspect Sculk icon: " + icon, exception);
        }
    }

    public PNGIconInfo requireMinecraftServerIcon(final Path icon) {
        return inspect(icon, this::requireMinecraftServerIconInfo);
    }

    public PNGIconInfo requireMinecraftServerIcon(final AssetResource icon) {
        return inspect(icon.bytes(), icon.archive(), this::requireMinecraftServerIconInfo);
    }

    private PNGIconInfo requireMinecraftServerIconInfo(final PNGIconInfo info) {
        if (!info.square()) {
            throw new PatcherException("Minecraft server icon must be square: " + info.dimensions());
        }

        if (info.width() != 64 || info.height() != 64) {
            throw new PatcherException("Minecraft server icon must be 64x64 PNG: " + info.dimensions());
        }

        return info;
    }

    public PNGIconInfo requireLauncherIcon(final Path icon) {
        return inspect(icon, this::requireLauncherIconInfo);
    }

    public PNGIconInfo requireLauncherIcon(final AssetResource icon) {
        return inspect(icon.bytes(), icon.archive(), this::requireLauncherIconInfo);
    }

    private PNGIconInfo requireLauncherIconInfo(final PNGIconInfo info) {
        if (!info.square()) {
            throw new PatcherException("Sculk launcher icon must be square: " + info.dimensions());
        }

        if (info.width() < 256 || info.height() < 256) {
            throw new PatcherException("Sculk launcher icon should be at least 256x256 PNG: " + info.dimensions());
        }

        return info;
    }
}
