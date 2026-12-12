package io.sculk.patcher;

import io.sculk.patcher.release.SmokeExecutionIdentity;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class SmokeExecutionIdentityJUnitTest {
    @TempDir Path root;
    private String metadata() {
        return "IMPLEMENTOR=\"Synthetic JVM\"\nJAVA_VERSION=\"25.0.1\"\nJAVA_RUNTIME_VERSION=\"25.0.1+8\"\nOS_NAME=\"Linux\"\nOS_ARCH=\"aarch64\"\n";
    }
    @Test void capturesReleaseAndExecutableWithoutUsingBuildJvm() throws Exception {
        Files.createDirectories(root.resolve("bin"));
        Files.writeString(root.resolve("bin/java"), "synthetic executable");
        Files.writeString(root.resolve("release"), metadata());
        var identity = SmokeExecutionIdentity.fromJavaHome(root);
        assertEquals("linux-arm64", identity.platform());
        assertEquals("25.0.1+8", identity.version());
        assertEquals("Synthetic JVM", identity.vendor());
        Files.writeString(root.resolve("bin/java"), "different executable");
        assertNotEquals(identity.bind("a".repeat(64)), SmokeExecutionIdentity.fromJavaHome(root).bind("a".repeat(64)));
    }
    @Test void rejectsMissingConflictingMalformedAndUnsupportedMetadata() throws Exception {
        Files.createDirectories(root.resolve("bin"));
        Files.writeString(root.resolve("bin/java"), "synthetic executable");
        assertThrows(java.io.IOException.class, () -> SmokeExecutionIdentity.fromJavaHome(root));
        for (String bad : java.util.List.of(
            metadata() + "OS_ARCH=\"amd64\"\n", metadata().replace("25.0.1+8", "26+1"),
            metadata().replace("25.0.1+8", "25.0.1"), metadata().replace("aarch64", "unknown"),
            metadata().replace("JAVA_VERSION=\"25.0.1\"", "JAVA_VERSION=\"25.0.2\""),
            metadata().replace("JAVA_VERSION=\"25.0.1\"", "JAVA_VERSION=\"25.0.1+9\""),
            metadata().replace("JAVA_VERSION=\"25.0.1\"", "JAVA_VERSION=\"25.0.1-ea\""),
            metadata().replace("JAVA_RUNTIME_VERSION=\"25.0.1+8\"\n", ""), "not release metadata")) {
            Files.writeString(root.resolve("release"), bad);
            assertThrows(IllegalArgumentException.class, () -> SmokeExecutionIdentity.fromJavaHome(root));
        }
    }

    @Test void captureEntryPointReportsIdentityWithoutClaimingExecution() throws Exception {
        Files.createDirectories(root.resolve("bin"));
        Files.writeString(root.resolve("bin/java"), "synthetic executable; never executed");
        Files.writeString(root.resolve("release"), metadata());
        var bytes = new java.io.ByteArrayOutputStream();
        var original = System.out;
        try (var output = new java.io.PrintStream(bytes, true, java.nio.charset.StandardCharsets.UTF_8)) {
            System.setOut(output);
            io.sculk.patcher.release.CaptureSmokeRuntimeMain.main(new String[]{root.toString(), "a".repeat(64)});
        } finally {
            System.setOut(original);
        }
        var record = io.sculk.patcher.json.JSONParser.parse(bytes.toString(java.nio.charset.StandardCharsets.UTF_8)).asObject();
        assertEquals("linux-arm64", record.requiredString("platform"));
        assertEquals("25.0.1+8", record.requiredString("gameJavaVersion"));
        assertEquals(SmokeExecutionIdentity.fromJavaHome(root).bind("a".repeat(64)), record.requiredString("executionIdentitySha256"));
        assertTrue(record.optional("status").isEmpty());
        assertThrows(IllegalArgumentException.class,
            () -> io.sculk.patcher.release.CaptureSmokeRuntimeMain.main(new String[]{root.toString()}));
    }
}
