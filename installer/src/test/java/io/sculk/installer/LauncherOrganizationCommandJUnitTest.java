package io.sculk.installer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeComponent;
import io.sculk.patcher.artifact.OfficialArtifactSession;
import io.sculk.patcher.io.HTTPResourceClient;
import io.sculk.patcher.io.SHA1Verifier;
import io.sculk.patcher.io.SHA256Hasher;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.json.JSONParser;
import io.sculk.patcher.json.JSONValue;
import io.sculk.patcher.json.JSONWriter;
import io.sculk.patcher.launcher.LauncherProfileInstaller;
import io.sculk.patcher.launcher.LauncherFixtureFactory;
import io.sculk.patcher.manifest.SupportedVersions;
import io.sculk.patcher.patch.LauncherClientRuntimeBuildResult;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(30)
final class LauncherOrganizationCommandJUnitTest {
    @TempDir Path root;
    Path workspace;
    Path minecraft;
    boolean failPublication;
    InstallerCommandHandler handler;

    @BeforeEach void setup() throws Exception {
        this.workspace = this.root.resolve("workspace");
        this.minecraft = this.root.resolve("launcher");
        Files.createDirectories(this.workspace.resolve("manifests"));
        for (String file : List.of("supported-versions.json", "validation-status.json")) {
            Files.copy(Path.of("..", "manifests", file), this.workspace.resolve("manifests").resolve(file));
        }
        byte[] bytes = "synthetic official".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        String sha1 = HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-1").digest(bytes));
        HTTPResourceClient http = new HTTPResourceClient() {
            public String getString(URI uri) {
                if (uri.getPath().endsWith("version_manifest_v2.json")) {
                    return "{\"versions\":[" + String.join(",", List.of("26.1", "26.2", "26.3").stream()
                        .map(id -> "{\"id\":\""+id+"\",\"type\":\"release\",\"url\":\"https://example.invalid/"+id+"\"}").toList()) + "]}";
                }
                return "{\"id\":\""+uri.getPath().substring(1)+"\",\"type\":\"release\",\"downloads\":{\"client\":{\"url\":\"https://example.invalid/client.jar\",\"sha1\":\""+sha1+"\",\"size\":"+bytes.length+"}}}";
            }
            public void downloadTo(URI uri, Path destination) throws IOException { Files.write(destination, bytes); }
        };
        this.handler = new InstallerCommandHandler(InstallerProgressReporter.noOp(), http) {
            @Override LauncherClientRuntimeBuildResult prepareClientRuntime(InstallerCommandOptions options,
                SupportedVersions versions, SHA1Verifier sha1, WorkspacePathValidator validator, OfficialArtifactSession session) {
                try {
                    Path jar = session.sessionRoot().resolve("synthetic-runtime.jar");
                    try (var zip = new ZipOutputStream(Files.newOutputStream(jar))) { }
                    return new LauncherClientRuntimeBuildResult(options.version(), jar, jar,
                        new SHA256Hasher().sha256(jar), List.of(RuntimeComponent.CLIENT_FRONTEND, RuntimeComponent.INTEGRATED_LOGICAL_SERVER));
                } catch (IOException failure) { throw new PatcherException("Synthetic build failed", failure); }
            }
            @Override LauncherProfileInstaller launcherInstaller(SupportedVersions versions, WorkspacePathValidator validator) {
                return LauncherFixtureFactory.create(versions, validator, () -> failPublication);
            }
        };
    }

    @Test void cliReinstallAndRepairOrderManagedVersionsAndPreserveOtherProfiles() throws Exception {
        for (String version : List.of("26.1", "26.3", "26.2")) this.run(version);
        Path document = this.minecraft.resolve("launcher_profiles.json");
        var before = JSONParser.parse(Files.readString(document)).asObject();
        Map<String, JSONValue> profiles = new LinkedHashMap<>(before.requiredObject("profiles").values());
        var foreign = JSONParser.parse("{\"name\":\"Vanilla\",\"lastVersionId\":\"latest-release\",\"lastUsed\":\"2026-01-01T00:00:00Z\",\"javaArgs\":\"-Xmx3G\"}").asObject();
        profiles.put("vanilla", foreign);
        profiles.put("third-party", foreign);
        profiles.put("unknown-sculk", JSONParser.parse("{\"name\":\"Sculk custom\",\"lastVersionId\":\"custom\"}").asObject());
        Map<String, JSONValue> values = new LinkedHashMap<>(before.values());
        values.put("profiles", new JSONValue.JSONObject(profiles));
        Files.writeString(document, JSONWriter.write(new JSONValue.JSONObject(values)));
        for (String authorization : List.of("--reinstall", "--repair", "--reinstall")) {
            this.run("26.1", authorization);
            var after = JSONParser.parse(Files.readString(document)).asObject().requiredObject("profiles");
            assertEquals(6, after.values().size());
            for (String key : List.of("vanilla", "third-party", "unknown-sculk")) assertEquals(profiles.get(key), after.required(key));
            assertTrue(used(after, "26.3").isAfter(used(after, "26.2")));
            assertTrue(used(after, "26.2").isAfter(used(after, "26.1")));
        }
    }

    @Test void cliInitialInstallDoesNotRewriteOtherProfilesHistory() throws Exception {
        this.run("26.2");
        var before = JSONParser.parse(Files.readString(this.minecraft.resolve("launcher_profiles.json"))).asObject().requiredObject("profiles").required("sculk-26.2");
        this.run("26.3");
        var after = JSONParser.parse(Files.readString(this.minecraft.resolve("launcher_profiles.json"))).asObject().requiredObject("profiles");
        assertEquals(before, after.required("sculk-26.2"));
    }

    @Test void failedPersistenceRollsBackAndNextCliRepairRecovers() throws Exception {
        this.run("26.2");
        Path document = this.minecraft.resolve("launcher_profiles.json");
        byte[] before = Files.readAllBytes(document);
        this.failPublication = true;
        assertThrows(PatcherException.class, () -> this.run("26.2", "--reinstall"));
        assertArrayEquals(before, Files.readAllBytes(document));
        this.failPublication = false;
        this.run("26.2", "--repair");
    }

    @Test void malformedAndDuplicateJsonFailWithoutChangingTheDocument() throws Exception {
        for (String text : List.of("{broken", "{\"profiles\":{},\"profiles\":{}}")) {
            Files.createDirectories(this.minecraft);
            Path document = this.minecraft.resolve("launcher_profiles.json");
            Files.writeString(document, text);
            assertThrows(PatcherException.class, () -> this.run("26.2", "--reinstall"));
            assertEquals(text, Files.readString(document));
        }
    }

    @Test void conflictingProfileIdentifierFailsClosed() throws Exception {
        Files.createDirectories(this.minecraft);
        String text = "{\"profiles\":{\"sculk-26.2\":{\"name\":\"Foreign\",\"lastVersionId\":\"vanilla\"}}}";
        Path document = this.minecraft.resolve("launcher_profiles.json");
        Files.writeString(document, text);
        assertThrows(PatcherException.class, () -> this.run("26.2", "--reinstall"));
        assertEquals(text, Files.readString(document));
    }

    private void run(String version, String... flags) {
        List<String> arguments = new ArrayList<>(List.of("--install-client", "--version", version,
            "--workspace", this.workspace.toString(), "--minecraft-dir", this.minecraft.toString()));
        arguments.addAll(List.of(flags));
        assertTrue(this.handler.handle(new InstallerArgumentsParser().parse(arguments.toArray(String[]::new)).command()).succeeded());
    }

    private static Instant used(JSONValue.JSONObject profiles, String version) {
        return Instant.parse(profiles.requiredObject("sculk-"+version).requiredString("lastUsed"));
    }
}
