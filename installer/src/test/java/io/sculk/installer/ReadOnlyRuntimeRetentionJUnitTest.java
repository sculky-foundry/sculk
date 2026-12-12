package io.sculk.installer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.PatcherException;
import io.sculk.patcher.io.HTTPResourceClient;
import io.sculk.patcher.validation.SourceTreeIdentity;
import io.sculk.patcher.validation.ValidationIdentity;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(30)
final class ReadOnlyRuntimeRetentionJUnitTest {
    @TempDir Path root;

    @Test void verifyPreservesExistingRuntimeAcrossRepeatedCommands() throws Exception { this.exercise("verify", "none"); }
    @Test void repairPlanPreservesExistingRuntimeAcrossRepeatedCommands() throws Exception { this.exercise("repair-plan", "none"); }
    @Test void releaseStatusPreservesExistingRuntimeWhenEvidenceIsMissing() throws Exception { this.exercise("release-status", "none"); }
    @Test void failedVerificationCleansOwnPartialDownloadOnly() throws Exception { this.exercise("verify", "download"); }
    @Test void interruptedVerificationKeepsRetainedOutputs() throws Exception { this.exercise("verify", "interrupt"); }
    @Test void overlappingCommandCannotDeleteTheActiveCommandsResources() throws Exception { this.exercise("verify", "overlap"); }
    @Test void cleanupFailureKeepsPrimaryDiagnosisAndUnrelatedFiles() throws Exception { this.exercise("verify", "cleanup"); }
    @Test void linkedRetainedContentCannotRedirectProductionCleanup() throws Exception { this.exercise("verify", "escape"); }
    @Test void corruptEarlierRuntimeFailsClosedWithoutDeletingIt() throws Exception { this.exercise("verify", "corrupt"); }

    private void exercise(String command, String fault) throws Exception {
        Path workspace = this.root.resolve("workspace");
        Files.createDirectories(workspace.resolve("manifests"));
        for (String file : List.of("supported-versions.json", "validation-status.json", "manual-smoke-evidence.json")) {
            Files.copy(Path.of("..", "manifests", file), workspace.resolve("manifests").resolve(file));
        }
        Path jar = retainedRuntime(workspace);
        if (fault.equals("corrupt")) Files.writeString(jar, "modified synthetic runtime");
        Path outside = this.root.resolve("outside-workspace");
        Files.createDirectories(outside);
        Files.writeString(outside.resolve("must-survive.txt"), "unrelated content");
        if (fault.equals("escape")) {
            try { Files.createSymbolicLink(jar.getParent().resolve("linked-content"), outside); }
            catch (IOException | UnsupportedOperationException unavailable) {
                org.junit.jupiter.api.Assumptions.assumeTrue(false, "Directory links unavailable: " + unavailable.getClass().getSimpleName());
            }
        }
        byte[] original = Files.readAllBytes(jar);
        byte[] official = "synthetic official input".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        String sha1 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(official));
        int[] downloads = {0};
        HTTPResourceClient http = new HTTPResourceClient() {
            public String getString(URI uri) {
                if (uri.getPath().endsWith("version_manifest_v2.json")) {
                    return "{\"versions\":[{\"id\":\"26.2\",\"type\":\"release\",\"url\":\"https://example.invalid/metadata\"}]}";
                }
                return "{\"id\":\"26.2\",\"type\":\"release\",\"downloads\":{\"server\":{\"url\":\"https://example.invalid/server.jar\",\"sha1\":\""
                    + sha1 + "\",\"size\":" + official.length + "}}}";
            }
            public void downloadTo(URI uri, Path destination) throws IOException, InterruptedException {
                downloads[0]++;
                Files.write(destination, official);
                if (fault.equals("overlap")) {
                    var nested = new InstallerArgumentsParser().parse(new String[] {
                        "verify", "--version", "26.2", "--target", "server", "--workspace", workspace.toString(),
                        "--minecraft-dir", root.resolve("isolated-launcher").toString() });
                    PatcherException locked = assertThrows(PatcherException.class,
                        () -> new InstallerCommandHandler(InstallerProgressReporter.noOp(), this).handle(nested.command()));
                    assertTrue(locked.getMessage().contains("workspace lock"));
                    assertTrue(Files.exists(destination));
                }
                if (fault.equals("interrupt")) throw new InterruptedException("controlled interruption");
                if (fault.equals("cleanup")) {
                    Files.createDirectories(workspace.resolve("unowned"));
                    Files.writeString(workspace.resolve("unowned/client.jar"), "unrelated diagnostic evidence");
                }
                if (fault.equals("download") || fault.equals("cleanup")) throw new IOException("controlled partial download failure");
            }
        };
        for (int attempt = 0; attempt < 2; attempt++) {
            var parsed = new InstallerArgumentsParser().parse(new String[] {
                command, "--version", "26.2", "--target", "server", "--workspace", workspace.toString(),
                "--minecraft-dir", this.root.resolve("isolated-launcher").toString()
            });
            try {
                new InstallerCommandHandler(InstallerProgressReporter.noOp(), http).handle(parsed.command());
                assertTrue(fault.equals("none") || fault.equals("overlap"));
            } catch (io.sculk.patcher.PatcherException expected) {
                // The fixture deliberately lacks installed runtime/adapter evidence.
                assertNotNull(expected.getMessage());
                if (fault.equals("cleanup")) {
                    assertTrue(expected.getMessage().contains("Failed to acquire"));
                    assertTrue(expected.getSuppressed().length > 0);
                    assertEquals("unrelated diagnostic evidence", Files.readString(workspace.resolve("unowned/client.jar")));
                }
            } finally {
                if (fault.equals("interrupt")) assertTrue(Thread.interrupted());
            }
            assertArrayEquals(original, Files.readAllBytes(jar));
            assertEquals("unrelated content", Files.readString(outside.resolve("must-survive.txt")));
            assertFalse(Files.exists(workspace.resolve("_")));
            assertFalse(Files.exists(workspace.resolve(".cache/mojang")));
        }
        assertEquals(fault.equals("escape") || fault.equals("corrupt") ? 0 : 2, downloads[0]);
    }

    static Path retainedRuntime(Path workspace) throws Exception {
        Path directory = workspace.resolve(".generated/runtime/26.2/server");
        Files.createDirectories(directory);
        Path jar = directory.resolve("sculk-26.2-server.jar");
        Files.writeString(jar, "synthetic retained runtime");
        String hash = new io.sculk.patcher.io.SHA256Hasher().sha256(jar);
        var identity = new ValidationIdentity(new SourceTreeIdentity(Optional.empty(),
            SourceTreeIdentity.WorkingTreeState.UNAVAILABLE, "1".repeat(64)), "26.2", "26.2",
            "2".repeat(64), "3".repeat(64), "4".repeat(64), RuntimeTarget.SERVER, "synthetic", "25", hash,
            ValidationIdentity.AutomatedVerificationResult.PASSED, ValidationIdentity.ManualSmokeResult.NOT_RUN);
        Files.writeString(directory.resolve("sculk-26.2-server.build-report.txt"), """
            Sculk local runtime build report
            sculkVersion=1.0.0
            version=26.2
            officialSourceVersion=26.2
            target=server
            officialJarSha256=%s
            outputJarSha256=%s
            sourceCommitSha=unavailable
            workingTreeState=unavailable
            canonicalSourceSha256=%s
            javaVendor=synthetic
            javaVersion=25
            patchSetSha256=%s
            overlaySourceSha256=%s
            automatedVerification=passed
            manualSmoke=not-run
            validationIdentitySha256=%s
            """.formatted("2".repeat(64), hash, "1".repeat(64), "3".repeat(64), "4".repeat(64), identity.identitySHA256()));
        return jar;
    }
}
