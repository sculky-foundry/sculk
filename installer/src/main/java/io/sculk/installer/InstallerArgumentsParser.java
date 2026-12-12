package io.sculk.installer;

import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.RuntimeTargetCompatibilityParser;
import io.sculk.patcher.install.InstallMode;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

final class InstallerArgumentsParser {
    private final MinecraftInstallationDirectoryResolver minecraftDirectoryResolver;

    InstallerArgumentsParser() {
        this(new MinecraftInstallationDirectoryResolver());
    }

    InstallerArgumentsParser(
        final MinecraftInstallationDirectoryResolver minecraftDirectoryResolver
    ) {
        this.minecraftDirectoryResolver = minecraftDirectoryResolver;
    }

    ParseResult parse(final String[] args) {
        InstallMode mode = null;
        String version = null;
        Set<RuntimeTarget> targets = EnumSet.noneOf(RuntimeTarget.class);
        boolean experimental = false;
        Path workspace = Path.of("").toAbsolutePath().normalize();
        Path supportedVersionsPath = Path.of("manifests", "supported-versions.json");
        Optional<String> classFilter = Optional.empty();
        Optional<String> methodFilter = Optional.empty();
        Optional<String> containerJar = Optional.empty();
        String fromVersion = "26.1";
        Path minecraftDirectory = this.minecraftDirectoryResolver.resolve();
        boolean minecraftDirectoryExplicit = false;
        Path serverDirectory = null;
        Optional<Path> javaHome = Optional.empty();
        boolean acceptMinecraftEula = false;
        boolean reinstall = false;
        boolean repair = false;
        boolean strict = false;
        boolean exactClassFilter = false;
        boolean includeBytecode = false;
        boolean writeInspectReport = false;
        boolean jsonEvents = false;
        boolean help = false;
        List<String> diagnostics = new ArrayList<>();

        for (int index = 0; index < args.length; index++) {
            switch (args[index]) {
                case "--preflight" -> mode = setMode(mode, InstallMode.PREFLIGHT);
                case "--dry-run" -> mode = setMode(mode, InstallMode.DRY_RUN);
                case "--patch-dry-run" -> mode = setMode(mode, InstallMode.PATCH_DRY_RUN);
                case "--build-local-runtime" -> mode = setMode(mode, InstallMode.BUILD_LOCAL_RUNTIME);
                case "--inspect-targets" -> mode = setMode(mode, InstallMode.INSPECT_TARGETS);
                case "--launcher-profile-dry-run" -> mode = setMode(mode, InstallMode.LAUNCHER_PROFILE_DRY_RUN);
                case "--install-client" -> mode = setMode(mode, InstallMode.LAUNCHER_PROFILE_INSTALL);
                case "--install-server" -> mode = setMode(mode, InstallMode.SERVER_INSTALL);
                case "--install-all" -> mode = setMode(mode, InstallMode.ALL_INSTALL);
                case "--verify", "verify" -> mode = setMode(mode, InstallMode.VERIFY);
                case "--repair-plan", "repair-plan" -> mode = setMode(mode, InstallMode.REPAIR_PLAN);
                case "--remove-dry-run", "remove-dry-run" -> mode = setMode(mode, InstallMode.REMOVE_DRY_RUN);
                case "--release-status", "release-status" -> mode = setMode(mode, InstallMode.RELEASE_STATUS);
                case "--discover-releases" -> mode = setMode(mode, InstallMode.DISCOVER_RELEASES);
                case "--container-jar" -> containerJar = Optional.of(requireValue(args, ++index, "--container-jar"));
                case "--class" -> classFilter = Optional.of(requireValue(args, ++index, "--class"));
                case "--method" -> methodFilter = Optional.of(requireValue(args, ++index, "--method"));
                case "--from-version" -> fromVersion = requireValue(args, ++index, "--from-version");
                case "--minecraft-dir" -> {
                    minecraftDirectory = Path.of(requireValue(args, ++index, "--minecraft-dir")).toAbsolutePath().normalize();
                    minecraftDirectoryExplicit = true;
                }
                case "--server-dir" ->
                    serverDirectory = Path.of(requireValue(args, ++index, "--server-dir")).toAbsolutePath().normalize();
                case "--java-home" ->
                    javaHome = Optional.of(Path.of(requireValue(args, ++index, "--java-home")).toAbsolutePath().normalize());
                case "--accept-minecraft-eula", "--eula" -> acceptMinecraftEula = true;
                case "--repair" -> repair = true;
                case "--reinstall" -> reinstall = true;
                case "--strict" -> strict = true;
                case "--exact-class" -> exactClassFilter = true;
                case "--bytecode" -> includeBytecode = true;
                case "--write-report" -> writeInspectReport = true;
                case "--json-events" -> jsonEvents = true;
                case "--experimental" -> experimental = true;
                case "--help" -> help = true;
                case "--version" -> version = requireValue(args, ++index, "--version");
                case "--workspace" ->
                    workspace = Path.of(requireValue(args, ++index, "--workspace")).toAbsolutePath().normalize();
                case "--supported-versions" ->
                    supportedVersionsPath = Path.of(requireValue(args, ++index, "--supported-versions"));
                case "--target" -> targets = parseTargets(requireValue(args, ++index, "--target"));
                case "--legacy-target" -> {
                    RuntimeTargetCompatibilityParser.ParseResult parsed = RuntimeTargetCompatibilityParser.parse(
                        requireValue(args, ++index, "--legacy-target")
                    );
                    if (!parsed.deprecated()) {
                        throw new IllegalArgumentException("--legacy-target accepts only deprecated target names");
                    }
                    targets = EnumSet.of(parsed.target());
                    diagnostics.add(parsed.deprecationDiagnostic().orElseThrow());
                }
                default -> throw new IllegalArgumentException("Unknown argument: " + args[index]);
            }
        }

        if (!help) {
            if (mode == null) {
                throw new IllegalArgumentException("Choose exactly one Sculk command mode");
            }
            if (requiresVersion(mode) && (version == null || version.isBlank())) {
                throw new IllegalArgumentException("--version is required");
            }
            if ("all".equals(version) && mode != InstallMode.BUILD_LOCAL_RUNTIME && mode != InstallMode.ALL_INSTALL) {
                throw new IllegalArgumentException("--version all requires --build-local-runtime or --install-all");
            }
            if (requiresTarget(mode) && targets.isEmpty()) {
                throw new IllegalArgumentException("--target is required");
            }
            if ((mode == InstallMode.LAUNCHER_PROFILE_DRY_RUN || mode == InstallMode.LAUNCHER_PROFILE_INSTALL)
                && targets.isEmpty()) {
                targets = EnumSet.of(RuntimeTarget.CLIENT);
            }
            if (mode == InstallMode.SERVER_INSTALL && targets.isEmpty()) {
                targets = EnumSet.of(RuntimeTarget.SERVER);
            }
            if (mode == InstallMode.ALL_INSTALL && targets.isEmpty()) {
                targets = EnumSet.allOf(RuntimeTarget.class);
            }
            if ((mode == InstallMode.LAUNCHER_PROFILE_DRY_RUN || mode == InstallMode.LAUNCHER_PROFILE_INSTALL)
                && !targets.equals(Set.of(RuntimeTarget.CLIENT))) {
                throw new IllegalArgumentException("Client profile commands only accept the client target");
            }
            if (mode == InstallMode.SERVER_INSTALL && !targets.equals(Set.of(RuntimeTarget.SERVER))) {
                throw new IllegalArgumentException("Server installation only accepts the server target");
            }
            if (mode == InstallMode.ALL_INSTALL && !targets.equals(EnumSet.allOf(RuntimeTarget.class))) {
                throw new IllegalArgumentException("Combined installation requires both public targets");
            }
            if (repair && reinstall) {
                throw new IllegalArgumentException("--repair and --reinstall are mutually exclusive");
            }
            boolean supportsClientRecovery = mode == InstallMode.LAUNCHER_PROFILE_DRY_RUN
                || mode == InstallMode.LAUNCHER_PROFILE_INSTALL
                || mode == InstallMode.ALL_INSTALL
                || (mode == InstallMode.PREFLIGHT && targets.contains(RuntimeTarget.CLIENT));
            if ((repair || reinstall) && !supportsClientRecovery) {
                throw new IllegalArgumentException(
                    "--repair and --reinstall require a client installation or client preflight"
                );
            }
            boolean installsServer = mode == InstallMode.SERVER_INSTALL
                || mode == InstallMode.ALL_INSTALL
                || (mode == InstallMode.PREFLIGHT && targets.contains(RuntimeTarget.SERVER));
            boolean verifiesServer = (mode == InstallMode.VERIFY || mode == InstallMode.REPAIR_PLAN)
                && (targets.isEmpty() || targets.contains(RuntimeTarget.SERVER));
            boolean installsClient = mode == InstallMode.LAUNCHER_PROFILE_INSTALL
                || mode == InstallMode.ALL_INSTALL
                || (mode == InstallMode.PREFLIGHT && targets.contains(RuntimeTarget.CLIENT));
            if (serverDirectory != null && !installsServer && !verifiesServer) {
                throw new IllegalArgumentException("--server-dir requires a server install or server verification");
            }
            if (acceptMinecraftEula && !installsServer) {
                throw new IllegalArgumentException("--accept-minecraft-eula requires a server install");
            }
            if (javaHome.isPresent() && !installsServer) {
                throw new IllegalArgumentException("--java-home requires a server install");
            }
            if (minecraftDirectoryExplicit && !installsClient
                && !(mode == InstallMode.BUILD_LOCAL_RUNTIME && targets.contains(RuntimeTarget.CLIENT))
                && mode != InstallMode.VERIFY && mode != InstallMode.REPAIR_PLAN && mode != InstallMode.RELEASE_STATUS
                && mode != InstallMode.LAUNCHER_PROFILE_DRY_RUN) {
                throw new IllegalArgumentException("--minecraft-dir requires a client install");
            }
        }

        InstallerCommandOptions options = new InstallerCommandOptions(
            version,
            targets,
            experimental,
            workspace,
            supportedVersionsPath,
            classFilter,
            methodFilter,
            containerJar,
            fromVersion,
            minecraftDirectory,
            reinstall,
            repair,
            strict,
            exactClassFilter,
            includeBytecode,
            writeInspectReport,
            jsonEvents,
            Optional.ofNullable(serverDirectory)
        );
        Path defaultServerRoot = Path.of(System.getProperty("user.home"), ".sculk", "servers")
            .toAbsolutePath().normalize();
        Path resolvedServerDirectory = serverDirectory == null && version != null
            ? ("all".equals(version) ? defaultServerRoot
                : defaultServerRoot.resolve("sculk-" + version + "-server"))
            : serverDirectory;
        InstallerServerOptions serverOptions = resolvedServerDirectory == null
            ? null
            : new InstallerServerOptions(resolvedServerDirectory, javaHome, acceptMinecraftEula);
        InstallerCommand command = help ? new InstallerCommand.Help(options) : command(mode, options, serverOptions);
        return new ParseResult(command, diagnostics);
    }

    private static InstallerCommand command(
        final InstallMode mode,
        final InstallerCommandOptions options,
        final InstallerServerOptions serverOptions
    ) {
        return switch (mode) {
            case PREFLIGHT -> new InstallerCommand.Preflight(
                options,
                java.util.Objects.requireNonNull(serverOptions)
            );
            case DRY_RUN -> new InstallerCommand.DryRun(options);
            case PATCH_DRY_RUN -> new InstallerCommand.PatchDryRun(options);
            case BUILD_LOCAL_RUNTIME -> new InstallerCommand.BuildLocalRuntime(options);
            case INSPECT_TARGETS -> new InstallerCommand.InspectTargets(options);
            case LAUNCHER_PROFILE_DRY_RUN -> new InstallerCommand.LauncherProfileDryRun(options);
            case LAUNCHER_PROFILE_INSTALL -> new InstallerCommand.InstallClient(options);
            case SERVER_INSTALL -> new InstallerCommand.InstallServer(
                options,
                java.util.Objects.requireNonNull(serverOptions)
            );
            case ALL_INSTALL -> new InstallerCommand.InstallAll(
                options,
                java.util.Objects.requireNonNull(serverOptions)
            );
            case VERIFY -> new InstallerCommand.Verify(options);
            case REPAIR_PLAN -> new InstallerCommand.RepairPlan(options);
            case REMOVE_DRY_RUN -> new InstallerCommand.RemoveDryRun(options);
            case RELEASE_STATUS -> new InstallerCommand.ReleaseStatus(options);
            case DISCOVER_RELEASES -> new InstallerCommand.DiscoverReleases(options);
        };
    }

    private static boolean requiresVersion(final InstallMode mode) {
        return mode != InstallMode.DISCOVER_RELEASES
            && mode != InstallMode.VERIFY
            && mode != InstallMode.REPAIR_PLAN
            && mode != InstallMode.REMOVE_DRY_RUN;
    }

    private static boolean requiresTarget(final InstallMode mode) {
        return mode == InstallMode.PREFLIGHT
            || mode == InstallMode.DRY_RUN
            || mode == InstallMode.PATCH_DRY_RUN
            || mode == InstallMode.BUILD_LOCAL_RUNTIME
            || mode == InstallMode.INSPECT_TARGETS
            || mode == InstallMode.RELEASE_STATUS;
    }

    private static InstallMode setMode(final InstallMode current, final InstallMode requested) {
        if (current != null && current != requested) {
            throw new IllegalArgumentException("Choose exactly one Sculk command mode");
        }
        return requested;
    }

    private static Set<RuntimeTarget> parseTargets(final String value) {
        if ("all".equalsIgnoreCase(value)) {
            return EnumSet.allOf(RuntimeTarget.class);
        }
        return EnumSet.of(RuntimeTarget.parse(value));
    }

    private static String requireValue(final String[] args, final int index, final String option) {
        if (index >= args.length || args[index].startsWith("--")) {
            throw new IllegalArgumentException(option + " requires a value");
        }
        return args[index];
    }

    record ParseResult(InstallerCommand command, List<String> deprecationDiagnostics) {
        ParseResult {
            deprecationDiagnostics = List.copyOf(deprecationDiagnostics);
        }
    }
}
