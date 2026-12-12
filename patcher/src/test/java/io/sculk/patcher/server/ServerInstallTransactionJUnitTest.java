package io.sculk.patcher.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.io.SHA256Hasher;
import io.sculk.patcher.io.WorkspacePathValidator;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

final class ServerInstallTransactionJUnitTest {
    private static final Clock CLOCK = Clock.fixed(
        Instant.parse("2026-07-29T10:15:30Z"),
        ZoneOffset.UTC
    );

    @TempDir
    Path tempRoot;

    private Path workspace;
    private Path sourceJar;
    private Path sourceReport;
    private SHA256Hasher hasher;

    @BeforeEach
    void prepareWorkspaceAndSyntheticRuntime() throws Exception {
        this.workspace = Files.createDirectory(this.tempRoot.resolve("workspace"));
        Files.copy(Path.of("assets.sculk"), this.workspace.resolve("assets.sculk"));
        this.sourceJar = this.workspace.resolve("private-runtime.jar");
        writeRuntimeJar(this.sourceJar, 69, "first");
        this.sourceReport = this.workspace.resolve("private-runtime.build-report.txt");
        Files.writeString(this.sourceReport, "target=server\noutputJarSha256=pending\n");
        this.hasher = new SHA256Hasher();
    }

    @Test
    void stableServerUsesReleaseIcon() throws Exception {
        this.assertInstalledIcon("26.3", "26.3", "server-icon.png");
    }

    @Test
    void legacyExportOwnsLauncherAndNativeReinstallPreservesItAndUserData() throws Exception {
        Path destination = this.tempRoot.resolve("Output With Spaces/sculk-26.2-server");
        var transaction = transaction();
        var installed = transaction.installLegacyExport(request(destination, true), 3);
        Path launcher = destination.resolve("sculk-26.2-server.ps1");
        String script = Files.readString(launcher);
        assertTrue(script.contains("'run-sculk.ps1') '-Xmx3072M'"));
        assertEquals(this.hasher.sha256(launcher), ServerInstallManifest.read(installed.installManifest())
            .managedFiles().get("sculk-26.2-server.ps1"));
        Files.createDirectory(destination.resolve("world"));
        Files.writeString(destination.resolve("world/level.dat"), "world fixture");

        transaction.install(request(destination, false));

        assertEquals(script, Files.readString(launcher));
        assertEquals("world fixture", Files.readString(destination.resolve("world/level.dat")));
        assertEquals("EULA=TRUE\n", Files.readString(destination.resolve("EULA.md")));
    }

    @Test
    void legacyExportRefusesUnmanagedDestinationAndLauncherCollision() throws Exception {
        Path occupied = Files.createDirectory(this.tempRoot.resolve("old-export"));
        Path eula = Files.writeString(occupied.resolve("EULA.md"), "EULA=TRUE");
        assertThrows(PatcherException.class, () -> transaction().installLegacyExport(request(occupied, false), 2));
        assertEquals("EULA=TRUE", Files.readString(eula));

        Path managed = this.tempRoot.resolve("managed");
        transaction().install(request(managed, false));
        Path collision = Files.writeString(managed.resolve("sculk-26.2-server.ps1"), "user script");
        assertThrows(PatcherException.class, () -> transaction().installLegacyExport(request(managed, true), 2));
        assertEquals("user script", Files.readString(collision));
        assertEquals("EULA=FALSE\n", Files.readString(managed.resolve("EULA.md")));
        assertFalse(Files.exists(transactionRoot(managed)));
    }

    @Test
    void failureAfterLegacyLauncherPublicationRestoresPreviousLauncher() throws Exception {
        Path destination = this.tempRoot.resolve("failed-update");
        transaction().installLegacyExport(request(destination, false), 2);
        Path launcher = destination.resolve("sculk-26.2-server.ps1");
        byte[] original = Files.readAllBytes(launcher);
        ServerInstallTransaction failing = transaction(stage -> {
            if (stage == ServerInstallTransactionStage.MANAGED_FILES_PUBLISHED) {
                throw new PatcherException("synthetic publication failure");
            }
        });

        assertThrows(PatcherException.class, () -> failing.installLegacyExport(request(destination, true), 4));

        assertArrayEquals(original, Files.readAllBytes(launcher));
        assertEquals("EULA=FALSE\n", Files.readString(destination.resolve("EULA.md")));
        assertFalse(Files.exists(transactionRoot(destination)));
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void exportedLauncherAcceptsNativeVersionOutputOnWindowsPowerShell() throws Exception {
        Path javaHome = this.tempRoot.resolve("Test Java");
        Path executable = Files.createDirectories(javaHome.resolve("bin")).resolve("java.exe");
        Path destination = this.tempRoot.resolve("Test Server");
        var request = new ServerInstallRequest("26.2", "26.2", this.workspace, this.sourceJar, this.sourceReport,
            this.hasher.sha256(this.sourceJar), destination, Optional.of(javaHome), false,
            ServerLauncherPlatform.WINDOWS);
        transaction().installLegacyExport(request, 3);
        String script = """
            $ErrorActionPreference = 'Stop'
            Add-Type -Language CSharp -OutputAssembly $env:SCULK_TEST_JAVA -OutputType ConsoleApplication -TypeDefinition @'
            public class JavaFixture {
                public static int Main(string[] args) {
                    if (args.Length == 1 && args[0] == "-version") {
                        System.Console.Error.WriteLine("java version " + (char) 34 + "25.0.1" + (char) 34);
                        return 0;
                    }
                    if (args.Length == 4 && args[0] == "-Xmx3072M" && args[1] == "-jar"
                        && System.IO.File.Exists(args[2]) && args[3] == "nogui") {
                        System.Console.WriteLine("SCULK_TEST_LAUNCH_OK");
                        return 37;
                    }
                    return 42;
                }
            }
            '@
            & $env:SCULK_TEST_LAUNCHER
            exit $LASTEXITCODE
            """;
        Path log = this.tempRoot.resolve("windows-launcher-test.log");
        ProcessBuilder process = new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive",
            "-ExecutionPolicy", "Bypass", "-EncodedCommand",
            Base64.getEncoder().encodeToString(script.getBytes(StandardCharsets.UTF_16LE)))
            .redirectErrorStream(true)
            .redirectOutput(log.toFile());
        process.environment().put("SCULK_TEST_JAVA", executable.toString());
        process.environment().put("SCULK_TEST_LAUNCHER", destination.resolve("sculk-26.2-server.ps1").toString());
        Process child = process.start();
        try {
            assertTrue(child.waitFor(20, TimeUnit.SECONDS), "Windows PowerShell launcher timed out");
            String output = Files.readString(log);
            assertEquals(37, child.exitValue(), output);
            assertTrue(output.contains("SCULK_TEST_LAUNCH_OK"), output);
        } finally {
            if (child.isAlive()) child.destroyForcibly();
        }
    }

    @Test
    void previewServerUsesPreviewIcon() throws Exception {
        this.assertInstalledIcon("26.4", "26.4-snapshot-5", "server-icon-preview.png");
    }

    @Test
    void sameNumericTargetSelectsArtworkFromExactSource() throws Exception {
        this.assertInstalledIcon("26.4", "26.4", "server-icon.png");
    }

    private void assertInstalledIcon(String version, String source, String expectedName) throws Exception {
        Path destination = this.tempRoot.resolve("server-" + version);
        ServerInstallRequest request = new ServerInstallRequest(
            version, source, this.workspace, this.sourceJar, this.sourceReport,
            this.hasher.sha256(this.sourceJar), destination, java.util.Optional.empty(),
            false, ServerLauncherPlatform.WINDOWS
        );
        transaction().install(request);
        byte[] expected = io.sculk.patcher.assets.AssetsPackage.read(this.workspace)
            .get("icons/minecraft/" + expectedName);
        assertArrayEquals(expected, Files.readAllBytes(destination.resolve("server-icon.png")));
    }

    @Test
    void firstInstallPublishesCompleteCanonicalServerDistribution() throws Exception {
        Path destination = this.tempRoot.resolve("Servers With Spaces/sculk-26.2-server");
        ServerInstallResult result = transaction().install(request(destination, false));

        assertEquals(destination.toAbsolutePath().normalize(), result.serverDirectory());
        assertTrue(result.atomicPublication());
        assertTrue(Files.isRegularFile(destination.resolve("sculk-26.2-server.jar")));
        assertTrue(Files.isRegularFile(destination.resolve("run-sculk.ps1")));
        assertTrue(Files.isRegularFile(destination.resolve("server-icon.png")));
        assertEquals("EULA=FALSE\n", Files.readString(destination.resolve("EULA.md")));
        assertEquals(
            "motd=\nsimulation-distance=12\nwhite-list=false\n",
            Files.readString(destination.resolve("server.properties"))
        );
        assertFalse(Files.exists(destination.resolve("eula.txt")));
        assertTrue(Files.isRegularFile(destination.resolve("sculk-26.2-server.build-report.txt")));
        assertTrue(Files.isRegularFile(destination.resolve("SHA256SUMS")));
        assertTrue(Files.isRegularFile(destination.resolve(".sculk/install.json")));
        assertFalse(Files.exists(destination.resolve("server.jar")));
        assertFalse(Files.exists(destination.resolve("placeholder.jar")));
        assertFalse(Files.exists(destination.resolve("README.md")));

        ServerInstallManifest manifest = ServerInstallManifest.read(
            destination.resolve(".sculk/install.json")
        );
        assertEquals("1.0.0", manifest.sculkVersion());
        assertEquals("26.2", manifest.minecraftVersion());
        assertEquals("server", manifest.target());
        assertFalse(manifest.managedFiles().containsKey("EULA.md"));
        assertEquals(result.runtimeSHA256(), manifest.runtimeSHA256());
        assertFalse(Files.exists(transactionRoot(destination)));

        String launcher = Files.readString(destination.resolve("run-sculk.ps1"));
        assertFalse(launcher.contains("-Xmx"));
        assertFalse(launcher.contains("-Xms"));
        assertFalse(launcher.contains("sculk.server.memory"));
    }

    @Test
    void differentVersionServerLaunchersRemainDirectoryIsolatedAndPropagateExitStatus() throws Exception {
        Path first = this.tempRoot.resolve("servers/sculk-26.1-server");
        Path second = this.tempRoot.resolve("servers/sculk-26.2-server");

        transaction().install(request("26.1", first, false));
        transaction().install(request("26.2", second, false));

        String firstLauncher = Files.readString(first.resolve("run-sculk.ps1"));
        String secondLauncher = Files.readString(second.resolve("run-sculk.ps1"));
        assertTrue(firstLauncher.contains("Join-Path $serverDirectory 'sculk-26.1-server.jar'"));
        assertTrue(secondLauncher.contains("Join-Path $serverDirectory 'sculk-26.2-server.jar'"));
        assertFalse(firstLauncher.contains("sculk-26.2-server.jar"));
        assertFalse(secondLauncher.contains("sculk-26.1-server.jar"));
        assertTrue(firstLauncher.contains("$serverExitCode = $LASTEXITCODE"));
        assertTrue(firstLauncher.contains("exit $serverExitCode"));
        assertEquals(
            "motd=\nsimulation-distance=12\nwhite-list=false\n",
            Files.readString(first.resolve("server.properties"))
        );
        assertEquals(
            Files.readString(first.resolve("server.properties")),
            Files.readString(second.resolve("server.properties"))
        );
    }

    @Test
    void unixInstallPublishesOnlyTheUnixLauncherWithQuotedJavaPreference() throws Exception {
        Path destination = this.tempRoot.resolve("Unix Server/sculk-26.2-server");
        Path javaHome = this.tempRoot.resolve("Java's Home 25");
        ServerInstallRequest unixRequest = new ServerInstallRequest(
            "26.2",
            "26.2",
            this.workspace,
            this.sourceJar,
            this.sourceReport,
            this.hasher.sha256(this.sourceJar),
            destination,
            java.util.Optional.of(javaHome),
            false,
            ServerLauncherPlatform.UNIX
        );

        transaction().install(unixRequest);

        Path launcher = destination.resolve("run-sculk.sh");
        assertTrue(Files.isRegularFile(launcher));
        assertFalse(Files.exists(destination.resolve("run-sculk.ps1")));
        String script = Files.readString(launcher);
        assertTrue(script.startsWith("#!/usr/bin/env sh\n"));
        assertTrue(script.contains("Java'\"'\"'s Home 25"));
        assertTrue(script.contains("-jar \"$server_directory/sculk-26.2-server.jar\" nogui"));
        assertFalse(script.contains("-Xmx"));
        assertFalse(script.contains("-Xms"));
        assertFalse(script.contains("sculk.server.memory"));
        assertEquals(
            ServerLauncherPlatform.UNIX,
            ServerInstallManifest.read(destination.resolve(".sculk/install.json")).platform()
        );
    }

    @Test
    void reinstallPreservesUserDataAndNeverOverwritesEula() throws Exception {
        Path destination = this.tempRoot.resolve("sculk-26.2-server");
        transaction().install(request(destination, false));
        Files.createDirectories(destination.resolve("world"));
        Files.writeString(destination.resolve("world/level.dat"), "world");
        Files.writeString(destination.resolve("server.properties"), "motd=owned by user\n");
        Files.writeString(destination.resolve("ops.json"), "[]\n");
        Files.writeString(destination.resolve("EULA.md"), "EULA=TRUE\n");

        ServerInstallResult result = transaction().install(request(destination, false));

        assertTrue(result.existingEulaPreserved());
        assertEquals("world", Files.readString(destination.resolve("world/level.dat")));
        assertEquals("motd=owned by user\n", Files.readString(destination.resolve("server.properties")));
        assertEquals("[]\n", Files.readString(destination.resolve("ops.json")));
        assertEquals("EULA=TRUE\n", Files.readString(destination.resolve("EULA.md")));
        assertFalse(Files.exists(destination.resolve("eula.txt")));
    }

    @Test
    void explicitEulaAcceptanceOnlyChangesFirstInstallDefault() throws Exception {
        Path destination = this.tempRoot.resolve("accepted/sculk-26.2-server");

        transaction().install(request(destination, true));

        assertEquals("EULA=TRUE\n", Files.readString(destination.resolve("EULA.md")));
        assertFalse(Files.exists(destination.resolve("eula.txt")));
    }

    @Test
    void destinationValidationRejectsForeignAndProtectedDirectories() throws Exception {
        Path home = Files.createDirectory(this.tempRoot.resolve("home"));
        Path minecraft = Files.createDirectory(this.tempRoot.resolve(".minecraft"));
        ServerInstallDestinationValidator validator = new ServerInstallDestinationValidator(
            home,
            Set.of(minecraft)
        );
        Path foreign = Files.createDirectory(this.tempRoot.resolve("foreign"));
        Files.writeString(foreign.resolve("keep.txt"), "foreign");

        assertThrows(PatcherException.class, () -> validator.validate(foreign));
        assertThrows(PatcherException.class, () -> validator.validate(home));
        assertThrows(PatcherException.class, () -> validator.validate(minecraft));
        assertThrows(
            PatcherException.class,
            () -> validator.validate(this.tempRoot.toAbsolutePath().getRoot())
        );
    }

    @Test
    void linkedDestinationIsRejectedWhenPlatformSupportsLinks() throws Exception {
        Path real = Files.createDirectory(this.tempRoot.resolve("real"));
        Path linked = this.tempRoot.resolve("linked");
        try {
            Files.createSymbolicLink(linked, real);
        } catch (UnsupportedOperationException | IOException exception) {
            return;
        }

        assertThrows(
            PatcherException.class,
            () -> validator().validate(linked.resolve("sculk-26.2-server"))
        );
    }

    @Test
    void concurrentInstanceLockFailsClosedBeforeStaging() throws Exception {
        Path destination = this.tempRoot.resolve("locked/sculk-26.2-server");
        Files.createDirectories(destination.getParent());

        try (ServerInstallLock ignored = ServerInstallLock.acquire(destination)) {
            PatcherException failure = assertThrows(
                PatcherException.class,
                () -> transaction().install(request(destination, false))
            );
            assertTrue(failure.getMessage().contains("installation lock"));
        }
        assertFalse(Files.exists(destination));
    }

    @Test
    void failedManagedUpdateRollsBackWithoutPartialCommit() throws Exception {
        Path destination = this.tempRoot.resolve("rollback/sculk-26.2-server");
        ServerInstallResult first = transaction().install(request(destination, false));
        String originalJarHash = this.hasher.sha256(destination.resolve("sculk-26.2-server.jar"));
        String originalTransaction = first.transactionID();
        writeRuntimeJar(this.sourceJar, 69, "replacement");

        ServerInstallTransaction failing = transaction(stage -> {
            if (stage == ServerInstallTransactionStage.MANAGED_FILES_PUBLISHED) {
                throw new IOException("simulated publication failure");
            }
        });
        assertThrows(PatcherException.class, () -> failing.install(request(destination, false)));

        assertEquals(originalJarHash, this.hasher.sha256(destination.resolve("sculk-26.2-server.jar")));
        assertEquals(
            originalTransaction,
            ServerInstallManifest.read(destination.resolve(".sculk/install.json")).transactionID()
        );
        assertFalse(Files.exists(transactionRoot(destination)));
    }

    @Test
    void nextInstallRecoversInterruptedManagedPublicationBeforeNewWork() throws Exception {
        Path destination = this.tempRoot.resolve("recovery/sculk-26.2-server");
        ServerInstallResult first = transaction().install(request(destination, false));
        ServerInstallManifest previous = ServerInstallManifest.read(
            destination.resolve(".sculk/install.json")
        );
        String originalJarHash = previous.runtimeSHA256();
        Path transactionRoot = transactionRoot(destination);
        Path backup = transactionRoot.resolve("backup");
        Files.createDirectories(backup);
        for (String relative : previous.managedFiles().keySet()) {
            Path target = backup.resolve(relative);
            Files.createDirectories(target.getParent());
            Files.copy(destination.resolve(relative), target);
        }
        Path backupManifest = backup.resolve(".sculk/install.json");
        Files.createDirectories(backupManifest.getParent());
        Files.copy(destination.resolve(".sculk/install.json"), backupManifest);

        writeRuntimeJar(destination.resolve("sculk-26.2-server.jar"), 69, "interrupted");
        Map<String, String> interruptedManaged = new java.util.TreeMap<>(previous.managedFiles());
        interruptedManaged.put(
            "sculk-26.2-server.jar",
            this.hasher.sha256(destination.resolve("sculk-26.2-server.jar"))
        );
        new ServerInstallJournal(
            1,
            "interrupted-transaction",
            "MANAGED_FILES_PUBLISHED",
            destination,
            false,
            true,
            true,
            this.hasher.sha256(destination.resolve("EULA.md")),
            previous.managedFiles(),
            interruptedManaged,
            List.of(
                ServerInstallTransactionStage.STAGING_VALIDATED.name(),
                ServerInstallTransactionStage.BACKUP_COMPLETE.name(),
                ServerInstallTransactionStage.MANAGED_FILES_PUBLISHED.name()
            )
        ).write(transactionRoot.resolve("transaction.json"));

        ServerInstallTransaction stopAfterRecovery = transaction(stage -> {
            if (stage == ServerInstallTransactionStage.STAGING_VALIDATED) {
                throw new IOException("stop after recovery");
            }
        });
        assertThrows(
            PatcherException.class,
            () -> stopAfterRecovery.install(request(destination, false))
        );

        assertEquals(
            originalJarHash,
            this.hasher.sha256(destination.resolve("sculk-26.2-server.jar"))
        );
        assertEquals(
            first.transactionID(),
            ServerInstallManifest.read(destination.resolve(".sculk/install.json")).transactionID()
        );
        assertFalse(Files.exists(transactionRoot));
    }

    @Test
    void refusesToDeleteAnUnjournaledSiblingDirectoryDuringRecovery() throws Exception {
        Path destination = this.tempRoot.resolve("unrecognised/sculk-26.2-server");
        Path transactionRoot = transactionRoot(destination);
        Files.createDirectories(transactionRoot);
        Path userFile = transactionRoot.resolve("user-file.txt");
        Files.writeString(userFile, "preserve");

        assertThrows(PatcherException.class, () -> transaction().install(request(destination, false)));

        assertEquals("preserve", Files.readString(userFile));
        assertFalse(Files.exists(destination));
    }

    @Test
    void recoversAJournalledStagingDirectoryWithoutPublishingIt() throws Exception {
        Path destination = this.tempRoot.resolve("prepared/sculk-26.2-server");
        Path transactionRoot = transactionRoot(destination);
        Files.createDirectories(transactionRoot.resolve("staged"));
        new ServerInstallJournal(
            1,
            "prepared-transaction",
            "PREPARING",
            destination,
            true,
            false,
            false,
            "pending",
            Map.of(),
            Map.of(),
            List.of()
        ).write(transactionRoot.resolve("transaction.json"));

        ServerInstallTransaction stopAfterRecovery = transaction(stage -> {
            if (stage == ServerInstallTransactionStage.STAGING_VALIDATED) {
                throw new IOException("stop after recovery");
            }
        });
        assertThrows(PatcherException.class, () -> stopAfterRecovery.install(request(destination, false)));

        assertFalse(Files.exists(transactionRoot));
        assertFalse(Files.exists(destination));
    }

    @Test
    void refusesAnExistingNonRegularLockBeforeOpeningIt() throws Exception {
        Path destination = this.tempRoot.resolve("unsafe-lock/sculk-26.2-server");
        Path lock = ServerInstallLock.sibling(destination, ".sculk-install.lock");
        Files.createDirectories(lock);

        assertThrows(PatcherException.class, () -> transaction().install(request(destination, false)));
        assertTrue(Files.isDirectory(lock));
        assertFalse(Files.exists(destination));
    }

    @Test
    void nonAtomicDirectoryMoveIsReportedWithoutWeakeningVerification() throws Exception {
        Path destination = this.tempRoot.resolve("fallback/sculk-26.2-server");
        ServerFileMover nonAtomic = (source, target, replace) -> {
            if (replace) {
                Files.move(source, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } else {
                Files.move(source, target);
            }
            return false;
        };
        ServerInstallTransaction transaction = new ServerInstallTransaction(
            validator(),
            this.hasher,
            new WorkspacePathValidator(),
            CLOCK,
            nonAtomic,
            ServerInstallTransactionObserver.NONE
        );

        ServerInstallResult result = transaction.install(request(destination, false));

        assertFalse(result.atomicPublication());
        assertEquals(
            result.runtimeSHA256(),
            this.hasher.sha256(destination.resolve("sculk-26.2-server.jar"))
        );
    }

    @Test
    void checksumMismatchAndJava26RuntimeNeverPublishDestination() throws Exception {
        Path checksumDestination = this.tempRoot.resolve("bad-hash/sculk-26.2-server");
        ServerInstallRequest wrongHash = new ServerInstallRequest(
            "26.2",
            "26.2",
            this.workspace,
            this.sourceJar,
            this.sourceReport,
            "0".repeat(64),
            checksumDestination,
            java.util.Optional.empty(),
            false,
            ServerLauncherPlatform.WINDOWS
        );
        assertThrows(PatcherException.class, () -> transaction().install(wrongHash));
        assertFalse(Files.exists(checksumDestination));

        writeRuntimeJar(this.sourceJar, 70, "java26");
        Path classfileDestination = this.tempRoot.resolve("java26/sculk-26.2-server");
        assertThrows(
            PatcherException.class,
            () -> transaction().install(request(classfileDestination, false))
        );
        assertFalse(Files.exists(classfileDestination));
    }

    private ServerInstallTransaction transaction() {
        return transaction(ServerInstallTransactionObserver.NONE);
    }

    private ServerInstallTransaction transaction(final ServerInstallTransactionObserver observer) {
        return new ServerInstallTransaction(
            validator(),
            this.hasher,
            new WorkspacePathValidator(),
            CLOCK,
            ServerFileMover.DEFAULT,
            observer
        );
    }

    private ServerInstallDestinationValidator validator() {
        return new ServerInstallDestinationValidator(
            this.tempRoot.resolve("protected-home"),
            Set.of(this.tempRoot.resolve("protected-minecraft"))
        );
    }

    private ServerInstallRequest request(final Path destination, final boolean acceptEula) {
        return request("26.2", destination, acceptEula);
    }

    private ServerInstallRequest request(
        final String minecraftVersion,
        final Path destination,
        final boolean acceptEula
    ) {
        return new ServerInstallRequest(
            minecraftVersion,
            minecraftVersion,
            this.workspace,
            this.sourceJar,
            this.sourceReport,
            this.hasher.sha256(this.sourceJar),
            destination,
            java.util.Optional.empty(),
            acceptEula,
            ServerLauncherPlatform.WINDOWS
        );
    }

    private static Path transactionRoot(final Path destination) {
        return ServerInstallLock.sibling(destination, ".sculk-install-transaction");
    }

    private static void writeRuntimeJar(
        final Path path,
        final int classFileMajor,
        final String marker
    ) throws Exception {
        try (
            OutputStream output = Files.newOutputStream(path);
            JarOutputStream archive = new JarOutputStream(output)
        ) {
            archive.putNextEntry(new JarEntry("test/Marker.class"));
            archive.write(new byte[] {
                (byte) 0xCA,
                (byte) 0xFE,
                (byte) 0xBA,
                (byte) 0xBE,
                0,
                0,
                (byte) (classFileMajor >>> 8),
                (byte) classFileMajor
            });
            archive.closeEntry();
            archive.putNextEntry(new JarEntry("marker.txt"));
            archive.write(marker.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            archive.closeEntry();
        }
    }
}
