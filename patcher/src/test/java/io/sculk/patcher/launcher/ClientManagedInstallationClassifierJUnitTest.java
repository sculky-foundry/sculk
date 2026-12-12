package io.sculk.patcher.launcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.io.SHA256Hasher;
import io.sculk.patcher.io.WorkspacePathValidator;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Tag("unit")
@Timeout(30)
final class ClientManagedInstallationClassifierJUnitTest {
    private static final String VERSION = "26.1";
    private static final String SOURCE_VERSION = "26.1";
    private static final String VERSION_ID = "sculk-26.1";
    private static final String PROFILE_NAME = "Sculk 26.1";
    private static final String PUBLICATION_ID = "publication-001";

    @TempDir
    Path root;

    private final ClientManagedInstallationClassifier classifier =
        new ClientManagedInstallationClassifier(new WorkspacePathValidator());
    private final LauncherProfileService profileService = new LauncherProfileService();
    private final SHA256Hasher sha256Hasher = new SHA256Hasher();

    @Test
    void missingInstallationIsMissing() {
        assertEquals(
            ClientManagedInstallationClassifier.Status.MISSING,
            this.classify(Optional.empty()).status()
        );
    }

    @Test
    void matchingVersionDirectoryNameOnlyDoesNotEstablishOwnership() throws Exception {
        Files.createDirectories(this.versionDirectory());

        ClientManagedInstallationClassifier.Result result = this.classify(Optional.empty());

        assertEquals(ClientManagedInstallationClassifier.Status.USER_OWNED, result.status());
        assertFalse(result.currentVersionManaged());
    }

    @Test
    void matchingProfileKeyOnlyDoesNotEstablishOwnership() throws Exception {
        this.writeProfiles("""
            {
              "profiles": {
                "sculk-26.1": {
                  "name": "Custom profile",
                  "lastVersionId": "custom-version"
                }
              }
            }
            """);

        ClientManagedInstallationClassifier.Result result = this.classify(Optional.empty());

        assertEquals(ClientManagedInstallationClassifier.Status.USER_OWNED, result.status());
        assertFalse(result.currentProfileManaged());
    }

    @Test
    void matchingDisplayNameOnlyDoesNotEstablishOwnership() throws Exception {
        this.writeProfiles("""
            {
              "profiles": {
                "custom-profile": {
                  "name": "Sculk 26.1",
                  "lastVersionId": "custom-version"
                }
              }
            }
            """);

        assertEquals(
            ClientManagedInstallationClassifier.Status.USER_OWNED,
            this.classify(Optional.empty()).status()
        );
    }

    @Test
    void matchingLastVersionIdOnlyDoesNotEstablishOwnership() throws Exception {
        this.writeProfiles("""
            {
              "profiles": {
                "custom-profile": {
                  "name": "Custom profile",
                  "lastVersionId": "sculk-26.1"
                }
              }
            }
            """);

        assertEquals(
            ClientManagedInstallationClassifier.Status.USER_OWNED,
            this.classify(Optional.empty()).status()
        );
    }

    @Test
    void partialSculkMarkerIsAmbiguous() throws Exception {
        this.writeJar("managed-client");
        String actualHash = this.sha256Hasher.sha256(this.clientJar());
        Files.writeString(this.versionJson(), """
            {
              "id": "sculk-26.1",
              "inheritsFrom": "26.1",
              "jar": "sculk-26.1",
              "sculk": {
                "schemaVersion": 1,
                "target": "client",
                "sha256": "%s"
              }
            }
            """.formatted(actualHash));

        assertEquals(
            ClientManagedInstallationClassifier.Status.AMBIGUOUS,
            this.classify(Optional.of(actualHash)).status()
        );
    }

    @Test
    void coherentPriorSourceVersionIsStaleManaged() throws Exception {
        String actualHash = this.writeManagedVersion(PUBLICATION_ID);
        this.writeManagedProfile(PUBLICATION_ID);
        String json = Files.readString(this.versionJson())
            .replace("\"inheritsFrom\": \"26.1\"", "\"inheritsFrom\": \"26.1-pre-1\"")
            .replace("\"sourceVersion\": \"26.1\"", "\"sourceVersion\": \"26.1-pre-1\"");
        Files.writeString(this.versionJson(), json);
        String profiles = Files.readString(this.minecraftDirectory().resolve("launcher_profiles.json"))
            .replace("\"sourceVersion\": \"26.1\"", "\"sourceVersion\": \"26.1-pre-1\"");
        Files.writeString(this.minecraftDirectory().resolve("launcher_profiles.json"), profiles);

        assertEquals(
            ClientManagedInstallationClassifier.Status.STALE_MANAGED,
            this.classify(Optional.of(actualHash)).status()
        );
    }

    @Test
    void inconsistentMarkerAndInheritedSourceRemainAmbiguous() throws Exception {
        String actualHash = this.writeManagedVersion(PUBLICATION_ID);
        String json = Files.readString(this.versionJson())
            .replace("\"sourceVersion\": \"26.1\"", "\"sourceVersion\": \"26.1-pre-1\"");
        Files.writeString(this.versionJson(), json);

        assertEquals(
            ClientManagedInstallationClassifier.Status.AMBIGUOUS,
            this.classify(Optional.of(actualHash)).status()
        );
    }

    @Test
    void unrelatedManagedClientProfileDoesNotContaminateRequestedVersion() throws Exception {
        String actualHash = this.writeManagedVersion(PUBLICATION_ID);
        this.writeManagedProfile(PUBLICATION_ID);
        String profiles = Files.readString(this.minecraftDirectory().resolve("launcher_profiles.json"))
            .replace("\n  }\n}", """
                ,
                    "sculk-26.2": {
                      "name": "Sculk 26.2",
                      "type": "custom",
                      "lastVersionId": "sculk-26.2",
                      "sculk": {
                        "schemaVersion": 1,
                        "target": "client",
                        "version": "26.2",
                        "sourceVersion": "26.2",
                        "versionId": "sculk-26.2",
                        "publicationId": "other-publication"
                      }
                    }
                  }
                }
                """);
        Files.writeString(this.minecraftDirectory().resolve("launcher_profiles.json"), profiles);

        assertEquals(
            ClientManagedInstallationClassifier.Status.STRONGLY_MANAGED,
            this.classify(Optional.of(actualHash)).status()
        );
    }

    @Test
    void markerWithWrongTargetIsAmbiguous() throws Exception {
        String actualHash = this.writeManagedVersion(PUBLICATION_ID);
        String json = Files.readString(this.versionJson())
            .replace("\"target\": \"client\"", "\"target\": \"server\"");
        Files.writeString(this.versionJson(), json);

        assertEquals(
            ClientManagedInstallationClassifier.Status.AMBIGUOUS,
            this.classify(Optional.of(actualHash)).status()
        );
    }

    @Test
    void managedInstallationWithModifiedJarIsStaleManaged() throws Exception {
        String originalHash = this.writeManagedVersion(PUBLICATION_ID);
        this.writeManagedProfile(PUBLICATION_ID);
        Files.writeString(this.clientJar(), "modified-client");

        ClientManagedInstallationClassifier.Result result =
            this.classify(Optional.of(originalHash));

        assertEquals(ClientManagedInstallationClassifier.Status.STALE_MANAGED, result.status());
        assertTrue(result.currentVersionManaged());
        assertTrue(result.currentProfileManaged());
        assertFalse(result.exactRuntime());
    }

    @Test
    void publicationMismatchIsNotStronglyManaged() throws Exception {
        String actualHash = this.writeManagedVersion("version-publication");
        this.writeManagedProfile("profile-publication");

        ClientManagedInstallationClassifier.Result result =
            this.classify(Optional.of(actualHash));

        assertEquals(ClientManagedInstallationClassifier.Status.STALE_MANAGED, result.status());
        assertFalse(result.status() == ClientManagedInstallationClassifier.Status.STRONGLY_MANAGED);
    }

    @Test
    void validManagedInstallationIsStronglyManaged() throws Exception {
        String actualHash = this.writeManagedVersion(PUBLICATION_ID);
        this.writeManagedProfile(PUBLICATION_ID);

        ClientManagedInstallationClassifier.Result result =
            this.classify(Optional.of(actualHash));

        assertEquals(ClientManagedInstallationClassifier.Status.STRONGLY_MANAGED, result.status());
        assertTrue(result.exactRuntime());
        assertTrue(result.currentVersionManaged());
        assertTrue(result.currentProfileManaged());
        assertEquals(Optional.of(PUBLICATION_ID), result.publicationID());
        assertEquals(Optional.of(VERSION_ID), result.managedProfileKey());
    }

    @Test
    void expectedRuntimeMismatchMakesOtherwiseManagedInstallationStale() throws Exception {
        this.writeManagedVersion(PUBLICATION_ID);
        this.writeManagedProfile(PUBLICATION_ID);

        ClientManagedInstallationClassifier.Result result =
            this.classify(Optional.of("0".repeat(64)));

        assertEquals(ClientManagedInstallationClassifier.Status.STALE_MANAGED, result.status());
        assertFalse(result.exactRuntime());
    }

    private ClientManagedInstallationClassifier.Result classify(
        final Optional<String> expectedHash
    ) {
        return this.classifier.classify(
            this.minecraftDirectory(),
            VERSION,
            SOURCE_VERSION,
            expectedHash
        );
    }

    private String writeManagedVersion(final String publicationID) throws Exception {
        this.writeJar("managed-client");
        String actualHash = this.sha256Hasher.sha256(this.clientJar());
        Files.writeString(
            this.versionJson(),
            this.profileService.versionJson(
                VERSION,
                SOURCE_VERSION,
                actualHash,
                publicationID
            )
        );
        return actualHash;
    }

    private void writeManagedProfile(final String publicationID) throws Exception {
        this.writeProfiles("""
            {
              "profiles": {
                "%s": {
                  "name": "%s",
                  "type": "custom",
                  "lastVersionId": "%s",
                  "sculk": {
                    "schemaVersion": 1,
                    "target": "client",
                    "version": "%s",
                    "sourceVersion": "%s",
                    "versionId": "%s",
                    "publicationId": "%s"
                  }
                }
              }
            }
            """.formatted(
                VERSION_ID,
                PROFILE_NAME,
                VERSION_ID,
                VERSION,
                SOURCE_VERSION,
                VERSION_ID,
                publicationID
            ));
    }

    private void writeProfiles(final String json) throws Exception {
        Files.createDirectories(this.minecraftDirectory());
        Files.writeString(this.minecraftDirectory().resolve("launcher_profiles.json"), json);
    }

    private void writeJar(final String content) throws Exception {
        Files.createDirectories(this.versionDirectory());
        Files.writeString(this.clientJar(), content);
    }

    private Path minecraftDirectory() {
        return this.root.resolve(".minecraft");
    }

    private Path versionDirectory() {
        return this.minecraftDirectory().resolve(Path.of("versions", VERSION_ID));
    }

    private Path clientJar() {
        return this.versionDirectory().resolve(VERSION_ID + ".jar");
    }

    private Path versionJson() {
        return this.versionDirectory().resolve(VERSION_ID + ".json");
    }
}
