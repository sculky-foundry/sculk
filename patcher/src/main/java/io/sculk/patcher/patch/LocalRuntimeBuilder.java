package io.sculk.patcher.patch;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeComponent;
import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.SculkFailurePolicy;
import io.sculk.patcher.artifact.WorkspaceArtifactPaths;
import io.sculk.patcher.assets.ServerIconInstallPlan;
import io.sculk.patcher.assets.ServerIconInstaller;
import io.sculk.patcher.io.DirectoryTreeSHA256Hasher;
import io.sculk.patcher.io.SHA256Hasher;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.validation.CanonicalSourceIdentityService;
import io.sculk.patcher.validation.RuntimeBuildEvidenceLoader;
import io.sculk.patcher.validation.SourceTreeIdentity;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public final class LocalRuntimeBuilder {
    private static final String CANONICAL_CLIENT_TARGET_ID = "client";

    private final PatchDryRunExecutor dryRunExecutor;
    private final SHA256Hasher sha256Hasher;
    private final WorkspacePathValidator pathValidator;
    private final DirectoryTreeSHA256Hasher treeHasher;
    private final LocalRuntimePublicationRecovery publicationRecovery;
    private final LocalRuntimePublicationObserver publicationObserver;
    private final LocalRuntimePublicationStore publicationStore;
    private final RuntimeAssembler runtimeAssembler;
    private final RuntimeBuildReportWriter reportWriter;

    public LocalRuntimeBuilder(
        final PatchDryRunExecutor dryRunExecutor,
        final SHA256Hasher sha256Hasher,
        final WorkspacePathValidator pathValidator
    ) {
        this(
            dryRunExecutor,
            sha256Hasher,
            pathValidator,
            LocalRuntimePublicationObserver.NONE
        );
    }

    LocalRuntimeBuilder(
        final PatchDryRunExecutor dryRunExecutor,
        final SHA256Hasher sha256Hasher,
        final WorkspacePathValidator pathValidator,
        final LocalRuntimePublicationObserver publicationObserver
    ) {
        this.dryRunExecutor = dryRunExecutor;
        this.sha256Hasher = sha256Hasher;
        this.pathValidator = pathValidator;
        this.treeHasher = new DirectoryTreeSHA256Hasher();
        this.publicationRecovery = new LocalRuntimePublicationRecovery(pathValidator);
        this.publicationObserver = publicationObserver;
        this.publicationStore = new LocalRuntimePublicationStore(pathValidator);
        this.runtimeAssembler = new RuntimeAssembler();
        this.reportWriter = new RuntimeBuildReportWriter(
            RuntimeBuildReportWriter.JVMEnvironmentIdentity.current()
        );
    }

    public LocalRuntimeBuildResult build(final PatchDryRunRequest request) {
        return this.build(request, List.of());
    }

    public LocalRuntimeBuildResult build(
        final PatchDryRunRequest request,
        final List<Path> jvmVerificationClasspath
    ) {
        List<Path> verificationClasspath = List.copyOf(jvmVerificationClasspath);
        Path runtimeRoot = this.pathValidator.resolveInside(
            request.workspace(),
            WorkspaceArtifactPaths.runtimeOutputRoot()
        );
        this.publicationRecovery.recover(runtimeRoot);
        SourceTreeIdentity sourceIdentity = new CanonicalSourceIdentityService().identify(
            request.workspace()
        );
        PatchDryRunResult dryRun = this.dryRunExecutor.plan(request);
        String transactionId = request.version() + "-" + UUID.randomUUID();
        LocalRuntimePublicationStore.PublicationPaths publicationPaths =
            this.publicationStore.paths(
                runtimeRoot,
                request.version(),
                LocalRuntimePublicationRecord.Kind.RUNTIME_SET,
                transactionId
            );
        Path publishedVersionDirectory = publicationPaths.targetDirectory();
        Path transactionRoot = publicationPaths.transactionRoot();
        Path stagedVersionDirectory = publicationPaths.stagedDirectory();
        Path previousVersionDirectory = publicationPaths.previousDirectory();
        boolean previousMoved = false;
        boolean stagedPublished = false;
        boolean originalTargetExists = Files.exists(publishedVersionDirectory);
        Instant startedAt = Instant.now();
        String stagedTreeSHA256 = "";
        List<String> publicationStages = new ArrayList<>();

        try {
            Files.createDirectories(transactionRoot);
            if (Files.isDirectory(publishedVersionDirectory)) {
                this.publicationStore.copyDirectoryTree(
                    runtimeRoot,
                    publishedVersionDirectory,
                    stagedVersionDirectory
                );
            } else {
                Files.createDirectories(stagedVersionDirectory);
            }

            List<LocalRuntimeBuildResult.SideOutput> stagedOutputs = new ArrayList<>();
            for (Map.Entry<RuntimeTarget, List<PatchDryRunResult.SidePlan>> targetPlans
                : this.plansByTarget(dryRun).entrySet()) {
                RuntimeTarget target = targetPlans.getKey();
                Path stagedOutputDirectory = this.pathValidator.resolveInside(
                    stagedVersionDirectory,
                    Path.of(target.id())
                );
                this.publicationStore.deleteDirectoryTree(
                    stagedVersionDirectory,
                    stagedOutputDirectory
                );
                Path publishedOutputDirectory = this.pathValidator.resolveInside(
                    publishedVersionDirectory,
                    Path.of(target.id())
                );
                stagedOutputs.add(this.buildTarget(
                    request,
                    target,
                    targetPlans.getValue(),
                    stagedOutputDirectory,
                    publishedOutputDirectory,
                    verificationClasspath,
                    sourceIdentity
                ));
            }
            this.validateStagedOutputs(stagedOutputs);
            stagedTreeSHA256 = this.treeHasher.sha256(stagedVersionDirectory);
            this.writePublicationMetadata(
                publicationPaths,
                transactionId,
                LocalRuntimePublicationRecord.Kind.RUNTIME_SET,
                "STAGED",
                request.version(),
                originalTargetExists,
                stagedTreeSHA256,
                startedAt,
                publicationStages
            );
            this.afterPublicationStage(
                LocalRuntimePublicationStage.STAGING_VALIDATED,
                publicationStages
            );

            this.writePublicationMetadata(
                publicationPaths,
                transactionId,
                LocalRuntimePublicationRecord.Kind.RUNTIME_SET,
                "TARGET_MOVE_PENDING",
                request.version(),
                originalTargetExists,
                stagedTreeSHA256,
                startedAt,
                publicationStages
            );
            if (Files.exists(publishedVersionDirectory)) {
                this.publicationStore.moveWithoutReplacement(
                    runtimeRoot,
                    publishedVersionDirectory,
                    previousVersionDirectory
                );
                previousMoved = true;
            }
            this.writePublicationMetadata(
                publicationPaths,
                transactionId,
                LocalRuntimePublicationRecord.Kind.RUNTIME_SET,
                "PREVIOUS_MOVED",
                request.version(),
                originalTargetExists,
                stagedTreeSHA256,
                startedAt,
                publicationStages
            );
            this.afterPublicationStage(
                LocalRuntimePublicationStage.PREVIOUS_TARGET_STAGED,
                publicationStages
            );
            this.writePublicationMetadata(
                publicationPaths,
                transactionId,
                LocalRuntimePublicationRecord.Kind.RUNTIME_SET,
                "PUBLICATION_PENDING",
                request.version(),
                originalTargetExists,
                stagedTreeSHA256,
                startedAt,
                publicationStages
            );
            this.publicationStore.moveWithoutReplacement(
                runtimeRoot,
                stagedVersionDirectory,
                publishedVersionDirectory
            );
            stagedPublished = true;
            this.writePublicationMetadata(
                publicationPaths,
                transactionId,
                LocalRuntimePublicationRecord.Kind.RUNTIME_SET,
                "PUBLISHED",
                request.version(),
                originalTargetExists,
                stagedTreeSHA256,
                startedAt,
                publicationStages
            );
            this.afterPublicationStage(
                LocalRuntimePublicationStage.TARGET_PUBLISHED,
                publicationStages
            );

            List<LocalRuntimeBuildResult.SideOutput> publishedOutputs = stagedOutputs.stream()
                .map(output -> {
                    Path publishedOutputDirectory = publishedVersionDirectory.resolve(
                        output.target().id()
                    );
                    return new LocalRuntimeBuildResult.SideOutput(
                        output.target(),
                        publishedOutputDirectory.resolve(output.outputJar().getFileName()),
                        publishedOutputDirectory.resolve(output.report().getFileName()),
                        output.sha256()
                    );
                })
                .toList();
            this.validateStagedOutputs(publishedOutputs);
            this.afterPublicationStage(
                LocalRuntimePublicationStage.PUBLICATION_VALIDATED,
                publicationStages
            );
            this.writePublicationMetadata(
                publicationPaths,
                transactionId,
                LocalRuntimePublicationRecord.Kind.RUNTIME_SET,
                "COMMIT_PENDING",
                request.version(),
                originalTargetExists,
                stagedTreeSHA256,
                startedAt,
                publicationStages
            );
            this.writePublicationReport(
                publicationPaths,
                transactionId,
                LocalRuntimePublicationRecord.Kind.RUNTIME_SET,
                "COMMITTED",
                request.version(),
                originalTargetExists,
                stagedTreeSHA256,
                startedAt,
                publicationStages,
                ""
            );
            this.afterPublicationStage(
                LocalRuntimePublicationStage.COMMIT_RECORDED,
                publicationStages
            );
            this.cleanupCommittedPublication(publicationPaths);
            return new LocalRuntimeBuildResult(request.version(), publishedOutputs);
        } catch (IOException | RuntimeException failure) {
            List<String> rollbackFailures = new ArrayList<>();
            try {
                if (!previousMoved
                    && Files.isDirectory(previousVersionDirectory)
                    && !Files.exists(publishedVersionDirectory)) {
                    previousMoved = true;
                }
                if (!stagedPublished
                    && !stagedTreeSHA256.isBlank()
                    && Files.isDirectory(publishedVersionDirectory)
                    && stagedTreeSHA256.equals(this.treeHasher.sha256(publishedVersionDirectory))) {
                    stagedPublished = true;
                }
                if (stagedPublished) {
                    this.requirePublishedTree(publishedVersionDirectory, stagedTreeSHA256);
                    this.publicationStore.deleteDirectoryTree(
                        runtimeRoot,
                        publishedVersionDirectory
                    );
                }
                if (previousMoved && Files.exists(previousVersionDirectory)) {
                    this.publicationStore.moveWithoutReplacement(
                        runtimeRoot,
                        previousVersionDirectory,
                        publishedVersionDirectory
                    );
                }
                if (!stagedTreeSHA256.isBlank()) {
                    this.writePublicationReport(
                        publicationPaths,
                        transactionId,
                        LocalRuntimePublicationRecord.Kind.RUNTIME_SET,
                        "ROLLED_BACK",
                        request.version(),
                        originalTargetExists,
                        stagedTreeSHA256,
                        startedAt,
                        publicationStages,
                        describePublicationFailure(failure, rollbackFailures)
                    );
                }
                this.publicationStore.deleteDirectoryTree(transactionRoot, transactionRoot);
            } catch (IOException | RuntimeException rollbackFailure) {
                rollbackFailures.add(rollbackFailure.toString());
                failure.addSuppressed(rollbackFailure);
                if (!stagedTreeSHA256.isBlank()) {
                    try {
                        this.writePublicationReport(
                            publicationPaths,
                            transactionId,
                            LocalRuntimePublicationRecord.Kind.RUNTIME_SET,
                            "ROLLBACK_FAILED",
                            request.version(),
                            originalTargetExists,
                            stagedTreeSHA256,
                            startedAt,
                            publicationStages,
                            describePublicationFailure(failure, rollbackFailures)
                        );
                    } catch (IOException | RuntimeException reportFailure) {
                        failure.addSuppressed(reportFailure);
                    }
                }
            }
            if (failure instanceof PatcherException patcherException) {
                throw patcherException;
            }
            throw new PatcherException(
                "Failed to build atomic Sculk runtime set for " + request.version(),
                failure
            );
        }
    }

    public LauncherClientRuntimeBuildResult buildLauncherClient(
        final String version,
        final boolean experimentalMode,
        final Path workspace
    ) {
        return this.buildLauncherClient(version, experimentalMode, workspace, List.of());
    }

    public LauncherClientRuntimeBuildResult buildLauncherClient(
        final String version,
        final boolean experimentalMode,
        final Path workspace,
        final List<Path> jvmVerificationClasspath
    ) {
        return this.buildLauncherClient(
            version,
            experimentalMode,
            workspace,
            jvmVerificationClasspath,
            WorkspaceArtifactPaths.runtimeOutputRoot()
        );
    }

    public LauncherClientRuntimeBuildResult buildLauncherClient(
        final String version,
        final boolean experimentalMode,
        final Path workspace,
        final List<Path> jvmVerificationClasspath,
        final Path runtimeOutputRoot
    ) {
        List<Path> verificationClasspath = List.copyOf(jvmVerificationClasspath);
        Path runtimeRoot = this.pathValidator.resolveInside(
            workspace,
            runtimeOutputRoot
        );
        this.publicationRecovery.recover(runtimeRoot);
        SourceTreeIdentity sourceIdentity = new CanonicalSourceIdentityService().identify(workspace);
        PatchDryRunResult dryRun = this.dryRunExecutor.plan(new PatchDryRunRequest(
            version,
            Set.of(RuntimeTarget.CLIENT),
            experimentalMode,
            workspace
        ));
        List<PatchDryRunResult.SidePlan> sidePlans = this.launcherClientPlans(dryRun);
        String transactionID = version + "-client-" + UUID.randomUUID();
        LocalRuntimePublicationStore.PublicationPaths publicationPaths =
            this.publicationStore.paths(
                runtimeRoot,
                version,
                LocalRuntimePublicationRecord.Kind.CLIENT,
                transactionID
            );
        Path outputDirectory = publicationPaths.targetDirectory();
        Path transactionRoot = publicationPaths.transactionRoot();
        Path stagedOutputDirectory = publicationPaths.stagedDirectory();
        Path previousOutputDirectory = publicationPaths.previousDirectory();
        Path outputJar = this.pathValidator.resolveInside(outputDirectory, Path.of("sculk-" + version + "-" + CANONICAL_CLIENT_TARGET_ID + ".jar"));
        Path report = this.pathValidator.resolveInside(outputDirectory, Path.of("sculk-" + version + "-" + CANONICAL_CLIENT_TARGET_ID + ".build-report.txt"));
        Path stagedJar = this.pathValidator.resolveInside(
            stagedOutputDirectory,
            Path.of(outputJar.getFileName().toString())
        );
        Path stagedReport = this.pathValidator.resolveInside(
            stagedOutputDirectory,
            Path.of(report.getFileName().toString())
        );
        Path tempJar = this.pathValidator.resolveInside(
            stagedOutputDirectory,
            Path.of(outputJar.getFileName() + ".tmp")
        );
        boolean previousMoved = false;
        boolean stagedPublished = false;
        boolean originalTargetExists = Files.exists(outputDirectory);
        Instant startedAt = Instant.now();
        String stagedTreeSHA256 = "";
        List<String> publicationStages = new ArrayList<>();

        try {
            Files.createDirectories(stagedOutputDirectory);
            Files.deleteIfExists(tempJar);
            RuntimeMetadataContractVerifier.VerificationEvidence metadataEvidence =
                this.writeRuntimeJar(
                    version,
                    sidePlans,
                    tempJar,
                    verificationClasspath
                );
            new RuntimeClassFileVersionVerifier().verify(tempJar);
            this.publicationStore.moveReplacing(
                transactionRoot,
                tempJar,
                stagedJar
            );
            String sha256 = this.sha256Hasher.sha256(stagedJar);
            Files.writeString(
                stagedReport,
                this.reportWriter.buildComposedReport(
                    version,
                    sidePlans,
                    outputJar,
                    sha256,
                    this.requireUnchangedSource(workspace, sourceIdentity),
                    metadataEvidence
                )
            );
            this.validateLauncherClientOutput(stagedJar, stagedReport, sha256);
            stagedTreeSHA256 = this.treeHasher.sha256(stagedOutputDirectory);
            this.writePublicationMetadata(
                publicationPaths,
                transactionID,
                LocalRuntimePublicationRecord.Kind.CLIENT,
                "STAGED",
                version,
                originalTargetExists,
                stagedTreeSHA256,
                startedAt,
                publicationStages
            );
            this.afterPublicationStage(
                LocalRuntimePublicationStage.STAGING_VALIDATED,
                publicationStages
            );
            this.writePublicationMetadata(
                publicationPaths,
                transactionID,
                LocalRuntimePublicationRecord.Kind.CLIENT,
                "TARGET_MOVE_PENDING",
                version,
                originalTargetExists,
                stagedTreeSHA256,
                startedAt,
                publicationStages
            );
            if (Files.exists(outputDirectory)) {
                this.publicationStore.moveWithoutReplacement(
                    runtimeRoot,
                    outputDirectory,
                    previousOutputDirectory
                );
                previousMoved = true;
            }
            this.writePublicationMetadata(
                publicationPaths,
                transactionID,
                LocalRuntimePublicationRecord.Kind.CLIENT,
                "PREVIOUS_MOVED",
                version,
                originalTargetExists,
                stagedTreeSHA256,
                startedAt,
                publicationStages
            );
            this.afterPublicationStage(
                LocalRuntimePublicationStage.PREVIOUS_TARGET_STAGED,
                publicationStages
            );
            this.writePublicationMetadata(
                publicationPaths,
                transactionID,
                LocalRuntimePublicationRecord.Kind.CLIENT,
                "PUBLICATION_PENDING",
                version,
                originalTargetExists,
                stagedTreeSHA256,
                startedAt,
                publicationStages
            );
            this.publicationStore.moveWithoutReplacement(
                runtimeRoot,
                stagedOutputDirectory,
                outputDirectory
            );
            stagedPublished = true;
            this.writePublicationMetadata(
                publicationPaths,
                transactionID,
                LocalRuntimePublicationRecord.Kind.CLIENT,
                "PUBLISHED",
                version,
                originalTargetExists,
                stagedTreeSHA256,
                startedAt,
                publicationStages
            );
            this.afterPublicationStage(
                LocalRuntimePublicationStage.TARGET_PUBLISHED,
                publicationStages
            );
            this.validateLauncherClientOutput(outputJar, report, sha256);
            this.afterPublicationStage(
                LocalRuntimePublicationStage.PUBLICATION_VALIDATED,
                publicationStages
            );
            this.writePublicationMetadata(
                publicationPaths,
                transactionID,
                LocalRuntimePublicationRecord.Kind.CLIENT,
                "COMMIT_PENDING",
                version,
                originalTargetExists,
                stagedTreeSHA256,
                startedAt,
                publicationStages
            );
            this.writePublicationReport(
                publicationPaths,
                transactionID,
                LocalRuntimePublicationRecord.Kind.CLIENT,
                "COMMITTED",
                version,
                originalTargetExists,
                stagedTreeSHA256,
                startedAt,
                publicationStages,
                ""
            );
            this.afterPublicationStage(
                LocalRuntimePublicationStage.COMMIT_RECORDED,
                publicationStages
            );
            this.cleanupCommittedPublication(publicationPaths);
            return new LauncherClientRuntimeBuildResult(
                version,
                outputJar,
                report,
                sha256,
                sidePlans.stream().map(PatchDryRunResult.SidePlan::component).toList()
            );
        } catch (IOException | RuntimeException failure) {
            List<String> rollbackFailures = new ArrayList<>();
            try {
                if (!previousMoved
                    && Files.isDirectory(previousOutputDirectory)
                    && !Files.exists(outputDirectory)) {
                    previousMoved = true;
                }
                if (!stagedPublished
                    && !stagedTreeSHA256.isBlank()
                    && Files.isDirectory(outputDirectory)
                    && stagedTreeSHA256.equals(this.treeHasher.sha256(outputDirectory))) {
                    stagedPublished = true;
                }
                if (stagedPublished) {
                    this.requirePublishedTree(outputDirectory, stagedTreeSHA256);
                    this.publicationStore.deleteDirectoryTree(runtimeRoot, outputDirectory);
                }
                if (previousMoved && Files.exists(previousOutputDirectory)) {
                    this.publicationStore.moveWithoutReplacement(
                        runtimeRoot,
                        previousOutputDirectory,
                        outputDirectory
                    );
                }
                if (!stagedTreeSHA256.isBlank()) {
                    this.writePublicationReport(
                        publicationPaths,
                        transactionID,
                        LocalRuntimePublicationRecord.Kind.CLIENT,
                        "ROLLED_BACK",
                        version,
                        originalTargetExists,
                        stagedTreeSHA256,
                        startedAt,
                        publicationStages,
                        describePublicationFailure(failure, rollbackFailures)
                    );
                }
                this.publicationStore.deleteDirectoryTree(transactionRoot, transactionRoot);
            } catch (IOException | RuntimeException rollbackFailure) {
                rollbackFailures.add(rollbackFailure.toString());
                failure.addSuppressed(rollbackFailure);
                if (!stagedTreeSHA256.isBlank()) {
                    try {
                        this.writePublicationReport(
                            publicationPaths,
                            transactionID,
                            LocalRuntimePublicationRecord.Kind.CLIENT,
                            "ROLLBACK_FAILED",
                            version,
                            originalTargetExists,
                            stagedTreeSHA256,
                            startedAt,
                            publicationStages,
                            describePublicationFailure(failure, rollbackFailures)
                        );
                    } catch (IOException | RuntimeException reportFailure) {
                        failure.addSuppressed(reportFailure);
                    }
                }
            }
            if (failure instanceof PatcherException patcherException) {
                throw patcherException;
            }
            throw new PatcherException(
                "Failed to build composed Sculk launcher client runtime jar for " + version,
                failure
            );
        }
    }

    public PrivateRuntimeBuildResult buildPrivateRuntime(
        final String version,
        final RuntimeTarget target,
        final boolean experimentalMode,
        final Path workspace,
        final List<Path> jvmVerificationClasspath,
        final Path runtimeOutputRoot
    ) {
        List<Path> verificationClasspath = List.copyOf(jvmVerificationClasspath);
        Path runtimeRoot = this.pathValidator.resolveInside(workspace, runtimeOutputRoot);
        PatchDryRunRequest request = new PatchDryRunRequest(
            version,
            Set.of(target),
            experimentalMode,
            workspace
        );
        SourceTreeIdentity sourceIdentity = new CanonicalSourceIdentityService().identify(workspace);
        PatchDryRunResult dryRun = this.dryRunExecutor.plan(request);
        List<PatchDryRunResult.SidePlan> sidePlans = this.plansByTarget(dryRun).get(target);
        if (sidePlans == null) {
            throw new PatcherException("Private runtime build has no plan for " + target.id());
        }

        Path outputDirectory = this.pathValidator.resolveInside(
            runtimeRoot,
            Path.of(version, target.id())
        );
        if (Files.exists(outputDirectory)) {
            throw new PatcherException("Private runtime output already exists: " + outputDirectory);
        }
        LocalRuntimeBuildResult.SideOutput output = this.buildTarget(
            request,
            target,
            sidePlans,
            outputDirectory,
            outputDirectory,
            verificationClasspath,
            sourceIdentity
        );
        try {
            this.validateStagedOutputs(List.of(output));
        } catch (IOException exception) {
            throw new PatcherException("Failed to validate private " + target.id() + " runtime", exception);
        }
        return new PrivateRuntimeBuildResult(
            version,
            target,
            output.outputJar(),
            output.report(),
            output.sha256(),
            sidePlans.stream().map(PatchDryRunResult.SidePlan::component).toList()
        );
    }

    private Map<RuntimeTarget, List<PatchDryRunResult.SidePlan>> plansByTarget(
        final PatchDryRunResult dryRun
    ) {
        Map<RuntimeTarget, List<PatchDryRunResult.SidePlan>> result = new LinkedHashMap<>();
        for (RuntimeTarget target : RuntimeTarget.values()) {
            List<PatchDryRunResult.SidePlan> plans = dryRun.sidePlans().stream()
                .filter(plan -> plan.target() == target)
                .toList();
            if (plans.isEmpty()) {
                continue;
            }
            List<RuntimeComponent> actual = plans.stream().map(PatchDryRunResult.SidePlan::component).toList();
            List<RuntimeComponent> required = RuntimeComponent.requiredFor(target);
            if (!actual.equals(required)) {
                throw new PatcherException(
                    "Runtime composition mismatch for " + target.id() + ": expected " + required + ", found " + actual
                );
            }
            result.put(target, plans);
        }
        return result;
    }

    private LocalRuntimeBuildResult.SideOutput buildTarget(
        final PatchDryRunRequest request,
        final RuntimeTarget target,
        final List<PatchDryRunResult.SidePlan> sidePlans,
        final Path outputDirectory,
        final Path publishedOutputDirectory,
        final List<Path> jvmVerificationClasspath,
        final SourceTreeIdentity sourceIdentity
    ) {
        Path outputJar = this.pathValidator.resolveInside(outputDirectory, Path.of("sculk-" + request.version() + "-" + target.id() + ".jar"));
        Path report = this.pathValidator.resolveInside(outputDirectory, Path.of("sculk-" + request.version() + "-" + target.id() + ".build-report.txt"));
        Path tempJar = this.pathValidator.resolveInside(outputDirectory, Path.of(outputJar.getFileName() + ".tmp"));
        Path publishedOutputJar = this.pathValidator.resolveInside(
            publishedOutputDirectory,
            Path.of(outputJar.getFileName().toString())
        );

        try {
            Files.createDirectories(outputDirectory);
            Files.deleteIfExists(tempJar);
            RuntimeMetadataContractVerifier.VerificationEvidence metadataEvidence =
                this.writeRuntimeJar(
                    request.version(),
                    sidePlans,
                    tempJar,
                    jvmVerificationClasspath
                );
            new RuntimeClassFileVersionVerifier().verify(tempJar);
            this.publicationStore.moveReplacing(
                outputDirectory,
                tempJar,
                outputJar
            );
            String sha256 = this.sha256Hasher.sha256(outputJar);
            this.requireUnchangedSource(request.workspace(), sourceIdentity);
            Optional<ServerIconInstallPlan> serverIconPlan = this.copyServerIconIfAvailable(request, target, outputDirectory, sidePlans.getFirst().officialSourceVersion());
            Optional<ServerIconInstallPlan> publishedServerIconPlan = serverIconPlan.map(plan ->
                new ServerIconInstallPlan(
                    plan.sourceIcon(),
                    publishedOutputDirectory.resolve(plan.targetIcon().getFileName()),
                    plan.iconInfo(),
                    plan.copyPlanned()
                )
            );
            Files.writeString(
                report,
                target == RuntimeTarget.CLIENT
                    ? this.reportWriter.buildComposedReport(
                        request.version(),
                        sidePlans,
                        publishedOutputJar,
                        sha256,
                        sourceIdentity,
                        metadataEvidence
                    )
                    : this.reportWriter.buildReport(
                        request,
                        sidePlans.getFirst(),
                        publishedOutputJar,
                        sha256,
                        publishedServerIconPlan,
                        sourceIdentity,
                        metadataEvidence
                    )
            );
            return new LocalRuntimeBuildResult.SideOutput(target, outputJar, report, sha256);
        } catch (IOException | RuntimeException | Error failure) {
            this.deleteTempFile(tempJar, failure);
            throw SculkFailurePolicy.propagate(
                failure,
                "Failed to build local runtime jar for "
                    + request.version()
                    + " "
                    + target.id()
            );
        }
    }

    private SourceTreeIdentity requireUnchangedSource(
        final Path workspace,
        final SourceTreeIdentity expected
    ) {
        SourceTreeIdentity actual = new CanonicalSourceIdentityService().identify(workspace);
        if (!expected.equals(actual)) {
            throw new PatcherException(
                "Sculk source identity changed while the runtime was being built"
            );
        }
        return actual;
    }

    private Optional<ServerIconInstallPlan> copyServerIconIfAvailable(
        final PatchDryRunRequest request,
        final RuntimeTarget target,
        final Path outputDirectory,
        final String sourceVersion
    ) {
        if (target != RuntimeTarget.SERVER) {
            return Optional.empty();
        }

        return new ServerIconInstaller(this.pathValidator).copyIfAvailable(request.workspace(), outputDirectory, sourceVersion);
    }

    private RuntimeMetadataContractVerifier.VerificationEvidence writeRuntimeJar(
        final String minecraftVersion,
        final List<PatchDryRunResult.SidePlan> sidePlans,
        final Path outputJar,
        final List<Path> jvmVerificationClasspath
    ) throws IOException {
        return this.runtimeAssembler.assemble(
            minecraftVersion,
            sidePlans,
            outputJar,
            jvmVerificationClasspath
        );
    }

    private List<PatchDryRunResult.SidePlan> launcherClientPlans(
        final PatchDryRunResult dryRun
    ) {
        Map<RuntimeComponent, PatchDryRunResult.SidePlan> byComponent = new LinkedHashMap<>();
        for (PatchDryRunResult.SidePlan sidePlan : dryRun.sidePlans()) {
            if (sidePlan.target() != RuntimeTarget.CLIENT) {
                throw new PatcherException(
                    "Client composition contains non-client target " + sidePlan.target().id()
                );
            }
            if (byComponent.put(sidePlan.component(), sidePlan) != null) {
                throw new PatcherException(
                    "Duplicate client component " + sidePlan.component().id()
                );
            }
        }

        PatchDryRunResult.SidePlan frontend =
            byComponent.get(RuntimeComponent.CLIENT_FRONTEND);
        PatchDryRunResult.SidePlan integratedServer =
            byComponent.get(RuntimeComponent.INTEGRATED_LOGICAL_SERVER);
        if (frontend == null || integratedServer == null || byComponent.size() != 2) {
            throw new PatcherException(
                "Client build requires exactly the client-frontend and integrated-logical-server components"
            );
        }

        return List.of(frontend, integratedServer);
    }

    private void validateStagedOutputs(
        final List<LocalRuntimeBuildResult.SideOutput> outputs
    ) throws IOException {
        for (LocalRuntimeBuildResult.SideOutput output : outputs) {
            if (!Files.isRegularFile(output.outputJar()) || Files.size(output.outputJar()) <= 0L) {
                throw new PatcherException(
                    "Missing staged Sculk runtime jar for " + output.target().id()
                );
            }
            String actualSHA256 = this.sha256Hasher.sha256(output.outputJar());
            if (!actualSHA256.equals(output.sha256())) {
                throw new PatcherException(
                    "Staged Sculk runtime SHA-256 mismatch for " + output.target().id()
                );
            }
            if (!Files.isRegularFile(output.report())) {
                throw new PatcherException(
                    "Missing staged Sculk runtime report for " + output.target().id()
                );
            }
            var evidence = new RuntimeBuildEvidenceLoader().load(output.report());
            if (evidence.identity().target() != output.target()
                || !evidence.identity().runtimeSHA256().equals(output.sha256())) {
                throw new PatcherException(
                    "Staged Sculk runtime report failed validation for " + output.target().id()
                );
            }
        }
    }

    private void validateLauncherClientOutput(
        final Path outputJar,
        final Path report,
        final String expectedSHA256
    ) throws IOException {
        if (!Files.isRegularFile(outputJar)
            || Files.size(outputJar) <= 0L
            || !expectedSHA256.equals(this.sha256Hasher.sha256(outputJar))) {
            throw new PatcherException("Composed Sculk launcher client jar failed validation");
        }
        if (!Files.isRegularFile(report)) {
            throw new PatcherException("Composed Sculk launcher client report is missing");
        }
        var evidence = new RuntimeBuildEvidenceLoader().load(report);
        if (evidence.identity().target() != RuntimeTarget.CLIENT
            || !evidence.identity().runtimeSHA256().equals(expectedSHA256)) {
            throw new PatcherException("Composed Sculk launcher client report failed validation");
        }
    }

    private void cleanupCommittedPublication(
        final LocalRuntimePublicationStore.PublicationPaths paths
    ) {
        try {
            this.publicationStore.deleteDirectoryTree(
                paths.transactionRoot(),
                paths.transactionRoot()
            );
        } catch (IOException | RuntimeException ignored) {
            // A durable COMMITTED report lets the next invocation finish this cleanup safely.
        }
    }

    private void writePublicationMetadata(
        final LocalRuntimePublicationStore.PublicationPaths paths,
        final String transactionID,
        final LocalRuntimePublicationRecord.Kind kind,
        final String status,
        final String version,
        final boolean originalTargetExists,
        final String stagedTreeSHA256,
        final Instant startedAt,
        final List<String> stages
    ) throws IOException {
        this.publicationStore.writeMetadata(
            paths,
            this.publicationRecord(
                transactionID,
                kind,
                status,
                version,
                originalTargetExists,
                stagedTreeSHA256,
                startedAt,
                null,
                stages,
                ""
            )
        );
    }

    private void writePublicationReport(
        final LocalRuntimePublicationStore.PublicationPaths paths,
        final String transactionID,
        final LocalRuntimePublicationRecord.Kind kind,
        final String status,
        final String version,
        final boolean originalTargetExists,
        final String stagedTreeSHA256,
        final Instant startedAt,
        final List<String> stages,
        final String failure
    ) throws IOException {
        this.publicationStore.writeReport(
            paths,
            this.publicationRecord(
                transactionID,
                kind,
                status,
                version,
                originalTargetExists,
                stagedTreeSHA256,
                startedAt,
                Instant.now(),
                stages,
                failure
            )
        );
    }

    private LocalRuntimePublicationRecord publicationRecord(
        final String transactionID,
        final LocalRuntimePublicationRecord.Kind kind,
        final String status,
        final String version,
        final boolean originalTargetExists,
        final String stagedTreeSHA256,
        final Instant startedAt,
        final Instant completedAt,
        final List<String> stages,
        final String failure
    ) {
        return new LocalRuntimePublicationRecord(
            transactionID,
            kind,
            status,
            version,
            kind.targetRelativePath(version),
            originalTargetExists,
            Optional.ofNullable(stagedTreeSHA256).filter(value -> !value.isBlank()),
            startedAt,
            Optional.ofNullable(completedAt),
            List.copyOf(stages),
            Optional.ofNullable(failure).filter(value -> !value.isBlank())
        );
    }

    private void afterPublicationStage(
        final LocalRuntimePublicationStage stage,
        final List<String> stages
    ) throws IOException {
        this.publicationObserver.after(stage);
        stages.add(stage.name());
    }

    private void requirePublishedTree(final Path target, final String expectedSHA256) {
        if (expectedSHA256.isBlank()
            || !Files.isDirectory(target)
            || !expectedSHA256.equals(this.treeHasher.sha256(target))) {
            throw new PatcherException(
                "Refusing to remove an unrecognised generated runtime during rollback"
            );
        }
    }

    private static String describePublicationFailure(
        final Throwable failure,
        final List<String> rollbackFailures
    ) {
        StringBuilder description = new StringBuilder()
            .append(failure.getClass().getName())
            .append(": ")
            .append(String.valueOf(failure.getMessage()));
        for (String rollbackFailure : rollbackFailures) {
            description.append("; ").append(rollbackFailure);
        }
        return description.toString();
    }

    private void deleteTempFile(final Path tempJar, final Throwable primaryFailure) {
        try {
            Files.deleteIfExists(tempJar);
        } catch (Throwable cleanupFailure) {
            SculkFailurePolicy.attach(primaryFailure, cleanupFailure);
        }
    }

}
