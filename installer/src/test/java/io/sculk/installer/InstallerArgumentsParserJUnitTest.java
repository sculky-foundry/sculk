package io.sculk.installer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.json.JSONParser;
import io.sculk.patcher.manifest.SupportedVersion;
import io.sculk.patcher.manifest.SupportedVersions;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

final class InstallerArgumentsParserJUnitTest {
    private final InstallerArgumentsParser parser = new InstallerArgumentsParser();

    @TempDir
    Path tempRoot;

    @Test
    void allVersionInstallationUsesAParentDirectoryAndRequiresAnExplicitSupportedMode() {
        var all = assertInstanceOf(InstallerCommand.InstallAll.class, this.parser.parse(new String[] {
            "--install-all", "--version", "all", "--experimental", "--reinstall"
        }).command());
        assertEquals(Path.of(System.getProperty("user.home"), ".sculk", "servers").toAbsolutePath().normalize(),
            all.serverOptions().serverDirectory());
        assertEquals(Set.of(RuntimeTarget.CLIENT, RuntimeTarget.SERVER), all.options().targets());
        assertTrue(all.options().experimental());
        assertTrue(all.options().reinstall());
        var explicit = assertInstanceOf(InstallerCommand.InstallAll.class, this.parser.parse(new String[] {
            "--install-all", "--version", "all", "--server-dir", this.tempRoot.toString()
        }).command());
        assertEquals(this.tempRoot, explicit.serverOptions().serverDirectory());
        for (String mode : List.of("--install-client", "--install-server", "--preflight")) {
            assertThrows(IllegalArgumentException.class, () -> this.parser.parse(new String[] {
                mode, "--version", "all", "--target", "all"
            }));
        }
    }

    @Test
    void batchBuildProgressNeverMovesBackwardsBetweenVersions() {
        for (int count : new int[] {1, 6}) {
            var reporter = new ConsoleInstallerProgressReporter(new PrintStream(new ByteArrayOutputStream()));
            reporter.report(2, "Preparing runtime build...");
            for (int version = 0; version < count; version++) {
                for (int phase : new int[] {0, 30, 60}) {
                    int percent = InstallerCommandHandler.localBuildProgress(version, count, phase);
                    assertTrue(percent >= 2 && percent < 92);
                    reporter.report(percent, "Building version " + version);
                }
            }
            reporter.report(92, "Finalising runtime build...");
            reporter.report(100, "Runtime build completed successfully.");
        }
    }

    @Test
    void batchRuntimeBuildSelectsStableVersionsAndExplicitlyOptedInPreview() {
        var catalog = new io.sculk.patcher.manifest.SupportedVersionsLoader().load(
            Path.of("..", "manifests", "supported-versions.json")
        );
        var stable = this.parser.parse(new String[] {
            "--build-local-runtime", "--version", "all", "--target", "all"
        }).command().options();
        var preview = this.parser.parse(new String[] {
            "--build-local-runtime", "--version", "all", "--target", "all", "--experimental"
        }).command().options();
        var all = List.of("26.1", "26.1.1", "26.1.2", "26.2", "26.3", "26.4");
        assertEquals(all, InstallerCommandHandler.localBuildVersions(stable, catalog));

        var fixtureVersions = new ArrayList<>(catalog.versions());
        var latest = fixtureVersions.removeLast();
        fixtureVersions.add(new SupportedVersion(latest.id(), latest.minecraftVersionPattern(),
            "26.4-snapshot-1", false, latest.targets(), latest.targetCompositions()));
        var fixture = new SupportedVersions(fixtureVersions);
        assertEquals(all.subList(0, 5), InstallerCommandHandler.localBuildVersions(stable, fixture));
        assertEquals(all, InstallerCommandHandler.localBuildVersions(preview, fixture));
    }

    @Test
    void localClientBuildAcceptsAnIsolatedVerificationClasspathDirectory() {
        Path minecraft = this.tempRoot.resolve("verification-minecraft");
        InstallerCommand.BuildLocalRuntime command = assertInstanceOf(
            InstallerCommand.BuildLocalRuntime.class,
            this.parser.parse(new String[] {
                "--build-local-runtime", "--version", "26.4", "--target", "client",
                "--minecraft-dir", minecraft.toString()
            }).command()
        );
        assertEquals(minecraft.toAbsolutePath().normalize(), command.options().minecraftDirectory());
        assertFalse(Files.exists(minecraft));
        assertThrows(IllegalArgumentException.class, () -> this.parser.parse(new String[] {
            "--build-local-runtime", "--version", "26.4", "--target", "server",
            "--minecraft-dir", minecraft.toString()
        }));
    }

    @Test
    void reportsMissingRequiredArgumentsBeforeAnyCommandRuns() {
        IllegalArgumentException missingVersion = assertThrows(
            IllegalArgumentException.class,
            () -> this.parser.parse(new String[] {"--install-client"})
        );
        assertEquals("--version is required", missingVersion.getMessage());

        IllegalArgumentException missingTarget = assertThrows(
            IllegalArgumentException.class,
            () -> this.parser.parse(new String[] {"--dry-run", "--version", "26.2"})
        );
        assertEquals("--target is required", missingTarget.getMessage());
    }

    @Test
    void serverAndAllInstallsProduceTypedCommandsWithSafeDefaults() {
        Path defaultServerRoot = Path.of(System.getProperty("user.home"), ".sculk", "servers")
            .toAbsolutePath().normalize();

        InstallerCommand.InstallServer server = assertInstanceOf(
            InstallerCommand.InstallServer.class,
            this.parser.parse(new String[] {"--install-server", "--version", "26.2"}).command()
        );
        assertEquals(Set.of(RuntimeTarget.SERVER), server.options().targets());
        assertEquals(
            defaultServerRoot.resolve("sculk-26.2-server"),
            server.serverOptions().serverDirectory()
        );
        assertTrue(server.serverOptions().javaHome().isEmpty());
        assertFalse(server.serverOptions().acceptMinecraftEula());

        InstallerCommand.InstallAll all = assertInstanceOf(
            InstallerCommand.InstallAll.class,
            this.parser.parse(new String[] {
                "--install-all",
                "--version", "26.1.2",
                "--server-dir", this.tempRoot.resolve("Server With Spaces").toString(),
                "--java-home", this.tempRoot.resolve("Java 25").toString(),
                "--accept-minecraft-eula"
            }).command()
        );
        assertEquals(Set.of(RuntimeTarget.CLIENT, RuntimeTarget.SERVER), all.options().targets());
        assertEquals(
            this.tempRoot.resolve("Server With Spaces").toAbsolutePath().normalize(),
            all.serverOptions().serverDirectory()
        );
        assertEquals(
            this.tempRoot.resolve("Java 25").toAbsolutePath().normalize(),
            all.serverOptions().javaHome().orElseThrow()
        );
        assertTrue(all.serverOptions().acceptMinecraftEula());
    }

    @Test
    void preflightIsTypedAndDoesNotMutateDestinationFilesystems() throws Exception {
        InstallerCommand.Preflight parsed = assertInstanceOf(
            InstallerCommand.Preflight.class,
            this.parser.parse(new String[] {
                "--preflight",
                "--version", "26.2",
                "--target", "all",
                "--minecraft-dir", this.tempRoot.resolve("Minecraft").toString(),
                "--server-dir", this.tempRoot.resolve("Server").toString()
            }).command()
        );
        assertEquals(Set.of(RuntimeTarget.CLIENT, RuntimeTarget.SERVER), parsed.options().targets());

        InstallerExecutionResult result = SculkInstaller.run(new String[] {
            "--preflight",
            "--version", "26.2",
            "--target", "all",
            "--workspace", Path.of("..").toAbsolutePath().normalize().toString(),
            "--minecraft-dir", this.tempRoot.resolve("Minecraft").toString(),
            "--server-dir", this.tempRoot.resolve("Server").toString()
        });
        assertEquals(
            InstallerExitCode.SUCCESS,
            result.exitCode(),
            result.failure() == null ? result.standardOutput() : result.failure().getMessage()
        );
        assertTrue(result.standardOutput().contains("preflight passed"));
        try (var children = Files.list(this.tempRoot)) {
            assertTrue(children.findAny().isEmpty(), "preflight must not create probe files");
        }
    }

    @Test
    void rejectsTargetSelectionsThatCannotProduceTheRequestedInstallation() {
        IllegalArgumentException server = assertThrows(
            IllegalArgumentException.class,
            () -> this.parser.parse(new String[] {
                "--install-server", "--version", "26.2", "--target", "client"
            })
        );
        assertEquals("Server installation only accepts the server target", server.getMessage());

        IllegalArgumentException all = assertThrows(
            IllegalArgumentException.class,
            () -> this.parser.parse(new String[] {
                "--install-all", "--version", "26.2", "--target", "client"
            })
        );
        assertEquals("Combined installation requires both public targets", all.getMessage());
    }

    @Test
    void serverOnlyOptionsAreRejectedWithoutAServerInstall() {
        IllegalArgumentException eula = assertThrows(
            IllegalArgumentException.class,
            () -> this.parser.parse(new String[] {
                "--install-client", "--version", "26.2", "--eula"
            })
        );
        assertEquals("--accept-minecraft-eula requires a server install", eula.getMessage());

        IllegalArgumentException serverDirectory = assertThrows(
            IllegalArgumentException.class,
            () -> this.parser.parse(new String[] {
                "--install-client", "--version", "26.2", "--server-dir", "server"
            })
        );
        assertEquals("--server-dir requires a server install or server verification", serverDirectory.getMessage());
    }

    @Test
    void acceptsAnExplicitServerDirectoryForReadOnlyServerVerification() {
        Path serverDirectory = this.tempRoot.resolve("verify-server");
        InstallerCommand.Verify command = assertInstanceOf(
            InstallerCommand.Verify.class,
            this.parser.parse(new String[] {
                "verify", "--version", "26.2", "--target", "server",
                "--server-dir", serverDirectory.toString()
            }).command()
        );

        assertEquals(serverDirectory.toAbsolutePath().normalize(), command.options().serverDirectory().orElseThrow());
    }

    @Test
    void rejectsConflictingModesAndInstallRecoveryFlags() {
        IllegalArgumentException modes = assertThrows(
            IllegalArgumentException.class,
            () -> this.parser.parse(new String[] {"verify", "--dry-run"})
        );
        assertEquals("Choose exactly one Sculk command mode", modes.getMessage());

        IllegalArgumentException recovery = assertThrows(
            IllegalArgumentException.class,
            () -> this.parser.parse(new String[] {
                "--install-client", "--version", "26.2", "--repair", "--reinstall"
            })
        );
        assertEquals("--repair and --reinstall are mutually exclusive", recovery.getMessage());

        IllegalArgumentException serverRecovery = assertThrows(
            IllegalArgumentException.class,
            () -> this.parser.parse(new String[] {
                "--install-server", "--version", "26.2", "--repair"
            })
        );
        assertEquals(
            "--repair and --reinstall require a client installation or client preflight",
            serverRecovery.getMessage()
        );
    }

    @Test
    void rejectsUnknownCommandWithoutCreatingWorkspaceState() throws Exception {
        InstallerExecutionResult result = SculkInstaller.run(new String[] {
            "--unknown", "--workspace", this.tempRoot.toString()
        });

        assertEquals(InstallerExitCode.USAGE_ERROR, result.exitCode());
        assertEquals("Unknown argument: --unknown", result.failure().getMessage());
        try (var entries = Files.list(this.tempRoot)) {
            assertTrue(entries.findAny().isEmpty());
        }
    }

    @Test
    void helpIsACommandThatNeedsNoWorkspaceManifest() {
        InstallerExecutionResult result = SculkInstaller.run(new String[] {"--help"});

        assertEquals(InstallerExitCode.SUCCESS, result.exitCode());
        assertTrue(result.standardOutput().startsWith("Usage:"));
        assertTrue(result.standardOutput().contains("Sculk release-status"));
    }

    @Test
    void compatibilityAliasesProduceTypedCommands() {
        assertInstanceOf(InstallerCommand.Verify.class, this.parser.parse(new String[] {"verify"}).command());
        assertInstanceOf(
            InstallerCommand.RepairPlan.class,
            this.parser.parse(new String[] {"repair-plan"}).command()
        );
        assertInstanceOf(
            InstallerCommand.RemoveDryRun.class,
            this.parser.parse(new String[] {"remove-dry-run"}).command()
        );
        assertInstanceOf(
            InstallerCommand.ReleaseStatus.class,
            this.parser.parse(new String[] {
                "release-status", "--version", "26.2", "--target", "client"
            }).command()
        );
    }

    @Test
    void deprecatedTargetAliasIsMappedWithOneDiagnostic() {
        InstallerArgumentsParser.ParseResult parsed = this.parser.parse(new String[] {
            "--dry-run", "--version", "26.2", "--legacy-target", "integrated-server"
        });

        assertEquals(List.of(RuntimeTarget.CLIENT), parsed.command().options().targets().stream().toList());
        assertEquals(1, parsed.deprecationDiagnostics().size());
        assertTrue(parsed.deprecationDiagnostics().getFirst().contains("maps to 'client'"));
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void preservesWindowsPathsAsNormalizedAbsoluteValues() {
        InstallerCommand command = this.parser.parse(new String[] {
            "--launcher-profile-dry-run",
            "--version", "26.2",
            "--workspace", "C:\\Sculk Workspace",
            "--minecraft-dir", "D:\\Minecraft Test"
        }).command();

        assertEquals(Path.of("C:\\Sculk Workspace"), command.options().workspace());
        assertEquals(Path.of("D:\\Minecraft Test"), command.options().minecraftDirectory());
    }

    @Test
    void minecraftDirectoryResolverUsesExactPlatformLocations() {
        MinecraftInstallationDirectoryResolver resolver =
            new MinecraftInstallationDirectoryResolver();
        Path home = this.tempRoot.resolve("User Home");

        assertEquals(
            Path.of("C:\\Users\\Sculk\\AppData\\Roaming", ".minecraft")
                .toAbsolutePath()
                .normalize(),
            resolver.resolve(
                "Windows 11",
                Map.of("APPDATA", "C:\\Users\\Sculk\\AppData\\Roaming"),
                home
            )
        );
        assertEquals(
            home.toAbsolutePath()
                .normalize()
                .resolve("Library")
                .resolve("Application Support")
                .resolve("minecraft"),
            resolver.resolve("Mac OS X", Map.of(), home)
        );
        assertEquals(
            home.toAbsolutePath().normalize().resolve(".minecraft"),
            resolver.resolve("Linux", Map.of(), home)
        );
    }

    @Test
    void exitCodesAndConsoleMessagesAreExplicitAndTestable() {
        assertEquals(0, InstallerExecutionResult.success().exitCode().value());
        assertEquals(1, InstallerExecutionResult.verificationFailed("verification failed").exitCode().value());
        assertEquals(2, InstallerExitCode.USAGE_ERROR.value());
        assertEquals(3, InstallerExitCode.ENVIRONMENT_UNAVAILABLE.value());
        assertEquals(4, InstallerExitCode.INTEGRITY_OR_SECURITY_FAILURE.value());
        assertEquals(5, InstallerExitCode.USER_CANCELLED.value());
        assertEquals(6, InstallerExitCode.RELEASE_OR_TARGET_UNAVAILABLE.value());

        PatcherException failure = new PatcherException("primary", new IOException("cause"));
        failure.addSuppressed(new IOException("cleanup"));
        InstallerExecutionResult result = InstallerExecutionResult.commandFailed(failure)
            .withDiagnostics(List.of("deprecated target"));
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();

        new InstallerConsoleRenderer().render(
            result,
            new PrintStream(stdout, true, StandardCharsets.UTF_8),
            new PrintStream(stderr, true, StandardCharsets.UTF_8)
        );

        assertEquals(1, result.exitCode().value());
        assertEquals("", stdout.toString(StandardCharsets.UTF_8));
        String error = stderr.toString(StandardCharsets.UTF_8);
        assertTrue(error.contains("Sculk warning: deprecated target"));
        assertTrue(error.contains(
            "Sculk operation failed: SculkError: primary; caused by IOException: cause; "
                + "cleanup failed with IOException: cleanup."
        ));
        assertEquals(2, error.lines().count());
        assertFalse(error.contains("at io.sculk"));
    }

    @Test
    void consoleProgressIsMonotonicAndOmitsPercentages() {
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ConsoleInstallerProgressReporter reporter = new ConsoleInstallerProgressReporter(
            new PrintStream(stdout, true, StandardCharsets.UTF_8)
        );

        reporter.report(2, "Preparing installation...");
        reporter.report(12, "Downloading Minecraft files...");
        reporter.report(78, "Installing Sculk client...");
        reporter.report(100, "Installation completed successfully.");

        assertEquals(
            "Preparing installation..." + System.lineSeparator()
                + "Downloading Minecraft files..." + System.lineSeparator()
                + "Installing Sculk client..." + System.lineSeparator()
                + "Installation completed successfully." + System.lineSeparator(),
            stdout.toString(StandardCharsets.UTF_8)
        );
    }

    @Test
    void jsonEventsUseJsonLinesAndOneFinalResultForSuccessAndUsageFailure() {
        assertJSONEventResult(
            new String[] {"--help", "--json-events"},
            InstallerExitCode.SUCCESS,
            "success"
        );
        assertJSONEventResult(
            new String[] {"--unknown", "--json-events"},
            InstallerExitCode.USAGE_ERROR,
            "failed"
        );
    }

    private static void assertJSONEventResult(
        final String[] arguments,
        final InstallerExitCode expectedExitCode,
        final String expectedStatus
    ) {
        InstallerExecutionResult result = SculkInstaller.run(arguments);
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        new InstallerConsoleRenderer().render(
            result,
            new PrintStream(stdout, true, StandardCharsets.UTF_8),
            new PrintStream(stderr, true, StandardCharsets.UTF_8)
        );

        List<io.sculk.patcher.json.JSONValue.JSONObject> events = stdout
            .toString(StandardCharsets.UTF_8)
            .lines()
            .map(line -> JSONParser.parse(line).asObject())
            .toList();
        assertFalse(events.isEmpty());
        if (expectedExitCode == InstallerExitCode.SUCCESS) {
            assertEquals("phase", events.getFirst().requiredString("type"));
        }
        assertEquals(
            1L,
            events.stream().filter(event -> "result".equals(event.requiredString("type"))).count()
        );
        var finalEvent = events.getLast();
        assertEquals("result", finalEvent.requiredString("type"));
        assertEquals(expectedStatus, finalEvent.requiredString("status"));
        assertEquals(expectedExitCode.value(), finalEvent.requiredLong("exitCode"));
        assertEquals(expectedExitCode, result.exitCode());
        assertFalse(stdout.toString(StandardCharsets.UTF_8).contains("Usage:\n"));
    }
}
