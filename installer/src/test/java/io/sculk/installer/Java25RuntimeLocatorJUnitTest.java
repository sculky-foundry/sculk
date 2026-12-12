package io.sculk.installer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class Java25RuntimeLocatorJUnitTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void discoversMinecraftLauncherJava25WithoutUserSelection() throws Exception {
        Path localApplicationData = this.temporaryDirectory.resolve("LocalAppData");
        Path launcherHome = localApplicationData.resolve(Path.of(
            "Packages",
            "Microsoft.4297127D64EC6_8wekyb3d8bbwe",
            "LocalCache",
            "Local",
            "runtime",
            "java-runtime-epsilon",
            "windows-x64",
            "java-runtime-epsilon"
        ));
        createRuntime(launcherHome, "25.0.1");
        Path wrongJavaHome = this.temporaryDirectory.resolve("jdk-21");
        createRuntime(wrongJavaHome, "21.0.9");
        Java25RuntimeLocator locator = new Java25RuntimeLocator(
            Map.of(
                "LOCALAPPDATA", localApplicationData.toString(),
                "JAVA_HOME", wrongJavaHome.toString(),
                "PATH", ""
            ),
            "Windows 11",
            this.temporaryDirectory.resolve("home")
        );

        assertEquals(Optional.of(launcherHome), locator.resolve(Optional.empty()));
    }

    @Test
    void explicitNonJava25HomeFailsBeforePublication() throws Exception {
        Path wrongJavaHome = this.temporaryDirectory.resolve("jdk-26");
        createRuntime(wrongJavaHome, "26");
        Java25RuntimeLocator locator = new Java25RuntimeLocator(
            Map.of("PATH", ""),
            "Windows 11",
            this.temporaryDirectory.resolve("home")
        );

        assertThrows(
            IllegalArgumentException.class,
            () -> locator.resolve(Optional.of(wrongJavaHome))
        );
    }

    private static void createRuntime(final Path home, final String version) throws Exception {
        Path bin = Files.createDirectories(home.resolve("bin"));
        Files.writeString(home.resolve("release"), "JAVA_VERSION=\"" + version + "\"\n");
        Files.write(bin.resolve("java.exe"), new byte[] {0});
    }
}
