package io.sculk.patcher.artifact;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeSide;
import io.sculk.patcher.io.HTTPResourceClient;
import io.sculk.patcher.io.OfficialJarDownloader;
import io.sculk.patcher.io.SHA1Verifier;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.mojang.DownloadDescriptor;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class WorkspaceArtifactLifecycleJUnitTest {
    private static final byte[] OFFICIAL_BYTES = "synthetic-official-client".getBytes(java.nio.charset.StandardCharsets.UTF_8);

    @TempDir
    Path tempRoot;

    @Test
    void sessionDeduplicatesOneOfficialClientForBothComponents() {
        Fixture fixture = fixture("deduplicate");
        try (OfficialArtifactSession session = fixture.manager().openSession(fixture.downloader(), fixture.verifier())) {
            assertTrue(session.sessionRoot().startsWith(fixture.workspace().resolve(Path.of("_", "sessions"))));
            Path first = session.acquire("26.2", RuntimeSide.CLIENT, descriptor());
            Path second = session.acquire("26.2", RuntimeSide.CLIENT, descriptor());
            assertEquals(first, second);
            assertEquals(1, session.acquisitionCount());
            assertTrue(Files.isRegularFile(first));
        }
        assertNoTransactions(fixture.workspace());
    }

    @Test
    void officialInputsAreDeletedAfterSuccessfulFailedAndInterruptedCommands() {
        Fixture success = fixture("success");
        WorkspaceCommandResult<String> result = success.runner().run(
            new WorkspaceCommandContext(success.workspace(), "success"),
            ArtifactRetentionPolicy.KEEP_NO_LOCAL_OUTPUT,
            session -> {
                Path jar = session.acquire("26.2", RuntimeSide.CLIENT, descriptor());
                assertTrue(Files.isRegularFile(jar));
                return "done";
            }
        );
        assertEquals("done", result.value());
        assertTrue(result.cleanupReport().clean());
        assertNoTransactions(success.workspace());

        Fixture failed = fixture("failed");
        PatcherException primary = assertThrows(PatcherException.class, () -> failed.runner().run(
            new WorkspaceCommandContext(failed.workspace(), "failed"),
            ArtifactRetentionPolicy.KEEP_NO_LOCAL_OUTPUT,
            session -> {
                session.acquire("26.2", RuntimeSide.CLIENT, descriptor());
                throw new PatcherException("primary failure");
            }
        ));
        assertEquals("primary failure", primary.getMessage());
        assertNoTransactions(failed.workspace());

        Fixture rejectedDownload = fixture("rejected-download");
        DownloadDescriptor wrongHash = new DownloadDescriptor(
            URI.create("https://example.invalid/client.jar"),
            "0000000000000000000000000000000000000000",
            OFFICIAL_BYTES.length
        );
        assertThrows(PatcherException.class, () -> rejectedDownload.runner().run(
            new WorkspaceCommandContext(rejectedDownload.workspace(), "rejected-download"),
            ArtifactRetentionPolicy.KEEP_NO_LOCAL_OUTPUT,
            session -> session.acquire("26.2", RuntimeSide.CLIENT, wrongHash)
        ));
        assertNoTransactions(rejectedDownload.workspace());

        Fixture interrupted = fixture("interrupted");
        try {
            assertThrows(PatcherException.class, () -> interrupted.runner().run(
                new WorkspaceCommandContext(interrupted.workspace(), "interrupted"),
                ArtifactRetentionPolicy.KEEP_NO_LOCAL_OUTPUT,
                session -> {
                    session.acquire("26.2", RuntimeSide.CLIENT, descriptor());
                    throw new InterruptedException("synthetic interruption");
                }
            ));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        assertNoTransactions(interrupted.workspace());
    }

    @Test
    void cleanupFailureIsSuppressedOntoPrimaryFailure() {
        PatcherException primary = new PatcherException("primary failure");
        PatcherException cleanup = new PatcherException("cleanup failure");

        assertSame(primary, WorkspaceCommandRunner.attach(primary, cleanup));
        assertEquals(1, primary.getSuppressed().length);
        assertSame(cleanup, primary.getSuppressed()[0]);
        assertSame(cleanup, WorkspaceCommandRunner.attach(null, cleanup));
    }

    @Test
    void fatalErrorsSurviveCommandCleanupWithoutApplicationWrapping() {
        Fixture outOfMemoryFixture = fixture("fatal-out-of-memory");
        OutOfMemoryError outOfMemory = new OutOfMemoryError("synthetic OOM");

        OutOfMemoryError propagatedOutOfMemory = assertThrows(
            OutOfMemoryError.class,
            () -> outOfMemoryFixture.runner().run(
                new WorkspaceCommandContext(
                    outOfMemoryFixture.workspace(),
                    "fatal-out-of-memory"
                ),
                ArtifactRetentionPolicy.KEEP_NO_LOCAL_OUTPUT,
                session -> {
                    session.acquire("26.2", RuntimeSide.CLIENT, descriptor());
                    throw outOfMemory;
                }
            )
        );

        assertSame(outOfMemory, propagatedOutOfMemory);
        assertNoTransactions(outOfMemoryFixture.workspace());

        Fixture linkageFixture = fixture("fatal-linkage");
        LinkageError linkage = new LinkageError("synthetic linkage failure");

        LinkageError propagatedLinkage = assertThrows(
            LinkageError.class,
            () -> linkageFixture.runner().run(
                new WorkspaceCommandContext(linkageFixture.workspace(), "fatal-linkage"),
                ArtifactRetentionPolicy.KEEP_NO_LOCAL_OUTPUT,
                session -> {
                    session.acquire("26.2", RuntimeSide.CLIENT, descriptor());
                    throw linkage;
                }
            )
        );

        assertSame(linkage, propagatedLinkage);
        assertNoTransactions(linkageFixture.workspace());
    }

    @Test
    void commandRunnerRejectsMismatchedWorkspaceContext() {
        Fixture fixture = fixture("context-workspace");
        Path otherWorkspace = this.tempRoot.resolve("other-workspace");

        PatcherException failure = assertThrows(PatcherException.class, () -> fixture.runner().run(
            new WorkspaceCommandContext(otherWorkspace, "mismatch"),
            ArtifactRetentionPolicy.KEEP_NO_LOCAL_OUTPUT,
            session -> "unreachable"
        ));

        assertTrue(failure.getMessage().contains("does not match"));
        assertNoTransactions(fixture.workspace());
    }

    @Test
    void activeLeasesSurviveRecoveryAndConcurrentHygiene() {
        Fixture fixture = fixture("active-lease");
        OfficialArtifactSession session = fixture.manager().openSession(fixture.downloader(), fixture.verifier());
        Path sessionRoot = session.sessionRoot();
        session.acquire("26.2", RuntimeSide.CLIENT, descriptor());
        assertEquals(List.of(), fixture.manager().recoverInterruptedTransactions());
        fixture.policy().purge("concurrent", ArtifactRetentionPolicy.KEEP_NO_LOCAL_OUTPUT, Set.of(), false);
        assertTrue(Files.isDirectory(sessionRoot));
        assertThrows(PatcherException.class, () -> fixture.policy().verifyClean(
            "concurrent",
            ArtifactRetentionPolicy.KEEP_NO_LOCAL_OUTPUT,
            Set.of()
        ));
        session.close();
        assertFalse(Files.exists(sessionRoot));
    }

    @Test
    void staleTransactionRecoveryIsIdempotent() throws Exception {
        Fixture fixture = fixture("stale");
        Path stale = fixture.manager().transactionRoot().resolve("interrupted-run");
        Files.createDirectories(stale);
        Files.writeString(stale.resolve("partial.jar"), "partial");
        Files.setLastModifiedTime(stale, FileTime.from(Instant.now().minus(2, ChronoUnit.MINUTES)));
        assertEquals(List.of(stale.toAbsolutePath().normalize()), fixture.manager().recoverInterruptedTransactions());
        assertEquals(List.of(), fixture.manager().recoverInterruptedTransactions());
        assertFalse(Files.exists(stale));
    }

    @Test
    void hygieneDryRunDoesNotRecoverOrDeleteStaleTransactions() throws Exception {
        Fixture fixture = fixture("dry-run");
        Path stale = fixture.manager().transactionRoot().resolve("interrupted-run");
        Files.createDirectories(stale);
        Files.writeString(stale.resolve("partial.jar"), "partial");
        Files.setLastModifiedTime(stale, FileTime.from(Instant.now().minus(2, ChronoUnit.MINUTES)));

        WorkspaceHygieneMain.main(new String[] {
            "--workspace", fixture.workspace().toString(),
            "--mode", "hygiene"
        });

        assertTrue(Files.isRegularFile(stale.resolve("partial.jar")));
    }

    @Test
    void hygieneRemovesEmptyCacheParentWithoutTouchingUnownedCacheEntries() throws Exception {
        Fixture empty = fixture("empty-cache-parent");
        Path emptyCache = Files.createDirectories(empty.workspace().resolve(".cache"));
        WorkspaceHygieneReport emptyReport = empty.policy().purge(
            "empty-cache-parent",
            ArtifactRetentionPolicy.KEEP_NO_LOCAL_OUTPUT,
            Set.of(),
            false
        );
        assertFalse(Files.exists(emptyCache));
        assertTrue(emptyReport.removedPaths().contains(emptyCache.toAbsolutePath().normalize()));

        Fixture occupied = fixture("occupied-cache-parent");
        Path marker = occupied.workspace().resolve(Path.of(".cache", "unowned.txt"));
        Files.createDirectories(marker.getParent());
        Files.writeString(marker, "preserve");
        occupied.policy().purge(
            "occupied-cache-parent",
            ArtifactRetentionPolicy.KEEP_NO_LOCAL_OUTPUT,
            Set.of(),
            false
        );
        assertTrue(Files.isRegularFile(marker));
    }

    @Test
    void verifiedSnapshotPruningIsParsedLeaseAwareAndNeverDeletesStable() throws Exception {
        Fixture fixture = fixture("snapshots");
        Path root = fixture.workspace().resolve(Path.of(".cache", "mojang"));
        Path one = Files.createDirectories(root.resolve("26.3-snapshot-1"));
        Path two = Files.createDirectories(root.resolve("26.3-snapshot-2"));
        Path seven = Files.createDirectories(root.resolve("26.3-snapshot-7"));
        Path stable = Files.createDirectories(root.resolve("26.3"));
        Files.writeString(two.resolve("client.jar"), "leased");

        List<Path> first = fixture.manager().pruneSupersededSnapshots(
            root,
            "26.3-snapshot-7",
            Set.of(two.resolve("client.jar")),
            true
        );
        assertEquals(List.of(one.toAbsolutePath().normalize()), first);
        assertTrue(Files.isDirectory(two));
        assertTrue(Files.isDirectory(seven));
        assertTrue(Files.isDirectory(stable));

        assertEquals(
            List.of(two.toAbsolutePath().normalize()),
            fixture.manager().pruneSupersededSnapshots(root, "26.3-snapshot-7", Set.of(), true)
        );
        assertTrue(Files.isDirectory(seven));
        assertTrue(Files.isDirectory(stable));
    }

    @Test
    void requestedRuntimeIsRetainedWhileIntermediatesAreRemoved() throws Exception {
        Fixture fixture = fixture("retention");
        Path retained = fixture.workspace().resolve(Path.of(".generated", "runtime", "26.2", "client"));
        Path output = retained.resolve("sculk-26.2-client.jar");
        Path intermediate = fixture.workspace().resolve(Path.of("_", "overlay", "26.2", "client-frontend", "classes", "Marker.class"));
        Path cache = fixture.workspace().resolve(Path.of(".cache", "mojang", "26.2", "client", "client.jar"));
        Files.createDirectories(output.getParent());
        Files.createDirectories(intermediate.getParent());
        Files.createDirectories(cache.getParent());
        Files.writeString(output, "runtime");
        Files.writeString(intermediate, "class");
        Files.writeString(cache, "official");

        WorkspaceHygieneReport report = fixture.policy().purge(
            "local-build",
            ArtifactRetentionPolicy.KEEP_REQUESTED_RUNTIME_OUTPUT,
            Set.of(retained),
            false
        );
        fixture.policy().verifyClean(
            "local-build",
            ArtifactRetentionPolicy.KEEP_REQUESTED_RUNTIME_OUTPUT,
            Set.of(retained)
        );
        assertTrue(Files.isRegularFile(output));
        assertFalse(Files.exists(intermediate));
        assertFalse(Files.exists(cache));
        assertTrue(report.removedPaths().contains(fixture.workspace().resolve("_").toAbsolutePath().normalize()));
        assertTrue(report.removedPaths().contains(cache.getParent().getParent().getParent()));
    }

    @Test
    void failedCommandRemovesRequestedRuntimeAndItsAncestors() throws Exception {
        Fixture fixture = fixture("failed-retention");
        Path retained = fixture.workspace().resolve(Path.of(".generated", "runtime", "26.2", "client"));
        Path output = retained.resolve("sculk-26.2-client.jar");

        PatcherException failure = assertThrows(PatcherException.class, () -> fixture.runner().run(
            new WorkspaceCommandContext(fixture.workspace(), "failed-local-build", Set.of(retained)),
            ArtifactRetentionPolicy.KEEP_REQUESTED_RUNTIME_OUTPUT,
            session -> {
                Files.createDirectories(output.getParent());
                Files.writeString(output, "partial runtime");
                throw new PatcherException("build failed");
            }
        ));

        assertEquals("build failed", failure.getMessage());
        assertFalse(Files.exists(fixture.workspace().resolve(".generated")));
        assertNoTransactions(fixture.workspace());
    }

    @Test
    void installAndReinstallPolicyLeaveOnlyExternalInstalledFiles() throws Exception {
        for (String command : List.of("install-client", "reinstall-client")) {
            Fixture fixture = fixture(command + "-cleanup");
            Path installed = this.tempRoot.resolve(Path.of(
                "minecraft",
                command,
                "versions",
                "sculk-26.2",
                "sculk-26.2.jar"
            ));
            fixture.runner().run(
                new WorkspaceCommandContext(fixture.workspace(), command),
                ArtifactRetentionPolicy.KEEP_NO_LOCAL_OUTPUT,
                session -> {
                    session.acquire("26.2", RuntimeSide.CLIENT, descriptor());
                    Path localRuntime = session.sessionRoot().resolve(Path.of(
                        "runtime-output", "26.2", "client", "sculk-26.2-client.jar"
                    ));
                    Files.createDirectories(localRuntime.getParent());
                    Files.writeString(localRuntime, "generated");
                    Files.createDirectories(installed.getParent());
                    Files.writeString(installed, "installed");
                    return null;
                }
            );
            assertTrue(Files.isRegularFile(installed));
            assertFalse(Files.exists(fixture.workspace().resolve(".generated")));
            assertFalse(Files.exists(fixture.workspace().resolve("_")));
            assertFalse(Files.exists(fixture.workspace().resolve(Path.of(".cache", "mojang"))));
        }
    }

    @Test
    void plantedMojangJarFailsVerificationAndPathsCannotEscapeWorkspace() throws Exception {
        Fixture fixture = fixture("plant");
        Path planted = fixture.workspace().resolve(Path.of(".cache", "mojang", "26.2", "client", "client.jar"));
        Files.createDirectories(planted.getParent());
        Files.writeString(planted, "planted");
        assertThrows(PatcherException.class, () -> fixture.policy().verifyClean(
            "verify",
            ArtifactRetentionPolicy.KEEP_NO_LOCAL_OUTPUT,
            Set.of()
        ));
        Path outside = fixture.workspace().getParent().resolve("outside-runtime");
        assertThrows(PatcherException.class, () -> fixture.policy().purge(
            "escape",
            ArtifactRetentionPolicy.KEEP_REQUESTED_RUNTIME_OUTPUT,
            Set.of(outside),
            false
        ));
        assertFalse(Files.exists(outside));
    }

    @Test
    void verificationFindsGeneratedRuntimeJarOutsideCanonicalArtifactRoots() throws Exception {
        Fixture fixture = fixture("nested-runtime");
        Path planted = fixture.workspace().resolve(Path.of("unexpected", "sculk-26.2-client.jar"));
        Files.createDirectories(planted.getParent());
        Files.writeString(planted, "planted");

        assertThrows(PatcherException.class, () -> fixture.policy().verifyClean(
            "verify",
            ArtifactRetentionPolicy.KEEP_NO_LOCAL_OUTPUT,
            Set.of()
        ));
    }

    @Test
    void workspaceHygieneRejectsSymbolicLinkEscape() throws Exception {
        Fixture fixture = fixture("symlink-escape");
        Path outside = this.tempRoot.resolve("outside-temporary-root");
        Path outsideJar = outside.resolve(Path.of("mojang", "26.2", "client", "client.jar"));
        Files.createDirectories(outsideJar.getParent());
        Files.writeString(outsideJar, "outside");
        Files.createDirectories(fixture.workspace());
        Path temporaryRootLink = fixture.workspace().resolve("_");
        try {
            Files.createSymbolicLink(temporaryRootLink, outside);
        } catch (java.io.IOException | UnsupportedOperationException | SecurityException unavailable) {
            Assumptions.assumeTrue(false, "Symbolic links are unavailable: " + unavailable.getMessage());
            return;
        }

        assertThrows(PatcherException.class, () -> fixture.policy().purge(
            "symlink-escape",
            ArtifactRetentionPolicy.KEEP_NO_LOCAL_OUTPUT,
            Set.of(),
            false
        ));
        assertTrue(Files.isRegularFile(outsideJar));
    }

    private Fixture fixture(final String name) {
        Path workspace = this.tempRoot.resolve(name).resolve("workspace").toAbsolutePath().normalize();
        WorkspacePathValidator validator = new WorkspacePathValidator();
        SHA1Verifier verifier = new SHA1Verifier();
        AtomicInteger downloads = new AtomicInteger();
        OfficialJarDownloader downloader = new OfficialJarDownloader(
            new SyntheticHTTPClient(OFFICIAL_BYTES, downloads),
            verifier,
            validator
        );
        WorkspaceArtifactManager manager = new WorkspaceArtifactManager(workspace, validator);
        WorkspaceHygienePolicy policy = new WorkspaceHygienePolicy(workspace, validator);
        return new Fixture(
            workspace,
            manager,
            policy,
            downloader,
            verifier,
            new WorkspaceCommandRunner(manager, policy, downloader, verifier)
        );
    }

    private static DownloadDescriptor descriptor() {
        return new DownloadDescriptor(
            URI.create("https://example.invalid/client.jar"),
            sha1(OFFICIAL_BYTES),
            OFFICIAL_BYTES.length
        );
    }

    private static String sha1(final byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(bytes));
        } catch (Exception exception) {
            throw new AssertionError(exception);
        }
    }

    private static void assertNoTransactions(final Path workspace) {
        assertFalse(Files.exists(workspace.resolve("_")));
    }

    private record Fixture(
        Path workspace,
        WorkspaceArtifactManager manager,
        WorkspaceHygienePolicy policy,
        OfficialJarDownloader downloader,
        SHA1Verifier verifier,
        WorkspaceCommandRunner runner
    ) {
    }

    private record SyntheticHTTPClient(byte[] content, AtomicInteger downloads) implements HTTPResourceClient {
        @Override
        public String getString(final URI uri) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void downloadTo(final URI uri, final Path destination) throws java.io.IOException {
            this.downloads.incrementAndGet();
            Files.createDirectories(destination.getParent());
            Files.write(destination, this.content);
        }
    }
}
