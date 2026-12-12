package io.sculk.patcher.assets;

import io.sculk.patcher.PatcherException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class ICOIconValidator {
    private static final int ICO_TYPE_ICON = 1;
    private static final int ICO_HEADER_SIZE = 6;
    private static final int ICO_DIRECTORY_ENTRY_SIZE = 16;

    public ICOIconInfo inspect(final Path icon) {
        if (!Files.isRegularFile(icon)) {
            throw new PatcherException("Sculk Windows icon does not exist: " + icon);
        }

        byte[] bytes;
        try {
            bytes = Files.readAllBytes(icon);
        } catch (IOException exception) {
            throw new PatcherException("Failed to read Sculk Windows icon: " + icon, exception);
        }

        return inspect(bytes, icon);
    }

    public ICOIconInfo inspect(final AssetResource icon) {
        return inspect(icon.bytes(), icon.archive());
    }

    private ICOIconInfo inspect(final byte[] bytes, final Path icon) {
        if (bytes.length < ICO_HEADER_SIZE) {
            throw new PatcherException("Sculk Windows icon is too small: " + icon);
        }

        int reserved = u2(bytes, 0);
        int type = u2(bytes, 2);
        int count = u2(bytes, 4);
        if (reserved != 0 || type != ICO_TYPE_ICON || count <= 0) {
            throw new PatcherException("Sculk Windows icon is not a valid ICO file: " + icon);
        }

        int directoryEnd = ICO_HEADER_SIZE + count * ICO_DIRECTORY_ENTRY_SIZE;
        if (directoryEnd > bytes.length) {
            throw new PatcherException("Sculk Windows icon directory is truncated: " + icon);
        }

        List<ICOIconInfo.Entry> entries = new ArrayList<>();
        for (int index = 0; index < count; index++) {
            int offset = ICO_HEADER_SIZE + index * ICO_DIRECTORY_ENTRY_SIZE;
            int width = dimension(bytes[offset] & 0xFF);
            int height = dimension(bytes[offset + 1] & 0xFF);
            int bitCount = u2(bytes, offset + 6);
            long imageSize = u4(bytes, offset + 8);
            long imageOffset = u4(bytes, offset + 12);
            if (imageSize <= 0 || imageOffset < directoryEnd || imageOffset + imageSize > bytes.length) {
                throw new PatcherException("Sculk Windows icon image entry is invalid: " + icon);
            }

            entries.add(new ICOIconInfo.Entry(width, height, bitCount, imageSize, imageOffset));
        }

        return new ICOIconInfo(icon.toAbsolutePath().normalize(), entries);
    }

    public ICOIconInfo requireWindowsAppIcon(final Path icon) {
        return requireWindowsAppIconInfo(this.inspect(icon));
    }

    public ICOIconInfo requireWindowsAppIcon(final AssetResource icon) {
        return requireWindowsAppIconInfo(this.inspect(icon));
    }

    private ICOIconInfo requireWindowsAppIconInfo(final ICOIconInfo info) {
        for (int size : List.of(16, 32, 48, 256)) {
            if (!info.containsSize(size)) {
                throw new PatcherException("Sculk Windows icon should include " + size + "x" + size + ": " + info.dimensions());
            }
        }

        return info;
    }

    private static int dimension(final int value) {
        return value == 0 ? 256 : value;
    }

    private static int u2(final byte[] bytes, final int offset) {
        return (bytes[offset] & 0xFF) | ((bytes[offset + 1] & 0xFF) << 8);
    }

    private static long u4(final byte[] bytes, final int offset) {
        return ((long) bytes[offset] & 0xFF)
            | (((long) bytes[offset + 1] & 0xFF) << 8)
            | (((long) bytes[offset + 2] & 0xFF) << 16)
            | (((long) bytes[offset + 3] & 0xFF) << 24);
    }
}
