package io.sculk.patcher.launcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Tag("unit")
@Timeout(30)
final class LauncherProfileInstallerConcurrencyJUnitTest {
    @TempDir
    Path root;

    @Test
    void stableReinstallPromotesVerifiedPreviewProfileAndPreservesUserFields() throws Exception {
        var profiles = this.reinstallStableAfterPreview(false);
        assertTrue(profiles.optional("sculk-26.1-preview").isEmpty());
        var stable = profiles.requiredObject("sculk-26.1");
        assertEquals("Sculk 26.1", stable.requiredString("name"));
        assertEquals("-Xmx4G", stable.requiredString("javaArgs"));
        assertEquals("2026-01-01T00:00:00Z", stable.requiredString("lastUsed"));
    }

    @Test
    void stableReinstallPreservesPreviewProfileWithoutVerifiedOwnership() throws Exception {
        var profiles = this.reinstallStableAfterPreview(true);
        var preview = profiles.requiredObject("sculk-26.1-preview");
        assertEquals("My preview", preview.requiredString("name"));
        assertEquals("-Xmx4G", preview.requiredString("javaArgs"));
        assertTrue(profiles.optional("sculk-26.1").isPresent());
    }

    private io.sculk.patcher.json.JSONValue.JSONObject reinstallStableAfterPreview(
        final boolean customizedPreview
    ) throws Exception {
        Path workspace = this.root.resolve("workspace");
        Path minecraft = this.root.resolve(".minecraft");
        Path source = generatedClientJar(workspace);
        Files.createDirectories(source.getParent());
        Files.writeString(source, "verified-client-runtime");
        var stableVersions = supportedVersions();
        var stable = stableVersions.versions().getFirst();
        var previewVersions = new SupportedVersions(List.of(new SupportedVersion(
            stable.id(), stable.minecraftVersionPattern(), "26.1-pre-1", false,
            stable.targets(), stable.targetCompositions()
        )));
        new LauncherProfileInstaller(previewVersions, new WorkspacePathValidator(),
            () -> { }, LauncherInstallTransactionObserver.NONE).install(
                new LauncherProfileInstallRequest("26.1", true, workspace, source, minecraft, false, false));
        Path launcherProfiles = minecraft.resolve("launcher_profiles.json");
        String profiles = Files.readString(launcherProfiles).replace(
            "\"name\": \"Sculk 26.1 Preview\"",
            "\"javaArgs\": \"-Xmx4G\", \"lastUsed\": \"2026-01-01T00:00:00Z\", \"name\": \""
                + (customizedPreview ? "My preview" : "Sculk 26.1 Preview") + "\""
        );
        Files.writeString(launcherProfiles, profiles);
        new LauncherProfileInstaller(stableVersions, new WorkspacePathValidator(),
            () -> { }, LauncherInstallTransactionObserver.NONE).install(
                new LauncherProfileInstallRequest("26.1", false, workspace, source, minecraft, true, false));
        assertTrue(Files.isRegularFile(minecraft.resolve(
            "versions/sculk-26.1-preview/sculk-26.1-preview.jar")));
        return JSONParser.parse(Files.readString(launcherProfiles)).asObject().requiredObject("profiles");
    }

    @Test
    void independentInstallersCannotPublishConcurrentlyOrRollbackWinner() throws Exception {
        Path minecraft = this.root.resolve(".minecraft");
        Path workspaceA = this.root.resolve("workspace-a");
        Path workspaceB = this.root.resolve("workspace-b");
        Path sourceA = generatedClientJar(workspaceA);
        Path sourceB = generatedClientJar(workspaceB);

        Files.createDirectories(sourceA.getParent());
        Files.createDirectories(sourceB.getParent());
        Files.writeString(sourceA, "same-client-runtime");
        Files.writeString(sourceB, "same-client-runtime");

        CountDownLatch versionPublished = new CountDownLatch(1);
        CountDownLatch allowAContinue = new CountDownLatch(1);

        LauncherProfileInstaller installerA = new LauncherProfileInstaller(
            supportedVersions(),
            new WorkspacePathValidator(),
            () -> { },
            stage -> {
                if (stage == LauncherInstallTransactionStage.VERSION_PUBLISHED) {
                    versionPublished.countDown();
                    try {
                        if (!allowAContinue.await(10, TimeUnit.SECONDS)) {
                            throw new IOException(
                                "Timed out waiting to resume installer A after VERSION_PUBLISHED"
                            );
                        }
                    } catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                        throw new IOException(
                            "Interrupted while holding client destination lock",
                            exception
                        );
                    }
                }
            }
        );
        LauncherProfileInstaller installerB = new LauncherProfileInstaller(
            supportedVersions(),
            new WorkspacePathValidator(),
            () -> { },
            LauncherInstallTransactionObserver.NONE
        );

        LauncherProfileInstallRequest requestA = request(
            workspaceA,
            sourceA,
            minecraft,
            false
        );
        LauncherProfileInstallRequest requestB = request(
            workspaceB,
            sourceB,
            minecraft,
            true
        );

        ExecutorService executor = Executors.newSingleThreadExecutor();
        Future<LauncherProfileInstallResult> futureA = null;
        try {
            futureA = executor.submit(() -> installerA.install(requestA));

            assertTrue(
                versionPublished.await(10, TimeUnit.SECONDS),
                "installer A did not reach VERSION_PUBLISHED"
            );

            Path publishedJar = minecraft.resolve(
                Path.of("versions", "sculk-26.1", "sculk-26.1.jar")
            );
            assertTrue(Files.isRegularFile(publishedJar));
            assertEquals("same-client-runtime", Files.readString(publishedJar));

            PatcherException locked = assertThrows(
                PatcherException.class,
                () -> installerB.install(requestB)
            );
            assertTrue(
                locked.getMessage().contains("client installation lock"),
                () -> "unexpected lock failure: " + locked.getMessage()
            );

            /*
             * B must fail before entering transaction recovery/publication and must not
             * remove or replace the version directory already published by A.
             */
            assertTrue(Files.isRegularFile(publishedJar));
            assertEquals("same-client-runtime", Files.readString(publishedJar));

            allowAContinue.countDown();
            LauncherProfileInstallResult resultA = futureA.get(10, TimeUnit.SECONDS);
            assertTrue(Files.isRegularFile(resultA.plan().clientJar()));
            assertEquals("same-client-runtime", Files.readString(resultA.plan().clientJar()));

            String expectedHash = new SHA256Hasher().sha256(sourceB);
            ClientManagedInstallationClassifier.Result ownership =
                new ClientManagedInstallationClassifier(new WorkspacePathValidator()).classify(
                    minecraft,
                    "26.1",
                    "26.1",
                    Optional.of(expectedHash)
                );
            assertEquals(
                ClientManagedInstallationClassifier.Status.STRONGLY_MANAGED,
                ownership.status()
            );
            assertTrue(ownership.exactRuntime());

            /*
             * After A releases the destination lock, B must re-evaluate the committed
             * installation. In coordinated-retry mode it may converge as exact existing
             * state instead of attempting a second publication.
             */
            LauncherProfileInstallResult resultB = installerB.install(requestB);
            assertTrue(Files.isRegularFile(resultB.transactionReport()));
            assertEquals(
                "ALREADY_COMPLETE",
                JSONParser.parse(Files.readString(resultB.transactionReport()))
                    .asObject()
                    .requiredString("status")
            );

            assertEquals("same-client-runtime", Files.readString(publishedJar));
            assertTrue(Files.isRegularFile(ClientInstallLock.path(minecraft)));
        } finally {
            allowAContinue.countDown();
            if (futureA != null && !futureA.isDone()) {
                futureA.cancel(true);
            }
            executor.shutdownNow();
            executor.awaitTermination(10, TimeUnit.SECONDS);
        }
    }

    private static LauncherProfileInstallRequest request(
        final Path workspace,
        final Path sourceClientJar,
        final Path minecraft,
        final boolean allowExactExisting
    ) {
        return new LauncherProfileInstallRequest(
            "26.1",
            false,
            workspace,
            sourceClientJar,
            minecraft,
            false,
            false,
            allowExactExisting
        );
    }

    private static Path generatedClientJar(final Path workspace) {
        return workspace.resolve(Path.of(
            ".generated",
            "runtime",
            "26.1",
            "client",
            "sculk-26.1-client.jar"
        ));
    }

    private static SupportedVersions supportedVersions() {
        Map<RuntimeTarget, List<SupportedVersion.ComponentPatchSet>> compositions =
            new EnumMap<>(RuntimeTarget.class);
        compositions.put(
            RuntimeTarget.CLIENT,
            List.of(
                new SupportedVersion.ComponentPatchSet(
                    RuntimeComponent.CLIENT_FRONTEND,
                    Path.of("patches", "client", "26.1")
                ),
                new SupportedVersion.ComponentPatchSet(
                    RuntimeComponent.INTEGRATED_LOGICAL_SERVER,
                    Path.of(
                        "patches",
                        "components",
                        "integrated-logical-server",
                        "26.1"
                    )
                )
            )
        );
        return new SupportedVersions(List.of(
            new SupportedVersion(
                "26.1",
                Pattern.compile("^26\\.1$"),
                "26.1",
                true,
                EnumSet.of(RuntimeTarget.CLIENT),
                compositions
            )
        ));
    }
}
