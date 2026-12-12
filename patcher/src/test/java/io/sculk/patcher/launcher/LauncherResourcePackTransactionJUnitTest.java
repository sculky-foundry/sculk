package io.sculk.patcher.launcher;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.json.JSONParser;
import io.sculk.patcher.manifest.SupportedVersionsLoader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Tag("unit")
@Timeout(30)
final class LauncherResourcePackTransactionJUnitTest {
    @TempDir
    Path root;

    private final WorkspacePathValidator pathValidator = new WorkspacePathValidator();

    @Test
    void concurrentEditsFailBeforePublicationAndSurviveRollbackAndRecovery() throws Exception {
        for (String changed : List.of("options", "pack")) {
            Path minecraft = Files.createDirectories(this.root.resolve(changed));
            Path options = minecraft.resolve("options.txt");
            Files.writeString(options, "renderDistance:12\nresourcePacks:[\"vanilla\"]\n");
            Path transactionRoot = minecraft.resolve(".sculk/launcher-transactions/active/concurrent");
            var transaction = LauncherResourcePackTransaction.prepare(this.pathValidator, minecraft,
                this.runtimeJar(this.pack("concurrent")), transactionRoot, true).orElseThrow();
            Path edited = changed.equals("options") ? options : minecraft.resolve("resourcepacks/Sculk.zip");
            Files.createDirectories(edited.getParent());
            Files.writeString(edited, "user edit after preparation");
            assertThrows(PatcherException.class, transaction::publish);
            transaction.rollback();
            LauncherResourcePackTransaction.recover(this.pathValidator, minecraft, transactionRoot, false);
            assertEquals("user edit after preparation", Files.readString(edited));
            assertThrows(PatcherException.class, transaction::publish);
        }
    }

    @Test
    void publicInstallerPreservesConcurrentOptionsAndRollsBackProfile() throws Exception {
        Path workspace = Files.createDirectories(this.root.resolve("workspace"));
        Path minecraft = Files.createDirectories(this.root.resolve("minecraft"));
        Path options = minecraft.resolve("options.txt");
        Files.writeString(options, "renderDistance:12\n");
        Path runtime = Files.copy(this.runtimeJar(this.pack("installer")), workspace.resolve("client.jar"));
        var versions = new io.sculk.patcher.manifest.SupportedVersionsLoader()
            .load(Path.of("manifests/supported-versions.json"));
        var installer = new LauncherProfileInstaller(versions, this.pathValidator, () -> { }, stage -> {
            if (stage == LauncherInstallTransactionStage.PROFILE_PUBLISHED) {
                Files.writeString(options, "renderDistance:32\n");
            }
        });
        assertThrows(PatcherException.class, () -> installer.install(new LauncherProfileInstallRequest(
            "26.3", false, workspace, runtime, minecraft, false, false)));
        assertEquals("renderDistance:32\n", Files.readString(options));
        assertFalse(Files.exists(minecraft.resolve("versions/sculk-26.3")));
        assertFalse(Files.exists(minecraft.resolve("resourcepacks/Sculk.zip")));
    }

    @Test
    void installerRetainsDiagnosticsWhenRollbackCannotReplaceAnExternalEdit() throws Exception {
        Path workspace = Files.createDirectories(this.root.resolve("rollback-workspace"));
        Path minecraft = Files.createDirectories(this.root.resolve("rollback-minecraft"));
        Path options = minecraft.resolve("options.txt");
        Files.writeString(options, "renderDistance:12\n");
        Path runtime = Files.copy(this.runtimeJar(this.pack("rollback")), workspace.resolve("client.jar"));
        var versions = new io.sculk.patcher.manifest.SupportedVersionsLoader()
            .load(Path.of("manifests/supported-versions.json"));
        var installer = new LauncherProfileInstaller(versions, this.pathValidator, () -> { }, stage -> {
            if (stage == LauncherInstallTransactionStage.RESOURCE_PACK_PUBLISHED) {
                Files.writeString(options, "renderDistance:32\n");
                throw new java.io.IOException("controlled failure after external edit");
            }
        });
        assertThrows(PatcherException.class, () -> installer.install(new LauncherProfileInstallRequest(
            "26.3", false, workspace, runtime, minecraft, false, false)));
        assertEquals("renderDistance:32\n", Files.readString(options));
        try (var reports = Files.list(minecraft.resolve(".sculk/launcher-transactions/reports"))) {
            var report = JSONParser.parse(Files.readString(reports.findFirst().orElseThrow())).asObject();
            assertEquals("ROLLBACK_FAILED", report.requiredString("status"));
        }
        try (var active = Files.list(minecraft.resolve(".sculk/launcher-transactions/active"))) {
            assertTrue(active.findAny().isPresent());
        }
        for (int retry = 0; retry < 2; retry++) {
            assertThrows(PatcherException.class,
                () -> new LauncherInstallTransactionRecovery(this.pathValidator).recover(minecraft));
            assertEquals("renderDistance:32\n", Files.readString(options));
        }
    }

    @Test
    void guiMatrixKeepsStablePacksExactWhenPreviewChangesAndRejectsDifferentAssets() throws Exception {
        Path workspace = Files.createDirectories(this.root.resolve("matrix"));
        Files.createDirectories(workspace.resolve("manifests"));
        Path manifest = Files.copy(Path.of("manifests/supported-versions.json"),
            workspace.resolve("manifests/supported-versions.json"));
        var catalogue = new SupportedVersionsLoader().load(manifest);
        List<Path> files = new java.util.ArrayList<>();
        for (String version : List.of("26.1", "26.1.1", "26.1.2", "26.2", "26.3", "26.4")) {
            Path pack = workspace.resolve(".assets/client/" + version + "/Sculk.zip");
            Files.createDirectories(pack.getParent());
            boolean preview = version.equals("26.4");
            byte[] original = this.pack("shared", 84, 0, preview ? 103 : 97, preview ? 0 : 1);
            Files.write(pack, original);
            files.add(pack);
            Path runtime = workspace.resolve(".generated/runtime/" + version + "/client/sculk-" + version + "-client.jar");
            Files.createDirectories(runtime.getParent());
            String source = catalogue.requireSupported(version, RuntimeTarget.CLIENT, true).sourceVersionFor(version);
            Files.copy(this.runtimeJar(original, preview ? 104 : 97, preview ? 0 : 1, source), runtime);
        }
        byte[] stablePack = Files.readAllBytes(files.getFirst());
        io.sculk.patcher.assets.AssetsPackage.pack(workspace);
        assertThrows(PatcherException.class, () -> GuiResourcePackMatrixMain.main(new String[]{"verify", workspace.toString()}));
        GuiResourcePackMatrixMain.main(new String[]{"align", workspace.toString(), "26.4"});
        io.sculk.patcher.assets.AssetsPackage.pack(workspace);
        GuiResourcePackMatrixMain.main(new String[]{"verify", workspace.toString()});
        for (Path pack : files.subList(0, files.size() - 1)) {
            assertArrayEquals(stablePack, Files.readAllBytes(pack));
        }
        byte[] previewPack = Files.readAllBytes(files.getLast());
        GuiResourcePackMatrixMain.main(new String[]{"align", workspace.toString()});
        assertArrayEquals(previewPack, Files.readAllBytes(files.getLast()));
        Files.write(files.getLast(), this.pack("changed assets", 104, 0));
        assertThrows(PatcherException.class, () -> GuiResourcePackMatrixMain.main(new String[]{"align", workspace.toString()}));
        assertArrayEquals(stablePack, Files.readAllBytes(files.getFirst()));
    }

    @Test
    void expansionLimitStopsBeforeReadingTheOversizedEntryTrailer() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("assets/minecraft/textures/gui/oversized.png"));
            byte[] block = new byte[64 * 1024];
            for (int index = 0; index < 1025; index++) {
                zip.write(block);
            }
            zip.closeEntry();
        }
        byte[] pack = bytes.toByteArray();
        boolean corruptedTrailer = false;
        for (int index = 0; index < pack.length - 16; index++) {
            if (pack[index] == 0x50 && pack[index + 1] == 0x4b
                && pack[index + 2] == 0x07 && pack[index + 3] == 0x08) {
                pack[index + 4] ^= 1;
                corruptedTrailer = true;
                break;
            }
        }
        assertTrue(corruptedTrailer);
        Path runtime = this.runtimeJar(pack);
        Path minecraft = this.root.resolve("oversized-pack");
        PatcherException failure = assertThrows(PatcherException.class,
            () -> LauncherResourcePackTransaction.prepare(this.pathValidator, minecraft,
                runtime, minecraft.resolve("transaction"), false));
        // The size limit must stop inflation before the corrupt trailer is reached.
        assertEquals("Expanded Sculk resource pack exceeds its size limit", failure.getMessage());
        assertFalse(Files.exists(minecraft));
    }

    @Test
    void previewInstallPreservesStableCompatibilityForIdenticalPackContents() throws Exception {
        this.verifySharedPackRange(false);
    }

    @Test
    void stableReinstallPreservesPreviewCompatibilityForIdenticalPackContents() throws Exception {
        this.verifySharedPackRange(true);
    }

    @Test
    void changedTexturesDoNotInheritThePreviousPacksCompatibilityClaims() throws Exception {
        Path minecraft = this.root.resolve("changed-content");
        Files.createDirectories(minecraft.resolve("resourcepacks"));
        Files.write(minecraft.resolve("resourcepacks/Sculk.zip"), this.pack("old", 100L, 2L));
        byte[] replacement = this.pack("new", 84L, 0L, 97L, 1L);
        var transaction = LauncherResourcePackTransaction.prepare(this.pathValidator, minecraft,
            this.runtimeJar(replacement, 97L, 1L), minecraft.resolve("transaction"), false).orElseThrow();
        transaction.publish();
        assertArrayEquals(replacement, Files.readAllBytes(minecraft.resolve("resourcepacks/Sculk.zip")));
    }

    private void verifySharedPackRange(final boolean previewInstalledFirst) throws Exception {
        Path minecraft = this.root.resolve("shared-pack");
        Files.createDirectories(minecraft.resolve("resourcepacks"));
        byte[] stable = this.pack("same-textures", 84L, 0L, 97L, 1L);
        byte[] preview = this.pack("same-textures", 100L, 2L);
        byte[] original = previewInstalledFirst ? preview : stable;
        byte[] incoming = previewInstalledFirst ? stable : preview;
        Files.write(minecraft.resolve("resourcepacks/Sculk.zip"), original);
        var transaction = LauncherResourcePackTransaction.prepare(this.pathValidator, minecraft,
            this.runtimeJar(incoming, previewInstalledFirst ? 97L : 100L, previewInstalledFirst ? 1L : 2L),
            minecraft.resolve("transaction"), false).orElseThrow();
        transaction.publish();
        byte[] published = Files.readAllBytes(minecraft.resolve("resourcepacks/Sculk.zip"));
        try (var zip = new ZipInputStream(new ByteArrayInputStream(published))) {
            ZipEntry entry;
            boolean found = false;
            while ((entry = zip.getNextEntry()) != null) {
                if (entry.getName().equals("pack.mcmeta")) {
                    var pack = JSONParser.parse(new String(zip.readAllBytes(), StandardCharsets.UTF_8))
                        .asObject().requiredObject("pack");
                    assertEquals(84L, pack.requiredArray("min_format").values().getFirst().asLong());
                    assertEquals(100L, pack.requiredArray("max_format").values().getFirst().asLong());
                    assertEquals(2L, pack.requiredArray("max_format").values().getLast().asLong());
                    found = true;
                }
            }
            assertTrue(found);
        }
        var repeat = LauncherResourcePackTransaction.prepare(this.pathValidator, minecraft,
            this.runtimeJar(incoming, previewInstalledFirst ? 97L : 100L, previewInstalledFirst ? 1L : 2L),
            minecraft.resolve("transaction-repeat"), false).orElseThrow();
        repeat.publish();
        assertArrayEquals(published, Files.readAllBytes(minecraft.resolve("resourcepacks/Sculk.zip")));
        repeat.rollback();
        transaction.rollback();
        assertArrayEquals(original, Files.readAllBytes(minecraft.resolve("resourcepacks/Sculk.zip")));
    }

    @Test
    void freshInstallPublishesThePackAboveExistingSelectionsAndRollsBackExactly() throws Exception {
        Path minecraft = this.root.resolve(".minecraft");
        Files.createDirectories(minecraft);
        byte[] sourceOptions = ("resourcePacks:[\"vanilla\",\"file/User.zip\"]\nother:value\n"
            + "incompatibleResourcePacks:[\"file/User.zip\",\"file/Sculk.zip\"]\n")
            .getBytes(StandardCharsets.UTF_8);
        Files.write(minecraft.resolve("options.txt"), sourceOptions);
        byte[] pack = this.pack("fresh");
        Path runtime = this.runtimeJar(pack);

        LauncherResourcePackTransaction transaction = LauncherResourcePackTransaction.prepare(
            this.pathValidator,
            minecraft,
            runtime,
            minecraft.resolve(Path.of(".sculk", "launcher-transactions", "active", "fresh")),
            true
        ).orElseThrow();

        transaction.publish();

        assertArrayEquals(pack, Files.readAllBytes(
            minecraft.resolve(Path.of("resourcepacks", "Sculk.zip"))
        ));
        assertEquals(
            "resourcePacks:[\"vanilla\",\"file/User.zip\",\"file/Sculk.zip\"]\nother:value\n"
                + "incompatibleResourcePacks:[\"file/User.zip\"]\n",
            Files.readString(minecraft.resolve("options.txt"))
        );

        transaction.rollback();
        assertFalse(Files.exists(minecraft.resolve(Path.of("resourcepacks", "Sculk.zip"))));
        assertArrayEquals(sourceOptions, Files.readAllBytes(minecraft.resolve("options.txt")));
    }

    @Test
    void reinstallUpdatesTheOwnedPackAndMovesItAboveOtherSelections() throws Exception {
        Path minecraft = this.root.resolve(".minecraft");
        Files.createDirectories(minecraft.resolve("resourcepacks"));
        Files.write(
            minecraft.resolve(Path.of("resourcepacks", "Sculk.zip")),
            this.legacyOwnedPack()
        );
        byte[] sourceOptions = ("resourcePacks:[\"vanilla\",\"file/Sculk.zip\",\"file/User.zip\"]\r\n"
            + "incompatibleResourcePacks:[\"file/Sculk.zip\",\"file/User.zip\"]\r\n")
            .getBytes(StandardCharsets.UTF_8);
        Files.write(minecraft.resolve("options.txt"), sourceOptions);
        byte[] replacement = this.pack("new");

        LauncherResourcePackTransaction transaction = LauncherResourcePackTransaction.prepare(
            this.pathValidator,
            minecraft,
            this.runtimeJar(replacement),
            minecraft.resolve(Path.of(".sculk", "launcher-transactions", "active", "reinstall")),
            true
        ).orElseThrow();

        transaction.publish();

        assertArrayEquals(replacement, Files.readAllBytes(
            minecraft.resolve(Path.of("resourcepacks", "Sculk.zip"))
        ));
        assertEquals(
            "resourcePacks:[\"vanilla\",\"file/User.zip\",\"file/Sculk.zip\"]\r\n"
                + "incompatibleResourcePacks:[\"file/User.zip\"]\r\n",
            Files.readString(minecraft.resolve("options.txt"))
        );
    }

    @Test
    void malformedCompatibilityStateCannotBePublished() throws Exception {
        Path minecraft = this.root.resolve("bad-options");
        Files.createDirectories(minecraft);
        Path runtime = this.runtimeJar(this.pack("compatibility"));
        for (String state : List.of("not-json", "[12]", "[]\nincompatibleResourcePacks:[]")) {
            String original = "resourcePacks:[]\nincompatibleResourcePacks:" + state + "\n";
            Files.writeString(minecraft.resolve("options.txt"), original);
            assertThrows(RuntimeException.class, () -> LauncherResourcePackTransaction.prepare(
                this.pathValidator, minecraft, runtime,
                minecraft.resolve(".sculk/launcher-transactions/active/bad-options"), true));
            assertEquals(original, Files.readString(minecraft.resolve("options.txt")));
            assertFalse(Files.exists(minecraft.resolve("resourcepacks/Sculk.zip")));
        }
    }

    @Test
    void refusesToReplaceAConflictingPackWithTheReservedSculkName() throws Exception {
        Path minecraft = this.root.resolve(".minecraft");
        Files.createDirectories(minecraft.resolve("resourcepacks"));
        Files.write(
            minecraft.resolve(Path.of("resourcepacks", "Sculk.zip")),
            zip(Map.of(
                "pack.mcmeta", "{\"pack\":{\"pack_format\":[97,1],\"description\":{\"text\":\"\"}}}".getBytes(StandardCharsets.UTF_8),
                "pack.png", new byte[] {1},
                "assets/minecraft/textures/gui/example.png", new byte[] {2}
            ))
        );

        assertThrows(PatcherException.class, () -> LauncherResourcePackTransaction.prepare(
            this.pathValidator,
            minecraft,
            this.runtimeJar(this.pack("new")),
            minecraft.resolve(Path.of(".sculk", "launcher-transactions", "active", "conflict")),
            false
        ));
    }

    @Test
    void embeddedPackAllowsOnlyVanillaGuiContentAndExactBranding() throws Exception {
        byte[] pack = this.pack("contract");
        Path runtime = this.runtimeJar(pack);
        Path minecraft = this.root.resolve("contract-minecraft");
        Files.createDirectories(minecraft);

        assertTrue(LauncherResourcePackTransaction.prepare(
            this.pathValidator,
            minecraft,
            runtime,
            minecraft.resolve(Path.of(".sculk", "launcher-transactions", "active", "contract")),
            true
        ).isPresent());

        byte[] nonVanilla = zip(Map.of(
            "pack.mcmeta", metadata(),
            "pack.png", new byte[] {1},
            "assets/modmenu/textures/gui/custom.png", new byte[] {2}
        ));
        assertThrows(PatcherException.class, () -> LauncherResourcePackTransaction.prepare(
            this.pathValidator,
            minecraft,
            this.runtimeJar(nonVanilla),
            minecraft.resolve(Path.of(".sculk", "launcher-transactions", "active", "invalid")),
            true
        ));
    }

    @Test
    void validatesThePackFormatAgainstEachExactClientRuntime() throws Exception {
        Path minecraft = this.root.resolve("format-minecraft");
        Files.createDirectories(minecraft);
        byte[] multiVersionPack = this.pack("multi-version", 84L, 0L, 97L, 1L);

        assertTrue(LauncherResourcePackTransaction.prepare(
            this.pathValidator,
            minecraft,
            this.runtimeJar(multiVersionPack, 84L, 0L),
            minecraft.resolve(Path.of(".sculk", "launcher-transactions", "active", "stable")),
            false
        ).isPresent());
        assertTrue(LauncherResourcePackTransaction.prepare(
            this.pathValidator,
            minecraft,
            this.runtimeJar(multiVersionPack, 88L, 0L),
            minecraft.resolve(Path.of(".sculk", "launcher-transactions", "active", "stable-newer")),
            false
        ).isPresent());
        assertTrue(LauncherResourcePackTransaction.prepare(
            this.pathValidator,
            minecraft,
            this.runtimeJar(multiVersionPack, 97L, 1L),
            minecraft.resolve(Path.of(".sculk", "launcher-transactions", "active", "preview")),
            false
        ).isPresent());

        assertThrows(PatcherException.class, () -> LauncherResourcePackTransaction.prepare(
            this.pathValidator,
            minecraft,
            this.runtimeJar(multiVersionPack, 98L, 0L),
            minecraft.resolve(Path.of(".sculk", "launcher-transactions", "active", "wrong")),
            false
        ));
    }

    @Test
    void recoveryRestoresUncommittedPublicationAndKeepsCommittedPublication() throws Exception {
        Path rollbackMinecraft = this.root.resolve("rollback-minecraft");
        Files.createDirectories(rollbackMinecraft);
        Path rollbackRoot = rollbackMinecraft.resolve(
            Path.of(".sculk", "launcher-transactions", "active", "rollback")
        );
        LauncherResourcePackTransaction rollback = LauncherResourcePackTransaction.prepare(
            this.pathValidator,
            rollbackMinecraft,
            this.runtimeJar(this.pack("rollback")),
            rollbackRoot,
            true
        ).orElseThrow();
        rollback.publish();

        LauncherResourcePackTransaction.recover(
            this.pathValidator,
            rollbackMinecraft,
            rollbackRoot,
            false
        );

        assertFalse(Files.exists(rollbackMinecraft.resolve(Path.of("resourcepacks", "Sculk.zip"))));
        assertFalse(Files.exists(rollbackMinecraft.resolve("options.txt")));

        Path committedMinecraft = this.root.resolve("committed-minecraft");
        Files.createDirectories(committedMinecraft);
        Path committedRoot = committedMinecraft.resolve(
            Path.of(".sculk", "launcher-transactions", "active", "committed")
        );
        LauncherResourcePackTransaction committed = LauncherResourcePackTransaction.prepare(
            this.pathValidator,
            committedMinecraft,
            this.runtimeJar(this.pack("committed")),
            committedRoot,
            true
        ).orElseThrow();
        committed.publish();

        LauncherResourcePackTransaction.recover(
            this.pathValidator,
            committedMinecraft,
            committedRoot,
            true
        );

        assertTrue(Files.isRegularFile(
            committedMinecraft.resolve(Path.of("resourcepacks", "Sculk.zip"))
        ));
        assertTrue(Files.readString(committedMinecraft.resolve("options.txt"))
            .contains("file/Sculk.zip"));
    }

    private Path runtimeJar(final byte[] pack) throws Exception {
        return this.runtimeJar(pack, 97L, 1L);
    }

    private Path runtimeJar(final byte[] pack, final long major, final long minor) throws Exception {
        return this.runtimeJar(pack, major, minor, "test");
    }

    private Path runtimeJar(final byte[] pack, final long major, final long minor, final String sourceVersion) throws Exception {
        Path runtime = Files.createTempFile(this.root, "runtime-", ".jar");
        Files.write(runtime, zip(Map.of(
            LauncherResourcePackTransaction.RUNTIME_ENTRY, pack,
            "version.json", ("{\"id\":\"" + sourceVersion + "\",\"pack_version\":{\"resource_major\":" + major
                + ",\"resource_minor\":" + minor + "}}")
                .getBytes(StandardCharsets.UTF_8)
        )));
        return runtime;
    }

    private byte[] pack(final String variant) throws Exception {
        return this.pack(variant, 97L, 1L);
    }

    private byte[] pack(final String variant, final long major, final long minor) throws Exception {
        return this.pack(variant, major, minor, major, minor);
    }

    private byte[] pack(
        final String variant,
        final long minimumMajor,
        final long minimumMinor,
        final long maximumMajor,
        final long maximumMinor
    ) throws Exception {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("pack.mcmeta", metadata(minimumMajor, minimumMinor, maximumMajor, maximumMinor));
        entries.put("pack.png", new byte[] {1, 2, 3});
        entries.put(
            "assets/minecraft/textures/gui/sprites/widget/button.png",
            variant.getBytes(StandardCharsets.UTF_8)
        );
        return zip(entries);
    }

    private byte[] legacyOwnedPack() throws Exception {
        return zip(Map.of(
            "pack.mcmeta", ("{\"pack\":{\"pack_format\":63,\"description\":{\"text\":\"Sculk\","
                + "\"color\":\"#081820\"}},\"sculk\":{\"schemaVersion\":1,"
                + "\"id\":\"sculk-menu-theme\"}}")
                .getBytes(StandardCharsets.UTF_8),
            "pack.png", new byte[] {1, 2, 3},
            "assets/minecraft/textures/gui/sprites/widget/button.png", new byte[] {4, 5, 6}
        ));
    }

    private static byte[] metadata() {
        return metadata(97L, 1L);
    }

    private static byte[] metadata(final long major, final long minor) {
        return metadata(major, minor, major, minor);
    }

    private static byte[] metadata(
        final long minimumMajor,
        final long minimumMinor,
        final long maximumMajor,
        final long maximumMinor
    ) {
        String minimum = minimumMinor == 0L
            ? Long.toString(minimumMajor)
            : "[" + minimumMajor + "," + minimumMinor + "]";
        String maximum = maximumMinor == 0L
            ? Long.toString(maximumMajor)
            : "[" + maximumMajor + "," + maximumMinor + "]";
        return ("{\"pack\":{\"min_format\":" + minimum + ",\"max_format\":" + maximum
            + ",\"description\":{\"text\":\"Looks like Sculk spreads across your interfaces!\","
            + "\"color\":\"white\"}},\"sculk\":{\"schemaVersion\":1,"
            + "\"id\":\"sculk-menu-theme\"}}")
            .getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] zip(final Map<String, byte[]> entries) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream output = new ZipOutputStream(bytes)) {
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                output.putNextEntry(new ZipEntry(entry.getKey()));
                output.write(entry.getValue());
                output.closeEntry();
            }
        }
        return bytes.toByteArray();
    }
}
