package io.sculk.patcher;

import io.sculk.patcher.io.SHA1Verifier;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.verify.MinecraftRuntimeClasspathResolver;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Tag("unit")
@Timeout(30L)
final class MinecraftRuntimeClasspathResolverJUnitTest {
    @TempDir
    Path tempRoot;

    @Test
    void resolvesAndVerifiesActiveLauncherLibraries() throws Exception {
        Path library = this.writeLibrary("example/runtime/1.0/runtime-1.0.jar", "fixture library");
        String otherOS = currentOS().equals("windows") ? "linux" : "windows";
        this.writeMetadata("fixture", """
            {
              "id": "fixture",
              "libraries": [
                {
                  "downloads": {
                    "artifact": {
                      "path": "example/runtime/1.0/runtime-1.0.jar",
                      "sha1": "%s",
                      "size": %d
                    }
                  }
                },
                {
                  "rules": [{"action": "allow", "os": {"name": "%s"}}],
                  "downloads": {
                    "artifact": {
                      "path": "excluded/missing.jar",
                      "sha1": "0000000000000000000000000000000000000000",
                      "size": 1
                    }
                  }
                }
              ]
            }
            """.formatted(new SHA1Verifier().sha1(library), Files.size(library), otherOS));

        List<Path> resolved = resolver().resolve(this.tempRoot, "fixture");
        Assertions.assertEquals(List.of(library), resolved);
    }

    @Test
    void failsClosedOnLibraryHashMismatch() throws Exception {
        Path library = this.writeLibrary("example/runtime/1.0/runtime-1.0.jar", "tampered fixture");
        this.writeMetadata("fixture", """
            {
              "id": "fixture",
              "libraries": [{
                "downloads": {
                  "artifact": {
                    "path": "example/runtime/1.0/runtime-1.0.jar",
                    "sha1": "0000000000000000000000000000000000000000",
                    "size": %d
                  }
                }
              }]
            }
            """.formatted(Files.size(library)));

        PatcherException failure = Assertions.assertThrows(
            PatcherException.class,
            () -> resolver().resolve(this.tempRoot, "fixture")
        );
        Assertions.assertTrue(failure.getMessage().contains("SHA-1 mismatch"));
    }

    @Test
    void acquiresMissingLibraryIntoEphemeralVerificationClasspath() throws Exception {
        byte[] content = "ephemeral fixture library".getBytes(StandardCharsets.UTF_8);
        Path hashSource = this.tempRoot.resolve("hash-source.jar");
        Files.write(hashSource, content);
        String sha1 = new SHA1Verifier().sha1(hashSource);
        this.writeMetadata("fixture", """
            {
              "id": "fixture",
              "libraries": [{
                "downloads": {
                  "artifact": {
                    "path": "example/runtime/2.0/runtime-2.0.jar",
                    "url": "https://libraries.minecraft.net/example/runtime/2.0/runtime-2.0.jar",
                    "sha1": "%s",
                    "size": %d
                  }
                }
              }]
            }
            """.formatted(sha1, content.length));
        Path ephemeral = this.tempRoot.resolve("session/verification-libraries/runtime-2.0.jar");

        List<Path> resolved = resolver().resolve(this.tempRoot, "fixture", (relative, descriptor) -> {
            Assertions.assertEquals("example/runtime/2.0/runtime-2.0.jar", relative);
            Assertions.assertEquals(sha1, descriptor.sha1());
            try {
                Files.createDirectories(ephemeral.getParent());
                Files.write(ephemeral, content);
                return ephemeral;
            } catch (java.io.IOException exception) {
                throw new RuntimeException(exception);
            }
        });

        Assertions.assertEquals(List.of(ephemeral), resolved);
        Assertions.assertFalse(Files.exists(
            this.tempRoot.resolve("libraries/example/runtime/2.0/runtime-2.0.jar")
        ));
    }

    private MinecraftRuntimeClasspathResolver resolver() {
        return new MinecraftRuntimeClasspathResolver(new WorkspacePathValidator(), new SHA1Verifier());
    }

    private Path writeLibrary(final String relativePath, final String content) throws Exception {
        Path library = this.tempRoot.resolve("libraries").resolve(relativePath);
        Files.createDirectories(library.getParent());
        Files.writeString(library, content, StandardCharsets.UTF_8);
        return library.toAbsolutePath().normalize();
    }

    private void writeMetadata(final String version, final String content) throws Exception {
        Path metadata = this.tempRoot.resolve("versions").resolve(version).resolve(version + ".json");
        Files.createDirectories(metadata.getParent());
        Files.writeString(metadata, content, StandardCharsets.UTF_8);
    }

    private static String currentOS() {
        String osName = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (osName.contains("win")) {
            return "windows";
        }
        if (osName.contains("mac") || osName.contains("darwin")) {
            return "osx";
        }
        return "linux";
    }
}
