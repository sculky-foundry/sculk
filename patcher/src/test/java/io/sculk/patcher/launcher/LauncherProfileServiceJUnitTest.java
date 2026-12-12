package io.sculk.patcher.launcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.json.JSONParser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Tag("unit")
@Timeout(30)
final class LauncherProfileServiceJUnitTest {
    private static final String PUBLICATION_ID = "test-publication-001";

    @TempDir
    Path root;

    private final LauncherProfileService service = new LauncherProfileService();

    @Test
    void requestedOrderingUsesDistinctWholeSecondsForLauncherRoundTrips() throws Exception {
        Path launcherProfiles = this.root.resolve("launcher_profiles.json");
        Files.writeString(launcherProfiles, """
            {"profiles":{"sculk-26.3":{"name":"Sculk 26.3","lastVersionId":"sculk-26.3"},
              "vanilla":{"lastUsed":"2020-01-01T00:00:00Z"}}}
            """);
        var document = this.service.updatedProfiles(this.service.readSnapshot(launcherProfiles),
            this.plan("26.4", "26.4-snapshot-5"), "26.4-snapshot-5", PUBLICATION_ID, Optional.empty());
        var ordered = this.service.orderedProfiles(document, List.of("sculk-26.4-preview", "sculk-26.3"),
            Instant.parse("2026-10-29T12:00:00.999999999Z"));
        var profiles = JSONParser.parse(ordered.json()).asObject().requiredObject("profiles");
        assertEquals("2026-10-29T12:00:00Z", profiles.requiredObject("sculk-26.4-preview").requiredString("lastUsed"));
        assertEquals("2026-10-29T11:59:59Z", profiles.requiredObject("sculk-26.3").requiredString("lastUsed"));
        assertEquals("2020-01-01T00:00:00Z", profiles.requiredObject("vanilla").requiredString("lastUsed"));
    }

    @Test
    void previewInstallationEnablesSnapshotVisibilityAndPreservesOtherSettings() throws Exception {
        Path launcherProfiles = this.root.resolve("launcher_profiles.json");
        Files.writeString(launcherProfiles, """
            {
              "profiles": {},
              "settings": {
                "enableSnapshots": false,
                "profileSorting": "ByLastPlayed",
                "enableAnalytics": false
              }
            }
            """);
        var updated = this.service.updatedProfiles(
            this.service.readSnapshot(launcherProfiles),
            this.plan("26.4", "26.4-snapshot-5"),
            "26.4-snapshot-5",
            PUBLICATION_ID,
            Optional.empty()
        );
        var document = JSONParser.parse(updated.json()).asObject();
        var settings = document.requiredObject("settings");
        assertTrue(settings.required("enableSnapshots").asBoolean());
        assertFalse(settings.required("enableAnalytics").asBoolean());
        assertEquals("ByLastPlayed", settings.requiredString("profileSorting"));
        assertTrue(document.requiredObject("profiles").requiredObject("sculk-26.4-preview")
            .optional("lastUsed").isEmpty());
    }

    @Test
    void stableInstallationPreservesSnapshotVisibility() throws Exception {
        Path launcherProfiles = this.root.resolve("launcher_profiles.json");
        Files.writeString(launcherProfiles,
            "{\"profiles\":{},\"settings\":{\"enableSnapshots\":false}}");
        var updated = this.service.updatedProfiles(
            this.service.readSnapshot(launcherProfiles),
            this.plan("26.3", "26.3"),
            "26.3",
            PUBLICATION_ID,
            Optional.empty()
        );
        assertFalse(JSONParser.parse(updated.json()).asObject().requiredObject("settings")
            .required("enableSnapshots").asBoolean());
    }

    @Test
    void preservesUnknownAndUserProfileFieldsWhileRemovingJavaOverride() throws Exception {
        Path launcherProfiles = this.root.resolve("launcher_profiles.json");
        Files.writeString(launcherProfiles, """
            {
              "clientToken": "preserve-root",
              "profiles": {
                "sculk-26.1": {
                  "name": "Sculk 26.1",
                  "type": "custom",
                  "lastVersionId": "sculk-26.1",
                  "javaArgs": "-Xmx3G",
                  "javaDir": "C:\\\\Program Files\\\\Java\\\\bin\\\\javaw.exe",
                  "lastUsed": "2026-01-01T00:00:00Z",
                  "customField": "preserve-profile"
                },
                "vanilla": {
                  "name": "Vanilla",
                  "lastVersionId": "26.1"
                }
              }
            }
            """);
        LauncherProfilePlan plan = this.plan("26.1", "26.1");
        LauncherProfileService.ProfileSnapshot snapshot = this.service.readSnapshot(launcherProfiles);

        LauncherProfileService.ProfileDocument first = this.service.updatedProfiles(
            snapshot,
            plan,
            "26.1",
            PUBLICATION_ID,
            Optional.of("sculk-26.1")
        );
        LauncherProfileService.ProfileDocument second = this.service.updatedProfiles(
            snapshot,
            plan,
            "26.1",
            PUBLICATION_ID,
            Optional.of("sculk-26.1")
        );

        assertEquals(first, second);
        var rootDocument = JSONParser.parse(first.json()).asObject();
        assertEquals("preserve-root", rootDocument.requiredString("clientToken"));
        var profiles = rootDocument.requiredObject("profiles");
        var profile = profiles.requiredObject("sculk-26.1");
        assertEquals("-Xmx3G", profile.requiredString("javaArgs"));
        assertEquals("2026-01-01T00:00:00Z", profile.requiredString("lastUsed"));
        assertEquals("preserve-profile", profile.requiredString("customField"));
        assertTrue(profile.optional("javaDir").isEmpty());
        assertEquals("Vanilla", profiles.requiredObject("vanilla").requiredString("name"));
        this.service.validateUpdatedProfiles(
            first.json(),
            "in-memory profile",
            plan,
            "26.1",
            PUBLICATION_ID
        );
    }

    @Test
    void migratesLegacyPreviewProfileToCanonicalIdentity() throws Exception {
        Path launcherProfiles = this.root.resolve("launcher_profiles.json");
        Files.writeString(launcherProfiles, """
            {
              "profiles": {
                "sculk-26.3": {
                  "name": "Sculk 26.3",
                  "type": "custom",
                  "lastVersionId": "sculk-26.3",
                  "javaArgs": "-Xmx4G",
                  "lastUsed": "2026-02-01T00:00:00Z"
                }
              }
            }
            """);
        String sourceVersion = "26.3-rc-2";
        LauncherProfilePlan plan = this.plan("26.3", sourceVersion);

        LauncherProfileService.ProfileDocument updated = this.service.updatedProfiles(
            this.service.readSnapshot(launcherProfiles),
            plan,
            sourceVersion,
            PUBLICATION_ID,
            Optional.of("sculk-26.3")
        );

        var profiles = JSONParser.parse(updated.json()).asObject().requiredObject("profiles");
        assertFalse(profiles.values().containsKey("sculk-26.3"));
        var profile = profiles.requiredObject("sculk-26.3-preview");
        assertEquals("Sculk 26.3 Preview", profile.requiredString("name"));
        assertEquals("sculk-26.3-preview", profile.requiredString("lastVersionId"));
        assertEquals("-Xmx4G", profile.requiredString("javaArgs"));
        assertEquals("2026-02-01T00:00:00Z", profile.requiredString("lastUsed"));
    }

    @Test
    void documentValidationRejectsChangedVersionAndProfileIdentity() {
        LauncherProfilePlan plan = this.plan("26.1", "26.1");
        String clientJarSHA256 = "a".repeat(64);
        String validVersion = this.service.versionJson(
            "26.1",
            "26.1",
            clientJarSHA256,
            PUBLICATION_ID
        );
        this.service.validateVersionJson(
            validVersion,
            "valid version",
            plan,
            "26.1",
            clientJarSHA256,
            PUBLICATION_ID
        );

        String wrongTarget = validVersion.replace("\"client\"", "\"server\"");
        assertThrows(PatcherException.class, () -> this.service.validateVersionJson(
            wrongTarget,
            "changed target",
            plan,
            "26.1",
            clientJarSHA256,
            PUBLICATION_ID
        ));

        String wrongProfile = """
            {
              "profiles": {
                "sculk-26.1": {
                  "name": "Another profile",
                  "lastVersionId": "sculk-26.1",
                  "sculk": {
                    "schemaVersion": 1,
                    "target": "client",
                    "version": "26.1",
                    "sourceVersion": "26.1",
                    "versionId": "sculk-26.1",
                    "publicationId": "test-publication-001"
                  }
                }
              }
            }
            """;
        assertThrows(PatcherException.class, () -> this.service.validateUpdatedProfiles(
            wrongProfile,
            "changed profile",
            plan,
            "26.1",
            PUBLICATION_ID
        ));
    }

    @Test
    void snapshotReadAndPublicationRecheckFailClosed() throws Exception {
        Path launcherProfiles = this.root.resolve("launcher_profiles.json");
        Files.writeString(launcherProfiles, "{\"profiles\":{}}");
        LauncherProfileService.ProfileSnapshot snapshot = this.service.readSnapshot(launcherProfiles);

        Files.writeString(launcherProfiles, "{\"profiles\":{},\"changed\":true}");

        assertThrows(
            PatcherException.class,
            () -> this.service.requireUnchanged(launcherProfiles, snapshot)
        );
        Files.writeString(launcherProfiles, "not-json", StandardCharsets.UTF_8);
        assertThrows(PatcherException.class, () -> this.service.readSnapshot(launcherProfiles));
    }

    private LauncherProfilePlan plan(final String version, final String sourceVersion) {
        String versionId = SculkLauncherVersionIDs.versionId(version, sourceVersion);
        Path minecraft = this.root.resolve(".minecraft");
        Path versionDirectory = minecraft.resolve(Path.of("versions", versionId));
        return new LauncherProfilePlan(
            version,
            minecraft,
            versionDirectory,
            versionDirectory.resolve(versionId + ".jar"),
            versionDirectory.resolve(versionId + ".json"),
            minecraft.resolve("launcher_profiles.json"),
            Optional.empty(),
            SculkLauncherVersionIDs.profileName(version, sourceVersion),
            true,
            true,
            LauncherProfilePlan.Decision.REPAIR
        );
    }
}
