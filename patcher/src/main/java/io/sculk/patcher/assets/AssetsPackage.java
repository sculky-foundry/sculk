package io.sculk.patcher.assets;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.io.WorkspacePathValidator;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.HashSet;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/** Deterministic owned media package; local sources are used only by explicit packing. */
public final class AssetsPackage {
    private static final int MAX_BYTES = 32 * 1024 * 1024;
    private static final int MAX_FILES = 4096;
    private static final Pattern MEDIA_PATH = Pattern.compile("[A-Za-z0-9_-]+(?:/[A-Za-z0-9_-]+)*\\.(?:png|svg|ico)");
    private static final String CLIENT_FONT = "client/font/MinecraftFive-Regular.ttf";
    private static final Pattern CLIENT_GUI_PATH = Pattern.compile("client/[0-9]+(?:\\.[0-9]+){1,2}/Sculk\\.zip");
    private static final Pattern DEVICE_NAME = Pattern.compile("CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9]");
    private static final WorkspacePathValidator PATHS = new WorkspacePathValidator();

    private AssetsPackage() { }

    public static void main(String[] args) {
        if (args.length != 2) throw new IllegalArgumentException("Expected pack|verify <workspace>");
        if (args[0].equals("pack")) pack(Path.of(args[1]));
        else if (args[0].equals("verify")) read(Path.of(args[1]));
        else throw new IllegalArgumentException("Expected pack|verify");
    }

    public static void pack(Path workspace) {
        Path temporary = null;
        RuntimeException failure = null;
        try {
            var files = localFiles(workspace);
            if (files.isEmpty()) throw new IOException(".assets is empty");
            temporary = Files.createTempFile(PATHS.revalidateForMutation(workspace, Path.of(".")), ".assets-", ".tmp");
            try (var zip = new ZipOutputStream(Files.newOutputStream(temporary))) {
                for (var file : files.entrySet()) {
                    byte[] bytes = file.getValue();
                    var crc = new CRC32();
                    crc.update(bytes);
                    var entry = new ZipEntry(file.getKey());
                    entry.setTimeLocal(java.time.LocalDateTime.of(1980, 1, 1, 0, 0));
                    entry.setMethod(ZipEntry.STORED);
                    entry.setSize(bytes.length);
                    entry.setCompressedSize(bytes.length);
                    entry.setCrc(crc.getValue());
                    zip.putNextEntry(entry);
                    zip.write(bytes);
                    zip.closeEntry();
                }
            }
            Files.move(temporary, PATHS.revalidateForMutation(workspace, Path.of("assets.sculk")),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException exception) {
            failure = new PatcherException("Cannot pack .assets into assets.sculk", exception);
            throw failure;
        } catch (RuntimeException exception) {
            failure = exception;
            throw exception;
        } finally {
            if (temporary != null) try { Files.deleteIfExists(temporary); }
            catch (IOException exception) {
                if (failure != null) failure.addSuppressed(exception);
                else throw new PatcherException("Cannot remove assets staging file", exception);
            }
        }
    }

    public static Map<String, byte[]> read(Path workspace) {
        try {
            Path archive = PATHS.revalidateForMutation(workspace, Path.of("assets.sculk"));
            if (!Files.isRegularFile(archive) || Files.size(archive) > MAX_BYTES + 1024 * 1024)
                throw new IOException("Assets package must be a regular file within the archive size limit");
            var expected = new TreeMap<String, byte[]>();
            var names = new HashSet<String>();
            int total = 0;
            try (var zip = new ZipFile(archive.toFile())) {
                var entries = zip.entries();
                while (entries.hasMoreElements()) {
                    var entry = entries.nextElement();
                    String name = checkedName(entry.getName());
                    if (!names.add(name.toLowerCase(Locale.ROOT)) || names.size() > MAX_FILES)
                        throw new IOException("Duplicate or excessive asset entries: " + name);
                    byte[] bytes;
                    try (var input = zip.getInputStream(entry)) { bytes = input.readNBytes(MAX_BYTES - total + 1); }
                    total += bytes.length;
                    if (total > MAX_BYTES) throw new IOException("Assets package exceeds 32 MiB");
                    var crc = new CRC32();
                    crc.update(bytes);
                    if (entry.getSize() != bytes.length || entry.getCrc() != crc.getValue())
                        throw new IOException("Invalid asset checksum: " + name);
                    checkClientAsset(name, bytes);
                    expected.put(name, bytes);
                }
            }
            if (expected.isEmpty()) throw new IOException("Assets package is empty");
            return java.util.Collections.unmodifiableMap(expected);
        } catch (IOException exception) {
            throw new PatcherException("Cannot read assets.sculk: " + exception.getMessage(), exception);
        }
    }

    public static AssetResource resource(final Path workspace, final String member, final boolean invertRgb) {
        byte[] bytes = read(workspace).get(member);
        if (bytes == null) {
            throw new PatcherException("Missing required asset package member: " + member);
        }
        if (invertRgb) {
            try (var input = new javax.imageio.stream.MemoryCacheImageInputStream(
                new java.io.ByteArrayInputStream(bytes))) {
                var readers = javax.imageio.ImageIO.getImageReaders(input);
                if (!readers.hasNext()) throw new IOException("Unreadable PNG");
                var reader = readers.next();
                try {
                    reader.setInput(input, true, true);
                    if (!"png".equalsIgnoreCase(reader.getFormatName())
                        || reader.getWidth(0) > 4096 || reader.getHeight(0) > 4096
                        || (long) reader.getWidth(0) * reader.getHeight(0) > 2048L * 2048L) {
                        throw new IOException("RGB inversion requires a PNG within the decoded pixel budget");
                    }
                    var source = reader.read(0);
                    var inverted = new java.awt.image.BufferedImage(source.getWidth(), source.getHeight(),
                        java.awt.image.BufferedImage.TYPE_INT_ARGB);
                    for (int y = 0; y < source.getHeight(); y++) {
                        for (int x = 0; x < source.getWidth(); x++) {
                            int pixel = source.getRGB(x, y);
                            inverted.setRGB(x, y, (pixel & 0xFF000000) | (~pixel & 0x00FFFFFF));
                        }
                    }
                    var encoded = new java.io.ByteArrayOutputStream();
                    try (var output = new javax.imageio.stream.MemoryCacheImageOutputStream(encoded)) {
                        if (!javax.imageio.ImageIO.write(inverted, "png", output)) {
                            throw new IOException("PNG writer unavailable");
                        }
                    }
                    bytes = encoded.toByteArray();
                } finally {
                    reader.dispose();
                }
            } catch (IOException exception) {
                throw new PatcherException("Cannot invert packaged PNG: " + member, exception);
            }
        }
        return new AssetResource(workspace.resolve("assets.sculk").toAbsolutePath().normalize(), member, bytes);
    }

    private static Map<String, byte[]> localFiles(Path workspace) throws IOException {
        Path root = PATHS.revalidateForMutation(workspace, Path.of(".assets"));
        var files = new TreeMap<String, byte[]>();
        var names = new HashSet<String>();
        int total = 0;
        try (var paths = Files.walk(root)) {
            for (var iterator = paths.iterator(); iterator.hasNext();) {
                Path path = iterator.next();
                PATHS.revalidateForMutation(workspace, path);
                if (Files.isDirectory(path)) continue;
                if (!Files.isRegularFile(path)) throw new IOException("Not a regular asset: " + path);
                String name = checkedName(root.relativize(path).toString().replace('\\', '/'));
                if (!names.add(name.toLowerCase(Locale.ROOT)) || names.size() > MAX_FILES)
                    throw new IOException("Duplicate or excessive local assets: " + name);
                byte[] bytes;
                try (var input = Files.newInputStream(path)) { bytes = input.readNBytes(MAX_BYTES - total + 1); }
                total += bytes.length;
                if (total > MAX_BYTES) throw new IOException("Local assets exceed 32 MiB");
                checkClientAsset(name, bytes);
                files.put(name, bytes);
            }
        }
        return files;
    }

    private static String checkedName(String name) throws IOException {
        if (!MEDIA_PATH.matcher(name).matches() && !CLIENT_FONT.equals(name) && !CLIENT_GUI_PATH.matcher(name).matches())
            throw new IOException("Invalid asset path: " + name);
        for (String segment : name.split("/")) {
            String base = segment.split("\\.")[0].toUpperCase(Locale.ROOT);
            if (DEVICE_NAME.matcher(base).matches())
                throw new IOException("Reserved asset path: " + name);
        }
        return name;
    }

    private static void checkClientAsset(String name, byte[] bytes) throws IOException {
        int magic = bytes.length >= 4 ? java.nio.ByteBuffer.wrap(bytes).getInt() : 0;
        if (CLIENT_FONT.equals(name) && magic != 0x00010000) {
            throw new IOException("Client font must be TrueType: " + name);
        }
        if (CLIENT_GUI_PATH.matcher(name).matches() && magic != 0x504b0304) {
            throw new IOException("Client GUI pack must be a non-empty ZIP: " + name);
        }
    }
}
