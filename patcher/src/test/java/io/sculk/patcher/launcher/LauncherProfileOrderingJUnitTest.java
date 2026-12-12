package io.sculk.patcher.launcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.json.JSONParser;
import io.sculk.patcher.json.JSONValue;
import io.sculk.patcher.json.JSONWriter;
import io.sculk.patcher.manifest.SupportedVersion;
import io.sculk.patcher.manifest.SupportedVersions;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Tag("unit")
@Timeout(30)
final class LauncherProfileOrderingJUnitTest {
    @TempDir
    Path root;

    @Test
    void requestedOrderingUsesNumericVersionsAndPreservesUnverifiedProfilesAndBackup() throws Exception {
        Path minecraft = this.root.resolve("minecraft");
        Path jar = this.root.resolve("client.jar");
        Files.writeString(jar, "synthetic runtime");
        var versions = new SupportedVersions(List.of(version("26.2"), version("26.10"), version("26.4")));
        var installer = new LauncherProfileInstaller(versions, new WorkspacePathValidator(),
            () -> { }, LauncherInstallTransactionObserver.NONE);
        for (String id : List.of("26.2", "26.10", "26.4")) {
            installer.install(new LauncherProfileInstallRequest(id, false, this.root, jar, minecraft, false, false));
        }
        Path profilesPath = minecraft.resolve("launcher_profiles.json");
        var before = JSONParser.parse(Files.readString(profilesPath)).asObject();
        Map<String, JSONValue> profiles = new LinkedHashMap<>(before.requiredObject("profiles").values());
        var unverified = JSONParser.parse("""
            {"name":"Sculk custom","lastVersionId":"custom","lastUsed":"2026-01-01T00:00:00Z"}
            """).asObject();
        var vanilla = JSONParser.parse("""
            {"name":"Vanilla","lastVersionId":"latest-release","lastUsed":"2026-02-01T00:00:00Z"}
            """).asObject();
        profiles.put("unverified", unverified);
        profiles.put("vanilla", vanilla);
        Map<String, JSONValue> userSettings = new LinkedHashMap<>(profiles.get("sculk-26.2").asObject().values());
        userSettings.put("javaArgs", new JSONValue.JSONString("-Xmx4G"));
        profiles.put("sculk-26.2", new JSONValue.JSONObject(userSettings));
        Map<String, JSONValue> values = new LinkedHashMap<>(before.values());
        values.put("profiles", new JSONValue.JSONObject(profiles));
        Files.writeString(profilesPath, JSONWriter.write(new JSONValue.JSONObject(values)));
        byte[] original = Files.readAllBytes(profilesPath);

        var result = installer.installAndOrganizeProfiles(new LauncherProfileInstallRequest(
            "26.2", false, this.root, jar, minecraft, true, false));

        var after = JSONParser.parse(Files.readString(profilesPath)).asObject();
        var ordered = after.requiredObject("profiles");
        assertTrue(lastUsed(ordered, "26.10").isAfter(lastUsed(ordered, "26.4")));
        assertTrue(lastUsed(ordered, "26.4").isAfter(lastUsed(ordered, "26.2")));
        assertEquals(unverified, ordered.requiredObject("unverified"));
        assertEquals(vanilla, ordered.requiredObject("vanilla"));
        assertEquals("-Xmx4G", ordered.requiredObject("sculk-26.2").requiredString("javaArgs"));
        assertEquals("ByLastPlayed", after.requiredObject("settings").requiredString("profileSorting"));
        org.junit.jupiter.api.Assertions.assertArrayEquals(original, Files.readAllBytes(result.backupLauncherProfiles()));
    }

    private static Instant lastUsed(final JSONValue.JSONObject profiles, final String version) {
        return Instant.parse(profiles.requiredObject("sculk-" + version).requiredString("lastUsed"));
    }

    private static SupportedVersion version(final String id) {
        return new SupportedVersion(id, Pattern.compile(Pattern.quote(id)), id, true,
            Set.of(RuntimeTarget.CLIENT), Map.of());
    }
}
