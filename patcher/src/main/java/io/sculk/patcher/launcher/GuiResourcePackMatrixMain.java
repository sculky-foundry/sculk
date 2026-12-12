package io.sculk.patcher.launcher;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.assets.AssetsPackage;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.json.JSONParser;
import io.sculk.patcher.manifest.SupportedVersion;
import io.sculk.patcher.manifest.SupportedVersionsLoader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.zip.ZipFile;

/** Authoring and read-only matrix checks for the exact-version GUI packs. */
public final class GuiResourcePackMatrixMain {
    private GuiResourcePackMatrixMain() { }

    public static void main(String[] args) throws Exception {
        if (args.length < 2 || args.length > 3 || !List.of("align", "verify", "runtimes").contains(args[0])) {
            throw new IllegalArgumentException("Expected align|verify|runtimes <workspace> [version]");
        }
        Path workspace = Path.of(args[1]).toAbsolutePath().normalize();
        var paths = new WorkspacePathValidator();
        var versions = new SupportedVersionsLoader().load(workspace.resolve("manifests/supported-versions.json"))
            .versions().stream().filter(version -> version.targets().contains(RuntimeTarget.CLIENT))
            .filter(version -> args.length == 2 || version.id().equals(args[2])).toList();
        if (versions.isEmpty()) throw new PatcherException("No matching CLIENT version for the GUI pack check");
        if (args[0].equals("runtimes")) {
            verifyRuntimes(workspace, versions, paths);
            return;
        }
        Map<Path, byte[]> sources = new LinkedHashMap<>();
        Map<Path, byte[]> prepared = new LinkedHashMap<>();
        boolean align = args[0].equals("align");
        Map<String, byte[]> packaged = align ? Map.of() : AssetsPackage.read(workspace);
        for (var version : versions) {
            String member = "client/" + version.id() + "/Sculk.zip";
            Path pack = align ? paths.revalidateForMutation(workspace, Path.of(".assets").resolve(member))
                : Path.of(member);
            byte[] source = align ? readBounded(pack) : packaged.get(member);
            if (source == null) throw new PatcherException("Missing required asset package member: " + member);
            sources.put(pack, source);
            try (var runtime = new ZipFile(runtimePath(workspace, version, paths).toFile())) {
                prepared.put(pack, preparePack(source, exactRuntimeFormat(runtime, version), align));
            }
        }
        requireSharedContents(new ArrayList<>(prepared.values()));
        if (align) {
            // Preflight all inputs before writing. Each atomic replacement remains independently valid on retry.
            for (var source : sources.entrySet()) {
                if (!Arrays.equals(source.getValue(), readBounded(paths.revalidateForMutation(workspace, source.getKey())))) {
                    throw new PatcherException("GUI pack changed during preparation: " + source.getKey());
                }
                byte[] updated = prepared.get(source.getKey());
                if (updated == source.getValue()) continue;
                Path temporary = Files.createTempFile(source.getKey().getParent(), ".sculk-pack-", ".tmp");
                try {
                    Files.write(temporary, updated);
                    if (!Arrays.equals(source.getValue(), readBounded(source.getKey()))) {
                        throw new PatcherException("GUI pack changed before replacement: " + source.getKey());
                    }
                    Files.move(temporary, paths.revalidateForMutation(workspace, source.getKey()),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } finally {
                    Files.deleteIfExists(temporary);
                }
            }
        }
        System.out.println("Exact GUI pack " + args[0] + " passed for " + sources.size() + " versions");
    }

    private static void requireSharedContents(List<byte[]> packs) throws IOException {
        var reference = LauncherResourcePackTransaction.packEntries(packs.getFirst());
        var referenceMetadata = LauncherResourcePackTransaction.withoutFormatRange(
            JSONParser.parse(new String(reference.get("pack.mcmeta"), StandardCharsets.UTF_8)).asObject());
        for (byte[] pack : packs) {
            var entries = LauncherResourcePackTransaction.packEntries(pack);
            if (!reference.keySet().equals(entries.keySet()) || reference.entrySet().stream()
                .anyMatch(entry -> !entry.getKey().equals("pack.mcmeta")
                    && !Arrays.equals(entry.getValue(), entries.get(entry.getKey())))
                || !referenceMetadata.equals(LauncherResourcePackTransaction.withoutFormatRange(
                    JSONParser.parse(new String(entries.get("pack.mcmeta"), StandardCharsets.UTF_8)).asObject()))) {
                throw new PatcherException("Shared GUI compatibility requires identical assets and non-range metadata");
            }
        }
    }

    private static byte[] preparePack(byte[] source, LauncherResourcePackTransaction.PackFormat format,
                                      boolean align) throws IOException {
        LauncherResourcePackTransaction.validatePack(source, true, Optional.empty());
        byte[] exact = LauncherResourcePackTransaction.withExactMaximumFormat(source, format);
        if (!align && exact != source) {
            throw new PatcherException("GUI pack maximum must match exact client runtime format " + format.display());
        }
        LauncherResourcePackTransaction.validatePack(exact, true, Optional.of(format));
        return exact;
    }

    private static void verifyRuntimes(Path workspace, List<SupportedVersion> versions,
                                       WorkspacePathValidator paths) throws Exception {
        List<byte[]> packs = new ArrayList<>();
        for (var version : versions) {
            Path runtime = runtimePath(workspace, version, paths);
            try (var jar = new ZipFile(runtime.toFile())) {
                var format = exactRuntimeFormat(jar, version);
                var entry = jar.getEntry(LauncherResourcePackTransaction.RUNTIME_ENTRY);
                if (entry == null || entry.getSize() > 64L * 1024 * 1024) {
                    throw new PatcherException("Runtime has no bounded embedded GUI pack: " + runtime);
                }
                try (var input = jar.getInputStream(entry)) {
                    byte[] bytes = input.readNBytes(64 * 1024 * 1024 + 1);
                    if (bytes.length > 64 * 1024 * 1024) throw new PatcherException("Embedded GUI pack exceeds its limit");
                    packs.add(preparePack(bytes, format, false));
                }
            }
        }
        requireSharedContents(packs);
        System.out.println("GUI runtime format verified for " + packs.size() + " exact versions");
    }

    private static Path runtimePath(Path workspace, SupportedVersion version, WorkspacePathValidator paths) {
        return paths.resolveInside(workspace, Path.of(".generated/runtime", version.id(), "client",
            "sculk-" + version.id() + "-client.jar"));
    }

    private static LauncherResourcePackTransaction.PackFormat exactRuntimeFormat(ZipFile runtime,
                                                                                 SupportedVersion version) throws IOException {
        var entry = runtime.getEntry("version.json");
        if (entry == null) throw new PatcherException("Runtime has no version identity: " + runtime.getName());
        try (var input = runtime.getInputStream(entry)) {
            byte[] metadata = input.readNBytes(1024 * 1024 + 1);
            if (metadata.length > 1024 * 1024 || !JSONParser.parse(new String(metadata, StandardCharsets.UTF_8))
                .asObject().requiredString("id").equals(version.sourceVersionFor(version.id()))) {
                throw new PatcherException("Runtime source differs from the configured exact version: " + runtime.getName());
            }
        }
        return LauncherResourcePackTransaction.runtimePackFormat(runtime);
    }

    private static byte[] readBounded(Path pack) throws Exception {
        if (!Files.isRegularFile(pack) || Files.size(pack) > 64L * 1024 * 1024) {
            throw new PatcherException("GUI pack must be a regular file within 64 MiB: " + pack);
        }
        try (var input = Files.newInputStream(pack)) {
            byte[] bytes = input.readNBytes(64 * 1024 * 1024 + 1);
            if (bytes.length > 64 * 1024 * 1024) throw new PatcherException("GUI pack exceeds its limit");
            return bytes;
        }
    }
}
