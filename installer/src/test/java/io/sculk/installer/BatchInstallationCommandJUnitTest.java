package io.sculk.installer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeComponent;
import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.artifact.OfficialArtifactSession;
import io.sculk.patcher.io.HTTPResourceClient;
import io.sculk.patcher.io.SHA1Verifier;
import io.sculk.patcher.io.SHA256Hasher;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.json.JSONParser;
import io.sculk.patcher.launcher.LauncherFixtureFactory;
import io.sculk.patcher.launcher.LauncherProfileInstaller;
import io.sculk.patcher.manifest.SupportedVersions;
import io.sculk.patcher.patch.LauncherClientRuntimeBuildResult;
import io.sculk.patcher.patch.PrivateRuntimeBuildResult;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(45)
final class BatchInstallationCommandJUnitTest {
    private static final List<String> STABLE = List.of("26.1", "26.1.1", "26.1.2", "26.2", "26.3", "26.4");
    @TempDir Path root;
    private Path workspace;
    private Path minecraft;
    private Path servers;
    private final List<String> prepared = new ArrayList<>();
    private final List<Path> leasedInputs = new ArrayList<>();
    private String failBuild;
    private String failServer;
    private boolean failProfiles;
    private HTTPResourceClient http;

    @BeforeEach void setup() throws Exception {
        this.workspace = this.root.resolve("workspace");
        this.minecraft = this.root.resolve("launcher");
        this.servers = this.root.resolve("Servers With Spaces");
        Files.createDirectories(this.workspace.resolve("manifests"));
        for (String file : List.of("supported-versions.json", "validation-status.json")) {
            Files.copy(Path.of("..", "manifests", file), this.workspace.resolve("manifests").resolve(file));
        }
        Files.copy(Path.of("..", "assets.sculk"), this.workspace.resolve("assets.sculk"));
        Files.createDirectories(this.minecraft);
        Files.writeString(this.minecraft.resolve("launcher_profiles.json"),
            "{\"profiles\":{\"vanilla\":{\"name\":\"Vanilla\",\"lastVersionId\":\"latest-release\",\"lastUsed\":\"2020-01-01T00:00:00Z\"}}}");
        byte[] official = "synthetic official input".getBytes(StandardCharsets.UTF_8);
        String sha1 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(official));
        this.http = new HTTPResourceClient() {
            public String getString(URI uri) {
                if (uri.getPath().endsWith("version_manifest_v2.json")) {
                    return "{\"versions\":[" + String.join(",", STABLE.stream().map(source ->
                        "{\"id\":\"" + source + "\",\"type\":\"release\""
                            + ",\"url\":\"https://example.invalid/" + source + "\"}").toList()) + "]}";
                }
                String source = uri.getPath().substring(1);
                String download = "{\"url\":\"https://example.invalid/input.jar\",\"sha1\":\""
                    + sha1 + "\",\"size\":" + official.length + "}";
                return "{\"id\":\"" + source + "\",\"type\":\"release\""
                    + ",\"downloads\":{\"client\":" + download + ",\"server\":" + download + "}}";
            }
            public void downloadTo(URI uri, Path destination) throws IOException {
                leasedInputs.add(destination);
                Files.write(destination, official);
            }
        };
    }

    private InstallerCommandHandler newHandler() {
        var progress = new ConsoleInstallerProgressReporter(new PrintStream(new ByteArrayOutputStream()));
        return new InstallerCommandHandler(progress, this.http) {
            @Override InstallationRuntimes prepareInstallationRuntimes(
                InstallerCommandOptions options, SupportedVersions versions, SHA1Verifier sha1,
                WorkspacePathValidator validator, OfficialArtifactSession session, InstallerProgressReporter progress
            ) {
                prepared.add(options.version());
                if (options.version().equals(failBuild)) throw new PatcherException("controlled build failure");
                try {
                    Path jar = session.sessionRoot().resolve("synthetic-" + options.version() + ".jar");
                    try (var zip = new ZipOutputStream(Files.newOutputStream(jar))) {
                        var entry = new ZipEntry("fixture.txt");
                        entry.setTime(0);
                        zip.putNextEntry(entry);
                        zip.write(options.version().getBytes(StandardCharsets.UTF_8));
                        zip.closeEntry();
                    }
                    Path report = session.sessionRoot().resolve("report-" + options.version() + ".txt");
                    Files.writeString(report, "synthetic test runtime");
                    String hash = new SHA256Hasher().sha256(jar);
                    return new InstallationRuntimes(
                        new LauncherClientRuntimeBuildResult(options.version(), jar, report, hash,
                            List.of(RuntimeComponent.CLIENT_FRONTEND, RuntimeComponent.INTEGRATED_LOGICAL_SERVER)),
                        new PrivateRuntimeBuildResult(options.version(), RuntimeTarget.SERVER, jar, report,
                            options.version().equals(failServer) ? "0".repeat(64) : hash,
                            List.of(RuntimeComponent.DEDICATED_LOGICAL_SERVER))
                    );
                } catch (IOException failure) { throw new PatcherException("Fixture failed", failure); }
            }
            @Override LauncherProfileInstaller launcherInstaller(SupportedVersions versions, WorkspacePathValidator validator) {
                return LauncherFixtureFactory.create(versions, validator, () -> failProfiles);
            }
        };
    }

    @Test void installsEveryStableClientProfileAndSeparateServerThroughThePublicCommand() throws Exception {
        var result = run("all", "--reinstall");
        assertTrue(result.succeeded());
        assertEquals(STABLE, this.prepared);
        assertEquals(12, result.events().stream().filter(event -> event.type().equals("artifact")).count());
        assertInstalled(STABLE);
        assertFalse(Files.exists(this.minecraft.resolve("versions/sculk-26.4-preview")));
        assertEquals(7, profiles().values().size());
        assertTrue(used("sculk-26.4").isAfter(used("sculk-26.3")));
        assertClean();
    }

    @Test void reinstallAndRepairWithExperimentalFlagPreserveUnrelatedProfilesAndWorlds() throws Exception {
        var vanilla = profiles().required("vanilla");
        run("all", "--experimental", "--reinstall");
        Path world = this.servers.resolve("sculk-26.1-server/world/level.dat");
        Files.createDirectories(world.getParent());
        Files.writeString(world, "user world");
        for (String flag : List.of("--repair", "--reinstall")) {
            assertTrue(run("all", "--experimental", flag).succeeded());
            assertEquals(7, profiles().values().size());
            assertEquals(vanilla, profiles().required("vanilla"));
            assertTrue(used("sculk-26.4").isAfter(used("sculk-26.3")));
            assertEquals("user world", Files.readString(world));
        }
        assertTrue(Files.isRegularFile(this.minecraft.resolve("versions/sculk-26.4/sculk-26.4.jar")));
        var metadata = JSONParser.parse(Files.readString(
            this.minecraft.resolve("versions/sculk-26.4/sculk-26.4.json"))).asObject();
        assertEquals("26.4", metadata.requiredString("inheritsFrom"));
        assertFalse(Files.exists(this.servers.resolve("sculk-26.4-server/eula.txt")));
        assertClean();
    }

    @Test void singleVersionKeepsTheExplicitServerDestinationContract() throws Exception {
        assertTrue(run("26.2", "--reinstall").succeeded());
        assertTrue(Files.isRegularFile(this.servers.resolve("sculk-26.2-server.jar")));
        assertFalse(Files.exists(this.servers.resolve("sculk-26.2-server")));
        assertClean();
    }

    @Test void freshBatchCanBeRepeatedWithoutDuplicatingProfilesOrImplicitRecoveryFlags() throws Exception {
        assertTrue(run("all").succeeded());
        var before = profiles();
        assertTrue(run("all").succeeded());
        assertEquals(before, profiles());
        assertClean();
    }

    @Test void buildFailureStopsLaterVersionsAndReportsCommittedArtifactPaths() throws Exception {
        this.failBuild = "26.2";
        var failure = assertThrows(PartialInstallException.class, () -> run("all", "--reinstall"));
        assertTrue(failure.getMessage().contains("[26.1, 26.1.1, 26.1.2]"));
        assertEquals(List.of("26.1", "26.1.1", "26.1.2", "26.2"), this.prepared);
        assertInstalled(STABLE.subList(0, 3));
        assertEquals(6, failure.events().stream().filter(event -> event.type().equals("artifact")).count());
        for (var event : failure.events()) {
            if (event.type().equals("artifact")) assertTrue(Files.isRegularFile(Path.of(event.fields().get("path").asString())));
        }
        assertFalse(Files.exists(this.servers.resolve("sculk-26.3-server")));
        assertClean();
    }

    @Test void failedServerPublicationReportsTheActualCommittedClientAndCleansInputs() throws Exception {
        this.failServer = "26.1";
        var failure = assertThrows(PartialInstallException.class, () -> run("all", "--reinstall"));
        var artifact = failure.events().stream().filter(event -> event.type().equals("artifact")).findFirst().orElseThrow();
        assertEquals(this.minecraft.resolve("versions/sculk-26.1/sculk-26.1.jar").toString(),
            artifact.fields().get("path").asString());
        assertTrue(Files.isRegularFile(Path.of(artifact.fields().get("path").asString())));
        assertEquals(List.of("26.1"), this.prepared);
        assertClean();
    }

    @Test void failedProfilePersistenceRollsBackAndDoesNotPublishAnyServer() throws Exception {
        String before = Files.readString(this.minecraft.resolve("launcher_profiles.json"));
        this.failProfiles = true;
        assertThrows(PatcherException.class, () -> run("all", "--reinstall"));
        assertEquals(before, Files.readString(this.minecraft.resolve("launcher_profiles.json")));
        assertFalse(Files.exists(this.servers.resolve("sculk-26.1-server")));
        assertEquals(List.of("26.1"), this.prepared);
        assertClean();
    }

    @Test void rejectsAnUnownedLaterServerDestinationBeforePublishingAnyVersion() throws Exception {
        Path foreign = this.servers.resolve("sculk-26.3-server/unknown.txt");
        Files.createDirectories(foreign.getParent());
        Files.writeString(foreign, "preserve");
        assertThrows(PatcherException.class, () -> run("all", "--reinstall"));
        assertTrue(this.prepared.isEmpty());
        assertEquals("preserve", Files.readString(foreign));
        assertEquals(1, profiles().values().size());
        assertClean();
    }

    @Test void serverInstallationInsideTheSourceWorkspaceFailsBeforeAnyDownloadOrPublication() throws Exception {
        for (String mode : List.of("--install-all", "--install-server")) {
            var command = new InstallerArgumentsParser().parse(new String[] {
                mode, "--version", mode.equals("--install-all") ? "all" : "26.3",
                "--workspace", this.workspace.toString(), "--server-dir", this.workspace.resolve("servers").toString()
            }).command();
            var failure = assertThrows(PatcherException.class, () -> newHandler().handle(command));
            assertTrue(failure.getMessage().contains("outside the source workspace"));
            assertTrue(this.leasedInputs.isEmpty());
            assertTrue(this.prepared.isEmpty());
        }
        assertEquals(1, profiles().values().size());
        assertClean();
    }

    private InstallerExecutionResult run(String version, String... flags) {
        var args = new ArrayList<>(List.of("--install-all", "--version", version,
            "--workspace", this.workspace.toString(), "--minecraft-dir", this.minecraft.toString(),
            "--server-dir", this.servers.toString()));
        args.addAll(List.of(flags));
        // A fresh reporter per invocation, just as SculkInstaller.main creates one per process.
        return newHandler().handle(new InstallerArgumentsParser().parse(args.toArray(String[]::new)).command());
    }

    private void assertInstalled(List<String> versions) {
        for (String version : versions) {
            assertTrue(Files.isRegularFile(this.minecraft.resolve("versions/sculk-" + version + "/sculk-" + version + ".jar")));
            assertTrue(Files.isRegularFile(this.servers.resolve("sculk-" + version + "-server/sculk-" + version + "-server.jar")));
        }
    }

    private io.sculk.patcher.json.JSONValue.JSONObject profiles() throws IOException {
        return JSONParser.parse(Files.readString(this.minecraft.resolve("launcher_profiles.json"))).asObject().requiredObject("profiles");
    }

    private Instant used(String profile) throws IOException {
        return Instant.parse(profiles().requiredObject(profile).requiredString("lastUsed"));
    }

    private void assertClean() {
        for (Path input : this.leasedInputs) assertFalse(Files.exists(input));
        assertFalse(Files.exists(this.workspace.resolve("_")));
    }

}
