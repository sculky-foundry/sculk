package io.sculk.patcher.launcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeComponent;
import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.io.SHA256Hasher;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.json.JSONParser;
import io.sculk.patcher.manifest.SupportedVersion;
import io.sculk.patcher.manifest.SupportedVersions;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

@Tag("unit")
@Timeout(30)
final class LauncherInstallCrashRecoveryJUnitTest {
    private static final String ORIGINAL_PUBLICATION_ID = "original-publication-001";
    private static final String ORIGINAL_PROFILE = """
        {
          "profiles": {
            "sculk-26.1": {
              "name": "Sculk 26.1",
              "type": "custom",
              "lastVersionId": "sculk-26.1",
              "javaArgs": "-Xmx3G",
              "javaDir": "C:\\\\Program Files\\\\Java\\\\jdk-26\\\\bin\\\\javaw.exe",
              "lastUsed": "2026-01-01T00:00:00Z",
              "sculk": {
                "schemaVersion": 1,
                "target": "client",
                "version": "26.1",
                "sourceVersion": "26.1",
                "versionId": "sculk-26.1",
                "publicationId": "original-publication-001"
              }
            }
          }
        }
        """;

    @TempDir
    Path root;

    @ParameterizedTest(name = "recovers after abrupt termination at {0}")
    @EnumSource(
        value = LauncherInstallTransactionStage.class,
        names = {
            "PREVIOUS_VERSION_STAGED",
            "VERSION_PUBLISHED",
            "PROFILE_PUBLISHED",
            "PUBLICATION_VALIDATED"
        }
    )
    void recoversInterruptedPublication(final LauncherInstallTransactionStage failureStage)
        throws Exception {
        Fixture fixture = fixture(this.root.resolve(failureStage.name()));
        LauncherProfileInstaller installer = installer(fixture, failureStage);

        assertThrows(SimulatedProcessTermination.class, () -> installer.install(fixture.request()));
        assertTrue(hasActiveTransaction(fixture.minecraft()));

        LauncherInstallTransactionRecovery recovery = new LauncherInstallTransactionRecovery(
            new WorkspacePathValidator()
        );
        recovery.recover(fixture.minecraft());
        recovery.recover(fixture.minecraft());

        assertEquals(ORIGINAL_PROFILE, Files.readString(fixture.launcherProfiles()));
        assertEquals("old-client", Files.readString(fixture.oldClientJar()));
        assertEquals("preserve", Files.readString(fixture.versionDirectory().resolve("keep.txt")));
        assertFalse(hasActiveTransaction(fixture.minecraft()));
        assertEquals("ROLLED_BACK", reportStatus(fixture.minecraft()));
    }

    @Test
    void preservesValidatedCommitWhenCommitReportWasDurable() throws Exception {
        Fixture fixture = fixture(this.root.resolve("committed"));
        LauncherProfileInstaller installer = installer(
            fixture,
            LauncherInstallTransactionStage.COMMIT_RECORDED
        );

        assertThrows(SimulatedProcessTermination.class, () -> installer.install(fixture.request()));
        assertEquals("COMMITTED", reportStatus(fixture.minecraft()));
        assertTrue(hasActiveTransaction(fixture.minecraft()));

        new LauncherInstallTransactionRecovery(new WorkspacePathValidator())
            .recover(fixture.minecraft());

        assertEquals("new-client", Files.readString(fixture.oldClientJar()));
        assertFalse(Files.exists(fixture.versionDirectory().resolve("keep.txt")));
        var profile = JSONParser.parse(Files.readString(fixture.launcherProfiles()))
            .asObject()
            .requiredObject("profiles")
            .requiredObject("sculk-26.1");
        assertEquals("-Xmx3G", profile.requiredString("javaArgs"));
        assertTrue(profile.optional("javaDir").isEmpty());
        assertEquals("2026-01-01T00:00:00Z", profile.requiredString("lastUsed"));
        assertFalse(hasActiveTransaction(fixture.minecraft()));
        assertEquals("COMMITTED", reportStatus(fixture.minecraft()));
    }

    @Test
    void refusesToOverwriteConcurrentProfileChange() throws Exception {
        Fixture fixture = fixture(this.root.resolve("concurrent-profile"));
        LauncherProfileInstaller installer = installer(
            fixture,
            LauncherInstallTransactionStage.PROFILE_PUBLISHED
        );
        assertThrows(SimulatedProcessTermination.class, () -> installer.install(fixture.request()));

        String concurrentProfile = "{\"profiles\":{\"user\":{\"name\":\"Concurrent\"}}}";
        Files.writeString(fixture.launcherProfiles(), concurrentProfile);
        LauncherInstallTransactionRecovery recovery = new LauncherInstallTransactionRecovery(
            new WorkspacePathValidator()
        );

        assertThrows(PatcherException.class, () -> recovery.recover(fixture.minecraft()));
        assertEquals(concurrentProfile, Files.readString(fixture.launcherProfiles()));
        assertTrue(hasActiveTransaction(fixture.minecraft()));
    }

    @Test
    void recoveryRunsBeforeTheNextGeneratedJarIsRequired() throws Exception {
        Fixture fixture = fixture(this.root.resolve("missing-next-source"));
        LauncherProfileInstaller interrupted = installer(
            fixture,
            LauncherInstallTransactionStage.VERSION_PUBLISHED
        );
        assertThrows(SimulatedProcessTermination.class, () -> interrupted.install(fixture.request()));

        Path generatedJar = fixture.request().workspace().resolve(Path.of(
            ".generated",
            "runtime",
            "26.1",
            "client",
            "sculk-26.1-client.jar"
        ));
        Files.delete(generatedJar);
        LauncherProfileInstaller next = new LauncherProfileInstaller(
            supportedVersions(),
            new WorkspacePathValidator(),
            () -> { },
            LauncherInstallTransactionObserver.NONE
        );

        assertThrows(PatcherException.class, () -> next.install(fixture.request()));
        assertEquals(ORIGINAL_PROFILE, Files.readString(fixture.launcherProfiles()));
        assertEquals("old-client", Files.readString(fixture.oldClientJar()));
        assertFalse(hasActiveTransaction(fixture.minecraft()));
        assertEquals("ROLLED_BACK", reportStatus(fixture.minecraft()));
    }

    @Test
    void rejectsUnknownJournalFields() throws Exception {
        Fixture fixture = fixture(this.root.resolve("unknown-journal-field"));
        LauncherProfileInstaller interrupted = installer(
            fixture,
            LauncherInstallTransactionStage.VERSION_PUBLISHED
        );
        assertThrows(SimulatedProcessTermination.class, () -> interrupted.install(fixture.request()));

        Path metadata = singleActiveTransaction(fixture.minecraft())
            .resolve("transaction-metadata.json");
        String json = Files.readString(metadata);
        Files.writeString(metadata, json.substring(0, json.length() - 1) + ",\"unexpected\":true}");

        LauncherInstallTransactionRecovery recovery = new LauncherInstallTransactionRecovery(
            new WorkspacePathValidator()
        );
        assertThrows(PatcherException.class, () -> recovery.recover(fixture.minecraft()));
        assertTrue(hasActiveTransaction(fixture.minecraft()));
    }

    private static LauncherProfileInstaller installer(
        final Fixture fixture,
        final LauncherInstallTransactionStage failureStage
    ) {
        return new LauncherProfileInstaller(
            supportedVersions(),
            new WorkspacePathValidator(),
            () -> { },
            stage -> {
                if (stage == failureStage) {
                    throw new SimulatedProcessTermination(stage);
                }
            }
        );
    }

    private static Fixture fixture(final Path root) throws Exception {
        Path workspace = root.resolve("workspace");
        Path minecraft = root.resolve(".minecraft");
        Path launcherProfiles = minecraft.resolve("launcher_profiles.json");
        Path versionDirectory = minecraft.resolve(Path.of("versions", "sculk-26.1"));
        Path oldClientJar = versionDirectory.resolve("sculk-26.1.jar");
        Files.createDirectories(versionDirectory);
        Files.writeString(launcherProfiles, ORIGINAL_PROFILE);
        Files.writeString(oldClientJar, "old-client");
        String oldClientJarSHA256 = new SHA256Hasher().sha256(oldClientJar);
        String originalVersionJson = new LauncherProfileService().versionJson(
            "26.1",
            "26.1",
            oldClientJarSHA256,
            ORIGINAL_PUBLICATION_ID
        );
        Files.writeString(
            versionDirectory.resolve("sculk-26.1.json"),
            originalVersionJson
        );
        Files.writeString(versionDirectory.resolve("keep.txt"), "preserve");

        Path generatedJar = workspace.resolve(Path.of(
            ".generated",
            "runtime",
            "26.1",
            "client",
            "sculk-26.1-client.jar"
        ));
        Files.createDirectories(generatedJar.getParent());
        Files.writeString(generatedJar, "new-client");
        return new Fixture(
            minecraft,
            launcherProfiles,
            versionDirectory,
            oldClientJar,
            new LauncherProfileInstallRequest(
                "26.1",
                false,
                workspace,
                generatedJar,
                minecraft,
                true,
                false
            )
        );
    }

    private static SupportedVersions supportedVersions() {
        Map<RuntimeTarget, List<SupportedVersion.ComponentPatchSet>> compositions = new EnumMap<>(RuntimeTarget.class);
        compositions.put(RuntimeTarget.CLIENT, List.of(
            new SupportedVersion.ComponentPatchSet(
                RuntimeComponent.CLIENT_FRONTEND,
                Path.of("patches", "client", "26.1")
            ),
            new SupportedVersion.ComponentPatchSet(
                RuntimeComponent.INTEGRATED_LOGICAL_SERVER,
                Path.of("patches", "components", "integrated-logical-server", "26.1")
            )
        ));
        return new SupportedVersions(List.of(new SupportedVersion(
            "26.1",
            Pattern.compile("^26\\.1$"),
            "26.1",
            true,
            EnumSet.of(RuntimeTarget.CLIENT),
            compositions
        )));
    }

    private static boolean hasActiveTransaction(final Path minecraft) throws Exception {
        Path active = minecraft.resolve(Path.of(".sculk", "launcher-transactions", "active"));
        if (!Files.isDirectory(active)) {
            return false;
        }
        try (Stream<Path> paths = Files.list(active)) {
            return paths.findAny().isPresent();
        }
    }

    private static Path singleActiveTransaction(final Path minecraft) throws Exception {
        Path active = minecraft.resolve(Path.of(".sculk", "launcher-transactions", "active"));
        try (Stream<Path> paths = Files.list(active)) {
            List<Path> found = paths.toList();
            assertEquals(1, found.size());
            return found.getFirst();
        }
    }

    private static String reportStatus(final Path minecraft) throws Exception {
        Path reports = minecraft.resolve(Path.of(".sculk", "launcher-transactions", "reports"));
        try (Stream<Path> paths = Files.list(reports)) {
            List<Path> reportsFound = paths.filter(Files::isRegularFile).toList();
            assertEquals(1, reportsFound.size());
            return JSONParser.parse(Files.readString(reportsFound.getFirst()))
                .asObject()
                .requiredString("status");
        }
    }

    private static final class SimulatedProcessTermination extends Error {
        private SimulatedProcessTermination(final LauncherInstallTransactionStage stage) {
            super("simulated process termination after " + stage);
        }
    }

    private record Fixture(
        Path minecraft,
        Path launcherProfiles,
        Path versionDirectory,
        Path oldClientJar,
        LauncherProfileInstallRequest request
    ) {
    }
}
