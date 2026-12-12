package io.sculk.patcher.verify;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.sculk.patcher.SculkBuildVersion;
import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.io.SHA256Hasher;
import io.sculk.patcher.server.ServerInstallManifest;
import io.sculk.patcher.server.ServerLauncherPlatform;
import io.sculk.patcher.server.ServerManagedFilePolicy;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class InstalledServerRuntimeVerifierJUnitTest {
    @TempDir
    Path root;

    @Test
    void distinguishesMissingAndUserOwnedServerDestinations() throws Exception {
        InstalledServerRuntimeVerifier verifier = new InstalledServerRuntimeVerifier(new SHA256Hasher());

        assertEquals(
            "installed-server-missing",
            verifier.verify(Optional.of(this.root.resolve("missing")), "26.2").getFirst().component()
        );

        Path userOwned = Files.createDirectory(this.root.resolve("user-owned"));
        Files.writeString(userOwned.resolve("server.properties"), "motd=keep me");
        assertEquals(
            "installed-server-user-owned",
            verifier.verify(Optional.of(userOwned), "26.2").getFirst().component()
        );
    }

    @Test
    void acceptsOnlyAValidExactSculkManagedDistribution() throws Exception {
        Path destination = Files.createDirectory(this.root.resolve("sculk-server"));
        SHA256Hasher hasher = new SHA256Hasher();
        String version = "26.2";
        writeRuntimeJar(destination.resolve(ServerManagedFilePolicy.runtimeJarName(version)));
        Files.writeString(destination.resolve("run-sculk.ps1"), "Write-Output Sculk");
        Files.write(
            destination.resolve(ServerManagedFilePolicy.SERVER_ICON),
            io.sculk.patcher.assets.AssetsPackage.read(Path.of(".")).get("icons/minecraft/server-icon.png")
        );
        Files.writeString(destination.resolve(ServerManagedFilePolicy.buildReportName(version)), "Sculk build report");
        Files.writeString(destination.resolve(ServerManagedFilePolicy.EULA_FILE), "EULA=FALSE\n");
        Files.writeString(destination.resolve(ServerManagedFilePolicy.SERVER_PROPERTIES), "motd=user-owned\n");

        List<String> managedNames = new ServerManagedFilePolicy().managedFiles(
            version,
            ServerLauncherPlatform.WINDOWS
        );
        List<String> checksummed = managedNames.stream()
            .filter(name -> !ServerManagedFilePolicy.CHECKSUMS.equals(name))
            .sorted()
            .toList();
        Files.writeString(
            destination.resolve(ServerManagedFilePolicy.CHECKSUMS),
            checksummed.stream()
                .map(name -> hasher.sha256(destination.resolve(name)) + "  " + name)
                .reduce("", (left, right) -> left + right + "\n")
        );
        Map<String, String> managed = new LinkedHashMap<>();
        for (String name : managedNames.stream().sorted().toList()) {
            managed.put(name, hasher.sha256(destination.resolve(name)));
        }
        new ServerInstallManifest(
            1,
            SculkBuildVersion.current(),
            version,
            "server",
            Instant.parse("2026-08-20T00:00:00Z"),
            hasher.sha256(destination.resolve(ServerManagedFilePolicy.runtimeJarName(version))),
            "server-verifier-test",
            ServerLauncherPlatform.WINDOWS,
            Optional.empty(),
            managed
        ).write(destination.resolve(ServerManagedFilePolicy.INSTALL_MANIFEST));

        assertEquals(
            "installed-server",
            new InstalledServerRuntimeVerifier(hasher)
                .verify(Optional.of(destination), version)
                .getFirst()
                .component()
        );
    }

    @Test
    void repairPlanningDoesNotInferOwnershipFromTheServerDirectoryName() {
        SculkVerifyResult verification = new SculkVerifyResult(List.of(
            new SculkVerifyResult.TargetResult(
                "26.2",
                RuntimeTarget.SERVER,
                List.of(new VerificationFinding(
                    VerificationSeverity.FAIL,
                    "installed-server-user-owned",
                    "server destination has no Sculk-owned install manifest",
                    ".sculk/install.json",
                    "missing"
                ))
            )
        ));

        assertEquals(
            "manual-server-destination-selection",
            new SculkRepairPlanner().plan(verification).actions().getFirst().action()
        );
    }

    private static void writeRuntimeJar(final Path path) throws Exception {
        try (OutputStream output = Files.newOutputStream(path); JarOutputStream archive = new JarOutputStream(output)) {
            archive.putNextEntry(new JarEntry("test/Marker.class"));
            archive.write(new byte[] {(byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE, 0, 0, 0, 69});
            archive.closeEntry();
        }
    }
}
