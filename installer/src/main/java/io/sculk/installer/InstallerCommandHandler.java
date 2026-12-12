package io.sculk.installer;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.artifact.ArtifactRetentionPolicy;
import io.sculk.patcher.artifact.OfficialArtifactSession;
import io.sculk.patcher.artifact.WorkspaceArtifactManager;
import io.sculk.patcher.artifact.WorkspaceCommandContext;
import io.sculk.patcher.artifact.WorkspaceCommandResult;
import io.sculk.patcher.artifact.WorkspaceCommandRunner;
import io.sculk.patcher.artifact.WorkspaceHygienePolicy;
import io.sculk.patcher.install.InstallMode;
import io.sculk.patcher.install.InstallPlan;
import io.sculk.patcher.install.InstallPlanner;
import io.sculk.patcher.install.InstallRequest;
import io.sculk.patcher.inspect.ClassInspector;
import io.sculk.patcher.inspect.TargetInspectionRequest;
import io.sculk.patcher.inspect.TargetInspectionResult;
import io.sculk.patcher.inspect.TargetInspector;
import io.sculk.patcher.io.JDKHTTPResourceClient;
import io.sculk.patcher.io.HTTPResourceClient;
import io.sculk.patcher.io.OfficialJarDownloader;
import io.sculk.patcher.io.SHA1Verifier;
import io.sculk.patcher.io.SHA256Hasher;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.launcher.LauncherProfileInstallRequest;
import io.sculk.patcher.launcher.LauncherProfileInstallResult;
import io.sculk.patcher.launcher.LauncherProfileInstaller;
import io.sculk.patcher.launcher.LauncherProfilePlanner;
import io.sculk.patcher.manifest.SupportedVersions;
import io.sculk.patcher.manifest.SupportedVersionsLoader;
import io.sculk.patcher.mojang.MojangManifestClient;
import io.sculk.patcher.overlay.OverlayCompiler;
import io.sculk.patcher.patch.LauncherClientRuntimeBuildResult;
import io.sculk.patcher.patch.LocalRuntimeBuildResult;
import io.sculk.patcher.patch.LocalRuntimeBuilder;
import io.sculk.patcher.patch.PatchDryRunExecutor;
import io.sculk.patcher.patch.PatchDryRunRequest;
import io.sculk.patcher.patch.PatchDryRunResult;
import io.sculk.patcher.patch.PatchSetManifestLoader;
import io.sculk.patcher.patch.PrivateRuntimeBuildResult;
import io.sculk.patcher.release.ManualSmokeEvidenceCatalog;
import io.sculk.patcher.release.ManualSmokeEvidenceLoader;
import io.sculk.patcher.release.MinecraftReleaseDiscovery;
import io.sculk.patcher.release.ReleaseStatusRequest;
import io.sculk.patcher.release.ReleaseStatusResult;
import io.sculk.patcher.release.ReleaseStatusService;
import io.sculk.patcher.server.ServerInstallRequest;
import io.sculk.patcher.server.ServerInstallResult;
import io.sculk.patcher.server.ServerInstallTransaction;
import io.sculk.patcher.server.ServerLauncherPlatform;
import io.sculk.patcher.verify.MinecraftRuntimeClasspathResolver;
import io.sculk.patcher.verify.SculkRemovePlanResult;
import io.sculk.patcher.verify.SculkRemovePlanner;
import io.sculk.patcher.verify.SculkRepairPlanResult;
import io.sculk.patcher.verify.SculkRepairPlanner;
import io.sculk.patcher.verify.SculkVerifyRequest;
import io.sculk.patcher.verify.SculkVerifyResult;
import io.sculk.patcher.verify.SculkVerifier;
import io.sculk.patcher.verify.ValidationStatusCatalog;
import io.sculk.patcher.verify.ValidationStatusLoader;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

class InstallerCommandHandler {
    private final InstallerProgressReporter progress;
    private final HTTPResourceClient httpClient;

    InstallerCommandHandler() {
        this(InstallerProgressReporter.noOp());
    }

    InstallerCommandHandler(final InstallerProgressReporter progress) {
        this(progress, new JDKHTTPResourceClient());
    }

    InstallerCommandHandler(final InstallerProgressReporter progress, final HTTPResourceClient httpClient) {
        this.progress = progress;
        this.httpClient = java.util.Objects.requireNonNull(httpClient);
    }

    InstallerExecutionResult handle(final InstallerCommand command) {
        InstallerCommandOptions options = command.options();
        InstallerEvent phase = InstallerEvent.phase(command.getClass().getSimpleName());
        if (command instanceof InstallerCommand.Help) {
            return InstallerExecutionResult.success(InstallerUsage.text())
                .withEvents(List.of(phase));
        }

        this.progress.report(2, activityMessage(command));
        InstallerExecutionResult result = execute(command, options).withLeadingEvents(List.of(phase));
        if (result.succeeded()) {
            this.progress.report(100, completionMessage(command));
        }
        return result;
    }

    private InstallerExecutionResult execute(
        final InstallerCommand command,
        final InstallerCommandOptions options
    ) {
        WorkspacePathValidator pathValidator = new WorkspacePathValidator();
        SupportedVersions supportedVersions = new SupportedVersionsLoader().load(
            pathValidator.resolveInside(options.workspace(), options.supportedVersionsPath())
        );
        ValidationStatusCatalog validationStatus = new ValidationStatusLoader().load(pathValidator.resolveInside(
            options.workspace(),
            Path.of("manifests", "validation-status.json")
        ));
        HTTPResourceClient httpClient = this.httpClient;
        SHA1Verifier sha1Verifier = new SHA1Verifier();
        InstallPlanner planner = new InstallPlanner(
            supportedVersions,
            new MojangManifestClient(httpClient),
            pathValidator
        );

        if (command instanceof InstallerCommand.DiscoverReleases) {
            return InstallerExecutionResult.success(discoverReleases(options, httpClient));
        }
        if (command instanceof InstallerCommand.Preflight preflight) {
            InstallerPreflightResult result = new InstallerPreflightService(pathValidator).verify(
                options,
                preflight.serverOptions(),
                supportedVersions
            );
            return InstallerExecutionResult.success(result.description())
                .withEvents(result.events());
        }
        if (command instanceof InstallerCommand.DryRun) {
            return InstallerExecutionResult.success(
                planner.plan(request(options, InstallMode.DRY_RUN)).describe()
            );
        }
        if (command instanceof InstallerCommand.LauncherProfileDryRun) {
            var supported = supportedVersions.requireSupported(
                options.version(),
                RuntimeTarget.CLIENT,
                options.experimental()
            );
            String sourceVersion = supported.sourceVersionFor(options.version());
            return InstallerExecutionResult.success(
                new LauncherProfilePlanner(pathValidator, options.workspace()).plan(
                    options.minecraftDirectory(),
                    options.version(),
                    sourceVersion,
                    options.reinstall()
                ).describe()
            );
        }
        if (command instanceof InstallerCommand.RemoveDryRun) {
            SculkRemovePlanResult result = new SculkRemovePlanner(validationStatus, pathValidator).plan(
                Optional.ofNullable(options.version()),
                options.minecraftDirectory()
            );
            return InstallerExecutionResult.success(result.describe());
        }

        WorkspaceCommandRunner commandRunner = new WorkspaceCommandRunner(
            new WorkspaceArtifactManager(options.workspace(), pathValidator),
            new WorkspaceHygienePolicy(options.workspace(), pathValidator),
            new OfficialJarDownloader(httpClient, sha1Verifier, pathValidator),
            sha1Verifier
        );

        if (command instanceof InstallerCommand.PatchDryRun) {
            return patchDryRun(options, supportedVersions, planner, sha1Verifier, pathValidator, commandRunner);
        }
        if (command instanceof InstallerCommand.BuildLocalRuntime) {
            return buildRuntime(options, supportedVersions, planner, sha1Verifier, pathValidator, commandRunner);
        }
        if (command instanceof InstallerCommand.InspectTargets) {
            return inspectTargets(options, supportedVersions, planner, sha1Verifier, pathValidator, commandRunner);
        }
        if (command instanceof InstallerCommand.InstallClient) {
            return installClient(options, supportedVersions, planner, sha1Verifier, pathValidator, commandRunner);
        }
        if (command instanceof InstallerCommand.InstallServer installServer) {
            return installServer(
                options,
                installServer.serverOptions(),
                supportedVersions,
                planner,
                sha1Verifier,
                pathValidator,
                commandRunner
            );
        }
        if (command instanceof InstallerCommand.InstallAll installAll) {
            return installAll(
                options,
                installAll.serverOptions(),
                supportedVersions,
                planner,
                sha1Verifier,
                pathValidator,
                commandRunner
            );
        }
        if (command instanceof InstallerCommand.Verify) {
            return verify(
                options,
                supportedVersions,
                validationStatus,
                planner,
                sha1Verifier,
                pathValidator,
                commandRunner,
                false
            );
        }
        if (command instanceof InstallerCommand.RepairPlan) {
            return verify(
                options,
                supportedVersions,
                validationStatus,
                planner,
                sha1Verifier,
                pathValidator,
                commandRunner,
                true
            );
        }
        if (command instanceof InstallerCommand.ReleaseStatus) {
            return releaseStatus(
                options,
                supportedVersions,
                validationStatus,
                planner,
                sha1Verifier,
                pathValidator,
                commandRunner
            );
        }
        throw new IllegalArgumentException("Unsupported Sculk command: " + command.getClass().getSimpleName());
    }

    private InstallerExecutionResult patchDryRun(
        final InstallerCommandOptions options,
        final SupportedVersions supportedVersions,
        final InstallPlanner planner,
        final SHA1Verifier sha1Verifier,
        final WorkspacePathValidator pathValidator,
        final WorkspaceCommandRunner commandRunner
    ) {
        InstallPlan plan = planner.plan(request(options, InstallMode.PATCH_DRY_RUN));
        WorkspaceCommandResult<PatchDryRunResult> result = commandRunner.run(
            new WorkspaceCommandContext(options.workspace(), "patch-dry-run"),
            ArtifactRetentionPolicy.KEEP_NO_LOCAL_OUTPUT,
            session -> {
                this.progress.report(15, "Downloading Minecraft files...");
                acquire(plan, session);
                this.progress.report(40, "Compiling Sculk overlays...");
                new OverlayCompiler(pathValidator, supportedVersions).compile(
                    options.workspace(), options.version(), options.targets(), session.sessionRoot()
                );
                this.progress.report(65, "Validating exact patch contracts...");
                PatchDryRunResult dryRun = patchExecutor(supportedVersions, sha1Verifier, pathValidator, session).plan(new PatchDryRunRequest(
                    options.version(), options.targets(), options.experimental(), options.workspace()
                ));
                this.progress.report(92, "Finalising patch validation...");
                return dryRun;
            }
        );
        return commandResult(result.value().describe(), result);
    }

    private InstallerExecutionResult buildRuntime(
        final InstallerCommandOptions options,
        final SupportedVersions supportedVersions,
        final InstallPlanner planner,
        final SHA1Verifier sha1Verifier,
        final WorkspacePathValidator pathValidator,
        final WorkspaceCommandRunner commandRunner
    ) {
        List<InstallPlan> plans = localBuildVersions(options, supportedVersions).stream()
            .map(version -> planner.plan(new InstallRequest(
                version, options.targets(), options.experimental(), options.workspace(), InstallMode.BUILD_LOCAL_RUNTIME
            )))
            .toList();
        Set<Path> retained = plans.stream().flatMap(plan -> options.targets().stream()
            .map(target -> options.workspace().resolve(Path.of(".generated", "runtime", plan.version(), target.id()))))
            .collect(java.util.stream.Collectors.toUnmodifiableSet());
        WorkspaceCommandResult<List<LocalRuntimeBuildResult>> result = commandRunner.run(
            new WorkspaceCommandContext(options.workspace(), "build-local-runtime", retained),
            ArtifactRetentionPolicy.KEEP_REQUESTED_RUNTIME_OUTPUT,
            session -> {
                List<LocalRuntimeBuildResult> builds = new ArrayList<>();
                for (InstallPlan plan : plans) {
                    int index = builds.size();
                    this.progress.report(localBuildProgress(index, plans.size(), 0),
                        "Downloading Minecraft " + plan.officialSourceVersion() + " files...");
                    acquire(plan, session);
                    this.progress.report(localBuildProgress(index, plans.size(), 30),
                        "Compiling Sculk " + plan.version() + " overlays...");
                    new OverlayCompiler(pathValidator, supportedVersions).compile(
                        options.workspace(), plan.version(), options.targets(), session.sessionRoot()
                    );
                    LocalRuntimeBuilder builder = new LocalRuntimeBuilder(
                        patchExecutor(supportedVersions, sha1Verifier, pathValidator, session),
                        new SHA256Hasher(),
                        pathValidator
                    );
                    this.progress.report(localBuildProgress(index, plans.size(), 60),
                        "Building Sculk " + plan.version() + " runtimes...");
                    builds.add(builder.build(
                        new PatchDryRunRequest(plan.version(), options.targets(), options.experimental(), options.workspace()),
                        jvmVerificationClasspath(supportedVersions, sha1Verifier, pathValidator, options, session, plan.version())
                    ));
                }
                this.progress.report(92, "Finalising runtime build...");
                return List.copyOf(builds);
            }
        );
        return commandResult(result.value().stream().map(LocalRuntimeBuildResult::describe)
            .collect(java.util.stream.Collectors.joining(System.lineSeparator())), result);
    }

    static List<String> localBuildVersions(
        final InstallerCommandOptions options,
        final SupportedVersions supportedVersions
    ) {
        return "all".equals(options.version())
            ? supportedVersions.versions().stream()
                .filter(version -> options.experimental() || version.releaseOnly())
                .map(version -> version.id())
                .toList()
            : List.of(options.version());
    }

    static int localBuildProgress(final int versionIndex, final int versionCount, final int phase) {
        return 10 + (80 * versionIndex + phase) / versionCount;
    }

    private InstallerExecutionResult inspectTargets(
        final InstallerCommandOptions options,
        final SupportedVersions supportedVersions,
        final InstallPlanner planner,
        final SHA1Verifier sha1Verifier,
        final WorkspacePathValidator pathValidator,
        final WorkspaceCommandRunner commandRunner
    ) {
        InstallPlan plan = planner.plan(request(options, InstallMode.INSPECT_TARGETS));
        Set<Path> retained = options.writeInspectReport()
            ? options.targets().stream()
                .map(target -> options.workspace().resolve(Path.of("build", "reports", "sculk", "inspect", options.version(), target.id(), "targets.txt")))
                .collect(java.util.stream.Collectors.toUnmodifiableSet())
            : Set.of();
        ArtifactRetentionPolicy retention = retained.isEmpty()
            ? ArtifactRetentionPolicy.KEEP_NO_LOCAL_OUTPUT
            : ArtifactRetentionPolicy.KEEP_EXPLICIT_DEBUG_EVIDENCE;
        WorkspaceCommandResult<TargetInspectionResult> result = commandRunner.run(
            new WorkspaceCommandContext(options.workspace(), "inspect-targets", retained),
            retention,
            session -> {
                this.progress.report(20, "Downloading Minecraft files...");
                acquire(plan, session);
                this.progress.report(55, "Inspecting exact Minecraft targets...");
                TargetInspectionResult inspection = new TargetInspector(
                    supportedVersions,
                    new PatchSetManifestLoader(pathValidator, session.sessionRoot().resolve("overlay")),
                    sha1Verifier,
                    pathValidator,
                    new ClassInspector(),
                    session
                ).inspect(new TargetInspectionRequest(
                    options.version(), options.targets(), options.experimental(), options.workspace(),
                    options.classFilter(), options.methodFilter(), options.containerJar(),
                    options.exactClassFilter(), options.includeBytecode(), options.writeInspectReport()
                ));
                this.progress.report(92, "Finalising target inspection...");
                return inspection;
            }
        );
        return commandResult(result.value().describe(), result);
    }

    private InstallerExecutionResult installClient(
        final InstallerCommandOptions options,
        final SupportedVersions supportedVersions,
        final InstallPlanner planner,
        final SHA1Verifier sha1Verifier,
        final WorkspacePathValidator pathValidator,
        final WorkspaceCommandRunner commandRunner
    ) {
        InstallPlan plan = planner.plan(request(options, InstallMode.LAUNCHER_PROFILE_INSTALL));
        WorkspaceCommandResult<InstallCommandOutcome> result = commandRunner.run(
            new WorkspaceCommandContext(options.workspace(), "install-client"),
            ArtifactRetentionPolicy.KEEP_NO_LOCAL_OUTPUT,
            session -> {
                this.progress.report(12, "Downloading Minecraft files...");
                acquire(plan, session);
                LauncherClientRuntimeBuildResult build = this.prepareClientRuntime(
                    options, supportedVersions, sha1Verifier, pathValidator, session);
                this.progress.report(78, "Installing Sculk client...");
                LauncherProfileInstallResult install = this.publishClientRuntime(supportedVersions, pathValidator,
                    new LauncherProfileInstallRequest(
                        options.version(), options.experimental(), options.workspace(), build.outputJar(), options.minecraftDirectory(),
                        options.reinstall(), options.repair()
                    )
                );
                this.progress.report(94, "Finalising client installation...");
                List<InstallerEvent> events = new ArrayList<>();
                events.add(InstallerEvent.artifact(
                    RuntimeTarget.CLIENT.id(),
                    install.plan().clientJar(),
                    build.sha256()
                ));
                if (!install.atomicVersionDirectoryWrite() || !install.atomicLauncherProfilesWrite()) {
                    events.add(InstallerEvent.warning(
                        "NON_ATOMIC_MOVE",
                        "Client installation used a verified non-atomic publication fallback"
                    ));
                }
                return new InstallCommandOutcome(
                    build.describe() + System.lineSeparator() + install.describe(),
                    events
                );
            }
        );
        return commandResult(result.value().description(), result)
            .withEvents(result.value().events());
    }

    LauncherProfileInstaller launcherInstaller(
        final SupportedVersions versions, final WorkspacePathValidator validator
    ) {
        return new LauncherProfileInstaller(versions, validator);
    }

    private LauncherProfileInstallResult publishClientRuntime(
        final SupportedVersions versions, final WorkspacePathValidator validator,
        final LauncherProfileInstallRequest request
    ) {
        LauncherProfileInstaller installer = this.launcherInstaller(versions, validator);
        return request.reinstall() || request.repair()
            ? installer.installAndOrganizeProfiles(request)
            : installer.install(request);
    }

    LauncherClientRuntimeBuildResult prepareClientRuntime(
        final InstallerCommandOptions options, final SupportedVersions versions,
        final SHA1Verifier sha1, final WorkspacePathValidator validator,
        final OfficialArtifactSession session
    ) {
        this.progress.report(32, "Compiling Sculk client overlays...");
        new OverlayCompiler(validator, versions).compile(
            options.workspace(), options.version(), options.targets(), session.sessionRoot());
        LocalRuntimeBuilder builder = new LocalRuntimeBuilder(
            patchExecutor(versions, sha1, validator, session), new SHA256Hasher(), validator);
        this.progress.report(52, "Building Sculk client...");
        return builder.buildLauncherClient(options.version(), options.experimental(), options.workspace(),
            jvmVerificationClasspath(versions, sha1, validator, options, session),
            session.sessionRoot().resolve("runtime-output"));
    }

    private InstallerExecutionResult installServer(
        final InstallerCommandOptions options,
        final InstallerServerOptions serverOptions,
        final SupportedVersions supportedVersions,
        final InstallPlanner planner,
        final SHA1Verifier sha1Verifier,
        final WorkspacePathValidator pathValidator,
        final WorkspaceCommandRunner commandRunner
    ) {
        serverOptions.requireOutsideWorkspace(options.workspace());
        InstallPlan plan = planner.plan(request(options, InstallMode.SERVER_INSTALL));
        WorkspaceCommandResult<InstallCommandOutcome> result = commandRunner.run(
            new WorkspaceCommandContext(options.workspace(), "install-server"),
            ArtifactRetentionPolicy.KEEP_NO_LOCAL_OUTPUT,
            session -> {
                this.progress.report(12, "Downloading Minecraft files...");
                acquire(plan, session);
                this.progress.report(32, "Compiling Sculk server overlays...");
                new OverlayCompiler(pathValidator, supportedVersions).compile(
                    options.workspace(), options.version(), options.targets(), session.sessionRoot()
                );
                LocalRuntimeBuilder builder = new LocalRuntimeBuilder(
                    patchExecutor(supportedVersions, sha1Verifier, pathValidator, session),
                    new SHA256Hasher(),
                    pathValidator
                );
                this.progress.report(52, "Building Sculk server...");
                PrivateRuntimeBuildResult build = builder.buildPrivateRuntime(
                    options.version(),
                    RuntimeTarget.SERVER,
                    options.experimental(),
                    options.workspace(),
                    List.of(),
                    session.sessionRoot().resolve("runtime-output")
                );
                this.progress.report(78, "Installing Sculk server...");
                ServerInstallResult install = installServerDistribution(
                    options,
                    serverOptions,
                    build,
                    pathValidator,
                    supportedVersions
                );
                this.progress.report(94, "Finalising server installation...");
                List<InstallerEvent> events = new ArrayList<>();
                events.add(InstallerEvent.artifact(
                    RuntimeTarget.SERVER.id(),
                    install.runtimeJar(),
                    install.runtimeSHA256()
                ));
                if (!install.atomicPublication()) {
                    events.add(InstallerEvent.warning(
                        "NON_ATOMIC_MOVE",
                        "Server installation used a verified non-atomic publication fallback"
                    ));
                }
                return new InstallCommandOutcome(
                    build.describe() + System.lineSeparator() + install.describe(),
                    events
                );
            }
        );
        return commandResult(result.value().description(), result)
            .withEvents(result.value().events());
    }

    private InstallerExecutionResult installAll(
        final InstallerCommandOptions options,
        final InstallerServerOptions serverOptions,
        final SupportedVersions supportedVersions,
        final InstallPlanner planner,
        final SHA1Verifier sha1Verifier,
        final WorkspacePathValidator pathValidator,
        final WorkspaceCommandRunner commandRunner
    ) {
        serverOptions.requireOutsideWorkspace(options.workspace());
        List<InstallerCommandOptions> selections = localBuildVersions(options, supportedVersions).stream()
            .map(options::forVersion)
            .toList();
        if (selections.isEmpty()) {
            throw new PatcherException("No Minecraft versions are configured for installation");
        }
        List<InstallPlan> plans = selections.stream()
            .map(selection -> planner.plan(request(selection, InstallMode.ALL_INSTALL)))
            .toList();
        List<InstallerServerOptions> destinations = selections.stream().map(selection ->
            "all".equals(options.version())
                ? new InstallerServerOptions(
                    pathValidator.resolveInside(serverOptions.serverDirectory(),
                        Path.of("sculk-" + selection.version() + "-server")),
                    serverOptions.javaHome(), serverOptions.acceptMinecraftEula())
                : serverOptions
        ).toList();
        List<String> completedVersions = new ArrayList<>();
        List<InstallerEvent> committedEvents = new ArrayList<>();
        final WorkspaceCommandResult<InstallCommandOutcome> result;
        try {
            result = commandRunner.run(
                new WorkspaceCommandContext(options.workspace(), "install-all"),
                ArtifactRetentionPolicy.KEEP_NO_LOCAL_OUTPUT,
                session -> {
                    for (InstallerServerOptions destination : destinations) {
                        new io.sculk.patcher.server.ServerInstallDestinationValidator()
                            .validate(destination.serverDirectory());
                    }
                    List<String> descriptions = new ArrayList<>();
                    for (int index = 0; index < selections.size(); index++) {
                        InstallerCommandOptions selection = selections.get(index);
                        int versionIndex = index;
                        InstallerProgressReporter progress = (percent, message) -> this.progress.report(
                            2 + (90 * versionIndex + 90 * percent / 100) / selections.size(),
                            "Minecraft " + selection.version() + ": " + message
                        );
                        InstallCommandOutcome installed = this.installAllVersion(
                            selection, destinations.get(index), supportedVersions, plans.get(index),
                            sha1Verifier, pathValidator, session, progress
                        );
                        completedVersions.add(selection.version());
                        descriptions.add(installed.description());
                        committedEvents.addAll(installed.events());
                    }
                    return new InstallCommandOutcome(
                        String.join(System.lineSeparator(), descriptions), committedEvents
                    );
                }
            );
        } catch (RuntimeException failure) {
            if (completedVersions.isEmpty()) {
                throw failure;
            }
            throw new PartialInstallException(completedVersions, committedEvents, failure);
        }
        return commandResult(result.value().description(), result)
            .withEvents(result.value().events());
    }

    private InstallCommandOutcome installAllVersion(
        final InstallerCommandOptions options,
        final InstallerServerOptions serverOptions,
        final SupportedVersions supportedVersions,
        final InstallPlan plan,
        final SHA1Verifier sha1Verifier,
        final WorkspacePathValidator pathValidator,
        final OfficialArtifactSession session,
        final InstallerProgressReporter progress
    ) {
        progress.report(10, "Downloading Minecraft files...");
        acquire(plan, session);
        new io.sculk.patcher.server.ServerInstallDestinationValidator()
            .validate(serverOptions.serverDirectory());
        progress.report(28, "Compiling Sculk overlays...");
        InstallationRuntimes runtimes = this.prepareInstallationRuntimes(
            options, supportedVersions, sha1Verifier, pathValidator, session, progress
        );
        LauncherClientRuntimeBuildResult clientBuild = runtimes.client();
        PrivateRuntimeBuildResult serverBuild = runtimes.server();
        progress.report(80, "Installing Sculk client and server...");
        InstallAllPublicationCoordinator.Publication<
            LauncherProfileInstallResult,
            ServerInstallResult
        > publication = new InstallAllPublicationCoordinator().publish(
            () -> this.publishClientRuntime(supportedVersions, pathValidator,
                new LauncherProfileInstallRequest(
                    options.version(),
                    options.experimental(),
                    options.workspace(),
                    clientBuild.outputJar(),
                    options.minecraftDirectory(),
                    options.reinstall(),
                    options.repair(),
                    true
                )
            ),
            installedClient -> InstallerEvent.artifact(
                RuntimeTarget.CLIENT.id(),
                installedClient.plan().clientJar(),
                clientBuild.sha256()
            ),
            () -> installServerDistribution(
                options,
                serverOptions,
                serverBuild,
                pathValidator,
                supportedVersions
            )
        );
        LauncherProfileInstallResult clientInstall = publication.client();
        ServerInstallResult serverInstall = publication.server();
        progress.report(94, "Finalising installation...");
        List<InstallerEvent> events = new ArrayList<>();
        events.add(InstallerEvent.artifact(
            RuntimeTarget.CLIENT.id(),
            clientInstall.plan().clientJar(),
            clientBuild.sha256()
        ));
        events.add(InstallerEvent.artifact(
            RuntimeTarget.SERVER.id(),
            serverInstall.runtimeJar(),
            serverInstall.runtimeSHA256()
        ));
        if (!clientInstall.atomicVersionDirectoryWrite()
            || !clientInstall.atomicLauncherProfilesWrite()
            || !serverInstall.atomicPublication()) {
            events.add(InstallerEvent.warning(
                "NON_ATOMIC_MOVE",
                "At least one installation used a verified non-atomic publication fallback"
            ));
        }
        return new InstallCommandOutcome(
            clientBuild.describe()
                + System.lineSeparator()
                + serverBuild.describe()
                + System.lineSeparator()
                + clientInstall.describe()
                + System.lineSeparator()
                + serverInstall.describe(),
            events
        );
    }

    InstallationRuntimes prepareInstallationRuntimes(
        final InstallerCommandOptions options,
        final SupportedVersions supportedVersions,
        final SHA1Verifier sha1Verifier,
        final WorkspacePathValidator pathValidator,
        final OfficialArtifactSession session,
        final InstallerProgressReporter progress
    ) {
        new OverlayCompiler(pathValidator, supportedVersions).compile(
            options.workspace(), options.version(), options.targets(), session.sessionRoot()
        );
        LocalRuntimeBuilder builder = new LocalRuntimeBuilder(
            patchExecutor(supportedVersions, sha1Verifier, pathValidator, session),
            new SHA256Hasher(),
            pathValidator
        );
        Path privateOutput = session.sessionRoot().resolve("runtime-output");
        progress.report(46, "Building Sculk client...");
        LauncherClientRuntimeBuildResult clientBuild = builder.buildLauncherClient(
            options.version(),
            options.experimental(),
            options.workspace(),
            jvmVerificationClasspath(supportedVersions, sha1Verifier, pathValidator, options, session),
            privateOutput
        );
        progress.report(62, "Building Sculk server...");
        PrivateRuntimeBuildResult serverBuild = builder.buildPrivateRuntime(
            options.version(),
            RuntimeTarget.SERVER,
            options.experimental(),
            options.workspace(),
            List.of(),
            privateOutput
        );
        return new InstallationRuntimes(clientBuild, serverBuild);
    }

    record InstallationRuntimes(LauncherClientRuntimeBuildResult client, PrivateRuntimeBuildResult server) {
    }

    private static ServerInstallResult installServerDistribution(
        final InstallerCommandOptions options,
        final InstallerServerOptions serverOptions,
        final PrivateRuntimeBuildResult build,
        final WorkspacePathValidator pathValidator,
        final SupportedVersions supportedVersions
    ) {
        Optional<Path> javaHome = Java25RuntimeLocator.system().resolve(serverOptions.javaHome());
        return new ServerInstallTransaction(pathValidator).install(new ServerInstallRequest(
            options.version(),
            supportedVersions.requireSupported(options.version(), RuntimeTarget.SERVER, options.experimental()).sourceVersionFor(options.version()),
            options.workspace(),
            build.outputJar(),
            build.report(),
            build.sha256(),
            serverOptions.serverDirectory(),
            javaHome,
            serverOptions.acceptMinecraftEula(),
            ServerLauncherPlatform.current()
        ));
    }

    private InstallerExecutionResult verify(
        final InstallerCommandOptions options,
        final SupportedVersions supportedVersions,
        final ValidationStatusCatalog validationStatus,
        final InstallPlanner planner,
        final SHA1Verifier sha1Verifier,
        final WorkspacePathValidator pathValidator,
        final WorkspaceCommandRunner commandRunner,
        final boolean repairPlan
    ) {
        List<InstallPlan> plans = verificationPlans(options, validationStatus, planner, repairPlan ? InstallMode.REPAIR_PLAN : InstallMode.VERIFY);
        WorkspaceCommandResult<Object> result = commandRunner.run(
            new WorkspaceCommandContext(options.workspace(), repairPlan ? "repair-plan" : "verify"),
            ArtifactRetentionPolicy.KEEP_NO_LOCAL_OUTPUT,
            session -> {
                this.progress.report(18, "Downloading verification inputs...");
                plans.forEach(plan -> acquire(plan, session));
                this.progress.report(55, repairPlan
                    ? "Planning installation repairs..."
                    : "Verifying Sculk installations...");
                SculkVerifyResult verification = verifier(
                    supportedVersions, validationStatus, sha1Verifier, pathValidator, session
                ).verify(new SculkVerifyRequest(
                    Optional.ofNullable(options.version()), options.targets(), options.experimental(), options.workspace(),
                    options.minecraftDirectory(), options.strict(), options.serverDirectory()
                ));
                Object verificationResult = repairPlan
                    ? new SculkRepairPlanner().plan(verification)
                    : verification;
                this.progress.report(92, repairPlan
                    ? "Finalising repair plan..."
                    : "Finalising installation verification...");
                return verificationResult;
            }
        );
        String description = result.value() instanceof SculkRepairPlanResult repair
            ? repair.describe()
            : ((SculkVerifyResult) result.value()).describe();
        String output = commandOutput(description, result);
        if (!repairPlan && ((SculkVerifyResult) result.value()).failed()) {
            return InstallerExecutionResult.verificationFailed(output);
        }
        return InstallerExecutionResult.success(output);
    }

    private InstallerExecutionResult releaseStatus(
        final InstallerCommandOptions options,
        final SupportedVersions supportedVersions,
        final ValidationStatusCatalog validationStatus,
        final InstallPlanner planner,
        final SHA1Verifier sha1Verifier,
        final WorkspacePathValidator pathValidator,
        final WorkspaceCommandRunner commandRunner
    ) {
        RuntimeTarget target = singleTarget(options.targets());
        InstallPlan plan = planner.plan(request(options, InstallMode.RELEASE_STATUS));
        Path report = options.workspace().resolve(Path.of(
            "build", "reports", "sculk", "release-status-" + options.version() + "-" + target.id() + ".json"
        ));
        WorkspaceCommandResult<ReleaseStatusResult> result = commandRunner.run(
            new WorkspaceCommandContext(options.workspace(), "release-status", Set.of(report)),
            ArtifactRetentionPolicy.KEEP_EXPLICIT_DEBUG_EVIDENCE,
            session -> {
                this.progress.report(18, "Downloading release inputs...");
                acquire(plan, session);
                this.progress.report(55, "Evaluating release readiness...");
                ManualSmokeEvidenceCatalog evidence = new ManualSmokeEvidenceLoader().load(pathValidator.resolveInside(
                    options.workspace(), Path.of("manifests", "manual-smoke-evidence.json")
                ));
                ReleaseStatusResult statusResult = new ReleaseStatusService(
                    verifier(supportedVersions, validationStatus, sha1Verifier, pathValidator, session),
                    validationStatus,
                    evidence,
                    pathValidator,
                    Clock.systemUTC()
                ).evaluate(new ReleaseStatusRequest(
                    options.version(), target, options.experimental(), options.workspace(), options.minecraftDirectory()
                ));
                this.progress.report(92, "Finalising release report...");
                return statusResult;
            }
        );
        return commandResult(result.value().describe(), result);
    }

    private static String discoverReleases(
        final InstallerCommandOptions options,
        final HTTPResourceClient httpClient
    ) {
        try {
            MinecraftReleaseDiscovery discovery = new MinecraftReleaseDiscovery();
            StringBuilder output = new StringBuilder()
                .append("Sculk release discovery")
                .append(System.lineSeparator())
                .append("fromVersion=")
                .append(options.fromVersion())
                .append(System.lineSeparator());
            discovery.discoverFrom(new MojangManifestClient(httpClient).fetchVersionManifest(), options.fromVersion())
                .forEach(entry -> output
                    .append(entry.id())
                    .append(" type=")
                    .append(entry.type())
                    .append(" metadataSha1=")
                    .append(entry.sha1())
                    .append(System.lineSeparator()));
            return output.toString();
        } catch (java.io.IOException exception) {
            throw new PatcherException("Failed to fetch Mojang version manifest", exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new PatcherException("Interrupted while fetching Mojang version manifest", exception);
        }
    }

    private static InstallRequest request(final InstallerCommandOptions options, final InstallMode mode) {
        return new InstallRequest(options.version(), options.targets(), options.experimental(), options.workspace(), mode);
    }

    private static void acquire(final InstallPlan plan, final OfficialArtifactSession session) {
        for (InstallPlan.Step step : plan.steps()) {
            session.acquire(plan.officialSourceVersion(), step.mojangSide(), step.download());
        }
    }

    private static List<InstallPlan> verificationPlans(
        final InstallerCommandOptions options,
        final ValidationStatusCatalog status,
        final InstallPlanner planner,
        final InstallMode mode
    ) {
        List<String> versions = options.version() == null
            ? status.entries().stream()
                .filter(entry -> options.experimental() || !entry.preview())
                .map(entry -> entry.version())
                .distinct()
                .toList()
            : List.of(options.version());
        Set<RuntimeTarget> targets = options.targets().isEmpty()
            ? EnumSet.allOf(RuntimeTarget.class)
            : options.targets();
        List<InstallPlan> plans = new ArrayList<>();
        for (String version : versions) {
            plans.add(planner.plan(new InstallRequest(version, targets, options.experimental(), options.workspace(), mode)));
        }
        return List.copyOf(plans);
    }

    private static PatchDryRunExecutor patchExecutor(
        final SupportedVersions supportedVersions,
        final SHA1Verifier sha1Verifier,
        final WorkspacePathValidator pathValidator,
        final OfficialArtifactSession session
    ) {
        return new PatchDryRunExecutor(
            supportedVersions,
            new PatchSetManifestLoader(pathValidator, session.sessionRoot().resolve("overlay")),
            sha1Verifier,
            pathValidator,
            session
        );
    }

    private static SculkVerifier verifier(
        final SupportedVersions supportedVersions,
        final ValidationStatusCatalog validationStatus,
        final SHA1Verifier sha1Verifier,
        final WorkspacePathValidator pathValidator,
        final OfficialArtifactSession session
    ) {
        return new SculkVerifier(
            supportedVersions,
            validationStatus,
            new PatchSetManifestLoader(pathValidator, session.sessionRoot().resolve("overlay")),
            sha1Verifier,
            new SHA256Hasher(),
            pathValidator,
            session
        );
    }

    private static List<Path> jvmVerificationClasspath(
        final SupportedVersions supportedVersions,
        final SHA1Verifier sha1Verifier,
        final WorkspacePathValidator pathValidator,
        final InstallerCommandOptions options,
        final OfficialArtifactSession session
    ) {
        return jvmVerificationClasspath(supportedVersions, sha1Verifier, pathValidator, options, session, options.version());
    }

    private static List<Path> jvmVerificationClasspath(
        final SupportedVersions supportedVersions,
        final SHA1Verifier sha1Verifier,
        final WorkspacePathValidator pathValidator,
        final InstallerCommandOptions options,
        final OfficialArtifactSession session,
        final String version
    ) {
        if (!options.targets().contains(RuntimeTarget.CLIENT)) {
            return List.of();
        }
        String sourceVersion = supportedVersions
            .requireSupported(version, RuntimeTarget.CLIENT, options.experimental())
            .sourceVersionFor(version);
        return new MinecraftRuntimeClasspathResolver(pathValidator, sha1Verifier).resolve(
            options.minecraftDirectory(), sourceVersion, session::acquireVerificationLibrary
        );
    }

    private static RuntimeTarget singleTarget(final Set<RuntimeTarget> targets) {
        if (targets.size() != 1) {
            throw new IllegalArgumentException("release-status requires exactly one --target");
        }
        return targets.iterator().next();
    }

    private static String activityMessage(final InstallerCommand command) {
        if (command instanceof InstallerCommand.InstallClient
            || command instanceof InstallerCommand.InstallServer
            || command instanceof InstallerCommand.InstallAll) {
            return "Preparing installation...";
        }
        if (command instanceof InstallerCommand.PatchDryRun) {
            return "Preparing patch validation...";
        }
        if (command instanceof InstallerCommand.BuildLocalRuntime) {
            return "Preparing runtime build...";
        }
        if (command instanceof InstallerCommand.InspectTargets) {
            return "Preparing target inspection...";
        }
        if (command instanceof InstallerCommand.Verify) {
            return "Preparing installation verification...";
        }
        if (command instanceof InstallerCommand.RepairPlan) {
            return "Preparing repair plan...";
        }
        if (command instanceof InstallerCommand.ReleaseStatus) {
            return "Preparing release evaluation...";
        }
        if (command instanceof InstallerCommand.DiscoverReleases) {
            return "Discovering Minecraft releases...";
        }
        return "Preparing Sculk operation...";
    }

    private static String completionMessage(final InstallerCommand command) {
        if (command instanceof InstallerCommand.InstallClient
            || command instanceof InstallerCommand.InstallServer
            || command instanceof InstallerCommand.InstallAll) {
            return "Installation completed successfully.";
        }
        if (command instanceof InstallerCommand.PatchDryRun) {
            return "Patch validation completed successfully.";
        }
        if (command instanceof InstallerCommand.BuildLocalRuntime) {
            return "Runtime build completed successfully.";
        }
        if (command instanceof InstallerCommand.InspectTargets) {
            return "Target inspection completed successfully.";
        }
        if (command instanceof InstallerCommand.Verify) {
            return "Installation verification completed successfully.";
        }
        if (command instanceof InstallerCommand.RepairPlan) {
            return "Repair planning completed successfully.";
        }
        if (command instanceof InstallerCommand.ReleaseStatus) {
            return "Release evaluation completed successfully.";
        }
        if (command instanceof InstallerCommand.DiscoverReleases) {
            return "Release discovery completed successfully.";
        }
        return "Sculk operation completed successfully.";
    }

    private static InstallerExecutionResult commandResult(
        final String description,
        final WorkspaceCommandResult<?> result
    ) {
        return InstallerExecutionResult.success(commandOutput(description, result));
    }

    private static String commandOutput(
        final String description,
        final WorkspaceCommandResult<?> result
    ) {
        return description
            + System.lineSeparator()
            + "Sculk workspace cleanup report"
            + System.lineSeparator()
            + result.cleanupReport().toJson();
    }

    private record InstallCommandOutcome(
        String description,
        List<InstallerEvent> events
    ) {
        private InstallCommandOutcome {
            events = List.copyOf(events);
        }
    }
}
