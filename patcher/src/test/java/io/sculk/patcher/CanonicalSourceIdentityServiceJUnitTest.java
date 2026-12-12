package io.sculk.patcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.validation.CanonicalSourceIdentityService;
import io.sculk.patcher.validation.SourceTreeIdentity;
import io.sculk.patcher.validation.SourceTreeIdentity.WorkingTreeState;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Tag("unit")
@Timeout(30)
final class CanonicalSourceIdentityServiceJUnitTest {
    private static final Map<String, String> RUNTIME_INPUTS = runtimeInputs();

    @TempDir
    Path tempRoot;

    @Test
    void packedAssetsInvalidateIdentityButExpandedCacheDoesNot() throws Exception {
        Path workspace = Files.createDirectory(this.tempRoot.resolve("packed-assets"));
        Files.writeString(workspace.resolve("assets.sculk"), "first package");
        var service = new CanonicalSourceIdentityService();
        String initial = service.identify(workspace).canonicalSourceSHA256();
        Files.createDirectories(workspace.resolve(".assets"));
        Files.writeString(workspace.resolve(".assets/logo.svg"), "local media");
        assertEquals(initial, service.identify(workspace).canonicalSourceSHA256());
        Files.writeString(workspace.resolve("assets.sculk"), "changed package");
        assertNotEquals(initial, service.identify(workspace).canonicalSourceSHA256());
    }

    @Test
    void fallbackDigestIsStableAcrossCreationOrderAndRepeatedIdentification() throws Exception {
        Path first = this.tempRoot.resolve("first");
        Path second = this.tempRoot.resolve("second");
        writeInputs(first, RUNTIME_INPUTS.entrySet().stream().toList());
        List<Map.Entry<String, String>> reversed = new java.util.ArrayList<>(RUNTIME_INPUTS.entrySet());
        java.util.Collections.reverse(reversed);
        writeInputs(second, reversed);

        CanonicalSourceIdentityService service = new CanonicalSourceIdentityService();
        SourceTreeIdentity firstIdentity = service.identify(first);
        SourceTreeIdentity secondIdentity = service.identify(second);

        assertEquals(WorkingTreeState.UNAVAILABLE, firstIdentity.workingTreeState());
        assertTrue(firstIdentity.commitSHA().isEmpty());
        assertEquals(firstIdentity.canonicalSourceSHA256(), secondIdentity.canonicalSourceSHA256());
        assertEquals(firstIdentity, service.identify(first));
    }

    @Test
    void everyRuntimeAffectingInputClassInvalidatesTheFallbackDigest() throws Exception {
        Path workspace = this.tempRoot.resolve("mutation-workspace");
        writeInputs(workspace, RUNTIME_INPUTS.entrySet().stream().toList());
        CanonicalSourceIdentityService service = new CanonicalSourceIdentityService();
        String baseline = service.identify(workspace).canonicalSourceSHA256();

        for (Map.Entry<String, String> input : RUNTIME_INPUTS.entrySet()) {
            Path file = workspace.resolve(input.getKey());
            Files.writeString(file, input.getValue() + "\nmutation", StandardCharsets.UTF_8);
            assertNotEquals(
                baseline,
                service.identify(workspace).canonicalSourceSHA256(),
                () -> "Mutation did not invalidate canonical source identity: " + input.getKey()
            );
            Files.writeString(file, input.getValue(), StandardCharsets.UTF_8);
            assertEquals(
                baseline,
                service.identify(workspace).canonicalSourceSHA256(),
                () -> "Restoring input did not restore canonical identity: " + input.getKey()
            );
        }
    }

    @Test
    void nonGitWorkspaceUsesCanonicalFallbackIdentity() throws Exception {
        Path workspace = this.tempRoot.resolve("no-git");
        write(workspace, "patcher/src/main/java/io/sculk/patcher/Example.java", "final class Example {}\n");

        SourceTreeIdentity identity = new CanonicalSourceIdentityService().identify(workspace);

        assertTrue(identity.commitSHA().isEmpty());
        assertEquals(WorkingTreeState.UNAVAILABLE, identity.workingTreeState());
        assertTrue(identity.canonicalSourceSHA256().matches("[0-9a-f]{64}"));
        assertFalse(identity.cleanCommit());
    }

    @Test
    void repositoryIdentityReportsUnbornCleanAndDirtyGitStates() throws Exception {
        Path workspace = Files.createDirectory(this.tempRoot.resolve("git-identity"));
        gitBytes(workspace, "init", "--template=");
        String source = "patcher/src/main/java/io/sculk/patcher/RuntimeCode.java";
        write(workspace, source, "package io.sculk.patcher; final class RuntimeCode {}");
        CanonicalSourceIdentityService service = new CanonicalSourceIdentityService();

        SourceTreeIdentity unborn = service.identify(workspace);
        assertTrue(unborn.commitSHA().isEmpty());
        assertEquals(WorkingTreeState.UNAVAILABLE, unborn.workingTreeState());
        assertFalse(unborn.cleanCommit());

        gitBytes(workspace, "add", "--", source);
        gitCommit(workspace, "add fixture source");
        String expectedCommit = gitText(workspace, "rev-parse", "--verify", "HEAD").trim();
        SourceTreeIdentity clean = service.identify(workspace);
        assertEquals(expectedCommit, clean.commitSHA().orElseThrow());
        assertEquals(WorkingTreeState.CLEAN, clean.workingTreeState());
        assertTrue(clean.cleanCommit());
        assertEquals(unborn.canonicalSourceSHA256(), clean.canonicalSourceSHA256());

        write(workspace, source, "package io.sculk.patcher; final class RuntimeCode { int changed; }");
        SourceTreeIdentity dirty = service.identify(workspace);
        assertEquals(expectedCommit, dirty.commitSHA().orElseThrow());
        assertEquals(WorkingTreeState.DIRTY, dirty.workingTreeState());
        assertFalse(dirty.cleanCommit());
        assertNotEquals(clean.canonicalSourceSHA256(), dirty.canonicalSourceSHA256());
    }

    @Test
    void trackedEvidenceCommitPreservesContentIdentityAndVerifiableGitProvenance() throws Exception {
        Path workspace = Files.createDirectories(this.tempRoot.resolve("evidence-repository"));
        gitBytes(workspace, "init");
        write(
            workspace,
            "patcher/src/main/java/io/sculk/patcher/RuntimeCode.java",
            "package io.sculk.patcher; final class RuntimeCode {}\n"
        );
        write(workspace, ".gitignore", "build/\n");
        gitBytes(workspace, "add", ".");
        gitCommit(workspace, "source freeze");

        CanonicalSourceIdentityService service = new CanonicalSourceIdentityService();
        SourceTreeIdentity sourceFreeze = service.identify(workspace);
        String sourceFreezeCommit = sourceFreeze.commitSHA().orElseThrow();
        assertEquals(
            sourceFreeze.canonicalSourceSHA256(),
            service.identifyCommit(workspace, sourceFreezeCommit).canonicalSourceSHA256()
        );

        write(workspace, "manifests/validation-status.json", "{\"schemaVersion\":1}\n");
        write(workspace, "manifests/manual-smoke-evidence.json", "{\"schemaVersion\":1}\n");
        gitBytes(workspace, "add", ".");
        gitCommit(workspace, "record final evidence");

        SourceTreeIdentity releaseCommit = service.identify(workspace);
        assertNotEquals(sourceFreeze.commitSHA(), releaseCommit.commitSHA());
        assertEquals(
            sourceFreeze.canonicalSourceSHA256(),
            releaseCommit.canonicalSourceSHA256()
        );
        assertTrue(service.verifiesProvenance(workspace, sourceFreeze, releaseCommit));

        write(
            workspace,
            "patcher/src/main/java/io/sculk/patcher/RuntimeCode.java",
            "package io.sculk.patcher; final class RuntimeCode { int changed; }\n"
        );
        SourceTreeIdentity dirty = service.identify(workspace);
        assertEquals(WorkingTreeState.DIRTY, dirty.workingTreeState());
        assertFalse(service.verifiesProvenance(workspace, sourceFreeze, dirty));

        gitBytes(workspace, "add", ".");
        gitCommit(workspace, "change source");
        SourceTreeIdentity changedSource = service.identify(workspace);
        assertNotEquals(
            sourceFreeze.canonicalSourceSHA256(),
            changedSource.canonicalSourceSHA256()
        );
        assertFalse(service.verifiesProvenance(workspace, sourceFreeze, changedSource));
    }

    @Test
    void linkedWorkspaceRootIsRejectedWhenPlatformSupportsLinks() throws Exception {
        Path target = Files.createDirectories(this.tempRoot.resolve("link-target"));
        write(target, "build.gradle.kts", "plugins { base }\n");
        Path link = this.tempRoot.resolve("linked-workspace");
        try {
            Files.createSymbolicLink(link, target);
        } catch (IOException | UnsupportedOperationException | SecurityException exception) {
            Assumptions.assumeTrue(false, "Symbolic links are unavailable: " + exception.getMessage());
        }

        assertThrows(PatcherException.class, () -> new CanonicalSourceIdentityService().identify(link));
    }

    @Test
    void linkedRuntimeInputIsRejectedWhenPlatformSupportsLinks() throws Exception {
        Path workspace = this.tempRoot.resolve("linked-input-workspace");
        write(workspace, "build.gradle.kts", "plugins { base }\n");
        Path external = this.tempRoot.resolve("external-patch.json");
        Files.writeString(external, "{\"outside\":true}\n", StandardCharsets.UTF_8);
        Path link = workspace.resolve("patches/client/26.2/patch-set.json");
        Files.createDirectories(link.getParent());
        try {
            Files.createSymbolicLink(link, external);
        } catch (IOException | UnsupportedOperationException | SecurityException exception) {
            Assumptions.assumeTrue(false, "Symbolic links are unavailable: " + exception.getMessage());
        }

        assertThrows(PatcherException.class, () -> new CanonicalSourceIdentityService().identify(workspace));
    }

    private static Map<String, String> runtimeInputs() {
        Map<String, String> inputs = new LinkedHashMap<>();
        inputs.put(
            "patcher/src/main/java/io/sculk/patcher/RuntimeCode.java",
            "package io.sculk.patcher; final class RuntimeCode {}\n"
        );
        inputs.put(
            "overlays/shared-client/src/main/java/io/sculk/overlay/OverlayCode.java",
            "package io.sculk.overlay; final class OverlayCode {}\n"
        );
        inputs.put("patches/client/26.2/patch-set.json", "{\"schemaVersion\":1}\n");
        inputs.put("patches/client/26.2/lang/en_us.json", "{\"sculk.option\":\"Enabled\"}\n");
        inputs.put("build.gradle.kts", "plugins { base }\n");
        inputs.put("manifests/supported-versions.json", "{\"schemaVersion\":1,\"versions\":[]}\n");
        inputs.put("gradle/wrapper/gradle-wrapper.jar", "synthetic wrapper bytes");
        return Map.copyOf(inputs);
    }

    private static void writeInputs(
        final Path workspace,
        final List<Map.Entry<String, String>> inputs
    ) throws Exception {
        for (Map.Entry<String, String> input : inputs) {
            write(workspace, input.getKey(), input.getValue());
        }
    }

    private static void write(final Path workspace, final String relative, final String value) throws Exception {
        Path file = workspace.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, value, StandardCharsets.UTF_8);
    }

    private static String gitText(final Path workspace, final String... arguments) throws Exception {
        return new String(gitBytes(workspace, arguments).toByteArray(), StandardCharsets.US_ASCII);
    }

    private static void gitCommit(final Path workspace, final String message) throws Exception {
        gitBytes(
            workspace,
            "-c",
            "user.name=Sculk Test",
            "-c",
            "user.email=sculk-test@example.invalid",
            "commit",
            "-m",
            message
        );
    }

    private static java.io.ByteArrayOutputStream gitBytes(
        final Path workspace,
        final String... arguments
    ) throws Exception {
        List<String> command = new java.util.ArrayList<>();
        command.add("git");
        command.addAll(List.of(arguments));
        Process process = new ProcessBuilder(command)
            .directory(workspace.toFile())
            .redirectErrorStream(true)
            .start();
        java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
        process.getInputStream().transferTo(output);
        int exit = process.waitFor();
        assertEquals(0, exit, () -> "Git inspection failed: " + output.toString(StandardCharsets.UTF_8));
        return output;
    }
}
