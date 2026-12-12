package io.sculk.patcher.launcher;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.io.DirectoryTreeSHA256Hasher;
import io.sculk.patcher.io.SHA256Hasher;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.json.JSONParser;
import io.sculk.patcher.manifest.SupportedVersion;
import io.sculk.patcher.manifest.SupportedVersions;
import io.sculk.patcher.release.MinecraftVersionID;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public final class LauncherProfileInstaller {
    private final SupportedVersions supportedVersions;
    private final WorkspacePathValidator pathValidator;
    private final LauncherProcessGuard processGuard;
    private final LauncherInstallTransactionObserver transactionObserver;
    private final LauncherInstallTransactionRecovery transactionRecovery;
    private final SHA256Hasher fileHasher;
    private final DirectoryTreeSHA256Hasher treeHasher;
    private final LauncherProfileService profileService;
    private final LauncherTransactionStore transactionStore;

    public LauncherProfileInstaller(
        final SupportedVersions supportedVersions,
        final WorkspacePathValidator pathValidator
    ) {
        this(
            supportedVersions,
            pathValidator,
            new MinecraftLauncherProcessGuard(),
            LauncherInstallTransactionObserver.NONE
        );
    }

    LauncherProfileInstaller(
        final SupportedVersions supportedVersions,
        final WorkspacePathValidator pathValidator,
        final LauncherProcessGuard processGuard,
        final LauncherInstallTransactionObserver transactionObserver
    ) {
        this.supportedVersions = supportedVersions;
        this.pathValidator = pathValidator;
        this.processGuard = processGuard;
        this.transactionObserver = transactionObserver;
        this.transactionRecovery = new LauncherInstallTransactionRecovery(pathValidator);
        this.fileHasher = new SHA256Hasher();
        this.treeHasher = new DirectoryTreeSHA256Hasher();
        this.profileService = new LauncherProfileService();
        this.transactionStore = new LauncherTransactionStore(pathValidator);
    }

    public LauncherProfileInstallResult install(final LauncherProfileInstallRequest request) {
        return this.install(request, false);
    }

    public LauncherProfileInstallResult installAndOrganizeProfiles(final LauncherProfileInstallRequest request) {
        if (!request.reinstall() && !request.repair()) {
            throw new PatcherException("Launcher organisation requires an explicit reinstall or repair");
        }
        return this.install(request, true);
    }

    private LauncherProfileInstallResult install(final LauncherProfileInstallRequest request, final boolean organize) {
        try (ClientInstallLock ignored = ClientInstallLock.acquire(request.minecraftDirectory())) {
            return this.installLocked(request, organize);
        }
    }

    private LauncherProfileInstallResult installLocked(final LauncherProfileInstallRequest request, final boolean organize) {
        SupportedVersion supported = this.supportedVersions.requireSupported(
            request.version(),
            RuntimeTarget.CLIENT,
            request.experimentalMode()
        );
        String sourceVersion = supported.sourceVersionFor(request.version());
        if (request.reinstall() && request.repair()) {
            throw new PatcherException("Choose only one of --reinstall or --repair");
        }

        Path sourceClientJar = this.pathValidator.resolveInside(
            request.workspace(),
            request.sourceClientJar()
        );

        this.processGuard.requireLauncherClosed();
        this.transactionRecovery.recover(request.minecraftDirectory());
        if (!Files.isRegularFile(sourceClientJar)) {
            throw new PatcherException(
                "Client installation requires a generated Sculk client runtime jar: "
                    + sourceClientJar
            );
        }
        String sourceClientJarSHA256 = this.fileHasher.sha256(sourceClientJar);

        LauncherProfilePlan plan = new LauncherProfilePlanner(
            this.pathValidator,
            request.workspace()
        ).plan(
            request.minecraftDirectory(),
            request.version(),
            sourceVersion,
            request.reinstall()
        );
        ClientManagedInstallationClassifier.Result ownership =
            new ClientManagedInstallationClassifier(this.pathValidator, this.fileHasher).classify(
                request.minecraftDirectory(),
                request.version(),
                sourceVersion,
                Optional.of(sourceClientJarSHA256)
            );
        if (ownership.status() == ClientManagedInstallationClassifier.Status.USER_OWNED
            || ownership.status() == ClientManagedInstallationClassifier.Status.AMBIGUOUS) {
            throw new PatcherException(
                "Refusing to modify a client destination without strong Sculk ownership: "
                    + ownership.detail()
            );
        }
        if (ownership.status() == ClientManagedInstallationClassifier.Status.STRONGLY_MANAGED
            && request.allowExactExisting()
            && !request.reinstall()
            && !request.repair()) {
            return this.alreadyComplete(
                request,
                plan,
                sourceClientJar,
                sourceVersion,
                sourceClientJarSHA256
            );
        }
        if (ownership.status() != ClientManagedInstallationClassifier.Status.MISSING
            && !request.reinstall()
            && !request.repair()) {
            throw new PatcherException(
                "Existing Sculk client install detected for "
                    + request.version()
                    + "; use --repair or --reinstall to modify it."
            );
        }

        LauncherProfileService.ProfileSnapshot sourceProfile = this.profileService.readSnapshot(
            plan.launcherProfilesJson()
        );
        String transactionId = transactionId();
        Instant startedAt = Instant.now();
        LauncherTransactionStore.TransactionPaths paths =
            this.transactionStore.transactionPaths(plan, transactionId);
        Optional<LauncherResourcePackTransaction> resourcePackTransaction = Optional.empty();
        PublicationState publication = new PublicationState();
        Path backupPath = this.transactionStore.backupPath(
            plan.launcherProfilesJson(),
            sourceProfile.sha256()
        );
        TransactionContext context = new TransactionContext(
            transactionId,
            request.version(),
            sourceVersion,
            SculkLauncherVersionIDs.versionId(request.version(), sourceVersion),
            sourceProfile,
            sourceClientJarSHA256,
            Files.isDirectory(plan.versionDirectory()),
            startedAt
        );

        try {
            this.transactionStore.prepareDirectories(plan, paths);
            resourcePackTransaction = LauncherResourcePackTransaction.prepare(
                this.pathValidator,
                plan.minecraftDirectory(),
                sourceClientJar,
                paths.activeRoot(),
                true
            );
            this.transactionStore.writeMetadata(
                paths,
                this.transactionRecord(context, publication, "PREPARING", null, "")
            );
            if (sourceProfile.exists()) {
                Files.write(paths.sourceProfiles(), sourceProfile.bytes());
                if (Files.size(paths.sourceProfiles()) != sourceProfile.size()
                    || !sourceProfile.sha256().equals(this.fileHasher.sha256(paths.sourceProfiles()))) {
                    throw new PatcherException("Launcher profile transaction snapshot failed validation");
                }
            }
            this.afterStage(LauncherInstallTransactionStage.LAUNCHER_CLOSED_VERIFIED, publication);
            this.afterStage(LauncherInstallTransactionStage.SOURCE_PROFILE_READ, publication);

            String versionJson = this.profileService.versionJson(
                request.version(),
                sourceVersion,
                context.sourceClientJarSHA256(),
                transactionId
            );
            LauncherProfileService.ProfileDocument updatedProfiles = this.profileService.updatedProfiles(
                sourceProfile,
                plan,
                sourceVersion,
                transactionId,
                this.profileKeyForPublication(request, sourceVersion, ownership)
            );
            if (organize) {
                List<String> verifiedProfiles = this.supportedVersions.versions().stream()
                    .filter(version -> version.targets().contains(RuntimeTarget.CLIENT))
                    .sorted(Comparator.comparing((SupportedVersion version) -> MinecraftVersionID.parse(version.id())).reversed())
                    .filter(version -> version.id().equals(request.version())
                        || new ClientManagedInstallationClassifier(this.pathValidator, this.fileHasher).classify(
                            request.minecraftDirectory(), version.id(), version.sourceVersionFor(version.id()), Optional.empty()
                        ).status() == ClientManagedInstallationClassifier.Status.STRONGLY_MANAGED)
                    .map(version -> SculkLauncherVersionIDs.versionId(version.id(), version.sourceVersionFor(version.id())))
                    .toList();
                updatedProfiles = this.profileService.orderedProfiles(updatedProfiles, verifiedProfiles, startedAt);
            }
            publication.updatedProfileSHA256 = updatedProfiles.sha256();

            Files.copy(
                sourceClientJar,
                paths.stagedJar(),
                StandardCopyOption.REPLACE_EXISTING
            );
            Files.writeString(paths.stagedVersionJson(), versionJson, StandardCharsets.UTF_8);
            Files.writeString(
                paths.stagedProfiles(),
                updatedProfiles.json(),
                StandardCharsets.UTF_8
            );
            Files.createDirectories(paths.stagedVersionDirectory());
            Files.copy(
                paths.stagedJar(),
                paths.stagedVersionDirectory().resolve(plan.clientJar().getFileName()),
                StandardCopyOption.REPLACE_EXISTING
            );
            Files.copy(
                paths.stagedVersionJson(),
                paths.stagedVersionDirectory().resolve(plan.versionJson().getFileName()),
                StandardCopyOption.REPLACE_EXISTING
            );
            this.afterStage(LauncherInstallTransactionStage.STAGING_CREATED, publication);

            this.validateStagedTransaction(
                plan,
                paths,
                sourceClientJar,
                sourceVersion,
                context.sourceClientJarSHA256(),
                transactionId
            );
            publication.stagedVersionTreeSHA256 = this.treeHasher.sha256(
                paths.stagedVersionDirectory()
            );
            this.transactionStore.writeMetadata(
                paths,
                this.transactionRecord(context, publication, "STAGED", null, "")
            );
            this.afterStage(LauncherInstallTransactionStage.STAGING_VALIDATED, publication);

            this.processGuard.requireLauncherClosed();
            this.profileService.requireUnchanged(plan.launcherProfilesJson(), sourceProfile);
            resourcePackTransaction.ifPresent(LauncherResourcePackTransaction::requireUnchanged);
            this.afterStage(LauncherInstallTransactionStage.SOURCE_PROFILE_RECHECKED, publication);

            publication.backupCreated = this.backupLauncherProfiles(
                plan.launcherProfilesJson(),
                backupPath,
                sourceProfile
            );
            this.transactionStore.writeMetadata(
                paths,
                this.transactionRecord(context, publication, "BACKUP_CREATED", null, "")
            );
            this.afterStage(LauncherInstallTransactionStage.BACKUP_CREATED, publication);

            this.transactionStore.writeMetadata(
                paths,
                this.transactionRecord(
                    context,
                    publication,
                    "PREVIOUS_VERSION_MOVE_PENDING",
                    null,
                    ""
                )
            );
            if (Files.exists(plan.versionDirectory())) {
                publication.previousVersionMoveAtomic = this.transactionStore.moveWithFallback(
                    plan.minecraftDirectory(),
                    plan.versionDirectory(),
                    paths.previousVersionDirectory(),
                    false
                );
                publication.previousVersionMoved = true;
            }
            this.transactionStore.writeMetadata(
                paths,
                this.transactionRecord(context, publication, "PREVIOUS_VERSION_MOVED", null, "")
            );
            this.afterStage(LauncherInstallTransactionStage.PREVIOUS_VERSION_STAGED, publication);

            this.transactionStore.writeMetadata(
                paths,
                this.transactionRecord(
                    context,
                    publication,
                    "VERSION_PUBLICATION_PENDING",
                    null,
                    ""
                )
            );
            publication.versionPublicationAttempted = true;
            publication.versionMoveAtomic = this.transactionStore.moveWithFallback(
                plan.minecraftDirectory(),
                paths.stagedVersionDirectory(),
                plan.versionDirectory(),
                false
            );
            publication.versionPublished = true;
            this.transactionStore.writeMetadata(
                paths,
                this.transactionRecord(context, publication, "VERSION_PUBLISHED", null, "")
            );
            this.afterStage(LauncherInstallTransactionStage.VERSION_PUBLISHED, publication);

            this.transactionStore.writeMetadata(
                paths,
                this.transactionRecord(
                    context,
                    publication,
                    "PROFILE_PUBLICATION_PENDING",
                    null,
                    ""
                )
            );
            publication.profilePublicationAttempted = true;
            publication.profileMoveAtomic = this.transactionStore.moveWithFallback(
                plan.minecraftDirectory(),
                paths.stagedProfiles(),
                plan.launcherProfilesJson(),
                true
            );
            publication.profilePublished = true;
            this.transactionStore.writeMetadata(
                paths,
                this.transactionRecord(context, publication, "PROFILE_PUBLISHED", null, "")
            );
            this.afterStage(LauncherInstallTransactionStage.PROFILE_PUBLISHED, publication);

            resourcePackTransaction.ifPresent(transaction -> {
                try {
                    transaction.publish();
                } catch (IOException exception) {
                    throw new PatcherException("Failed to publish the Sculk resource pack", exception);
                }
            });
            this.transactionStore.writeMetadata(
                paths,
                this.transactionRecord(
                    context,
                    publication,
                    "RESOURCE_PACK_PUBLISHED",
                    null,
                    ""
                )
            );
            this.afterStage(LauncherInstallTransactionStage.RESOURCE_PACK_PUBLISHED, publication);

            this.validatePublishedTransaction(
                plan,
                sourceClientJar,
                sourceVersion,
                context.sourceClientJarSHA256(),
                transactionId
            );
            resourcePackTransaction.ifPresent(LauncherResourcePackTransaction::validatePublished);
            this.afterStage(LauncherInstallTransactionStage.PUBLICATION_VALIDATED, publication);

            this.transactionStore.writeMetadata(
                paths,
                this.transactionRecord(context, publication, "COMMIT_PENDING", null, "")
            );
            this.transactionStore.writeReport(
                paths,
                this.transactionRecord(
                    context,
                    publication,
                    "COMMITTED",
                    Instant.now(),
                    ""
                )
            );
            this.afterStage(LauncherInstallTransactionStage.COMMIT_RECORDED, publication);
            publication.committed = true;
            this.cleanupCommittedTransaction(paths);

            LauncherProfilePlan resultPlan = this.resultPlan(plan, request);
            return new LauncherProfileInstallResult(
                resultPlan,
                sourceClientJar,
                backupPath,
                publication.backupCreated,
                publication.versionMoveAtomic,
                publication.profileMoveAtomic,
                paths.report(),
                transactionId
            );
        } catch (IOException | RuntimeException failure) {
            this.detectPartialPublication(plan, paths, publication);
            List<String> resourceRollbackFailures = new ArrayList<>();
            try {
                resourcePackTransaction.ifPresent(LauncherResourcePackTransaction::rollback);
            } catch (RuntimeException rollbackFailure) {
                failure.addSuppressed(rollbackFailure);
                resourceRollbackFailures.add("Resource-pack rollback failed: " + rollbackFailure.getMessage());
            }
            List<String> rollbackFailures = this.rollback(
                plan,
                paths,
                sourceProfile,
                publication
            );
            rollbackFailures.addAll(resourceRollbackFailures);
            String status = rollbackFailures.isEmpty() ? "ROLLED_BACK" : "ROLLBACK_FAILED";
            try {
                this.transactionStore.writeReport(
                    paths,
                    this.transactionRecord(
                        context,
                        publication,
                        status,
                        Instant.now(),
                        describeFailure(failure, rollbackFailures)
                    )
                );
                if (rollbackFailures.isEmpty()) {
                    this.transactionStore.deleteOwnedTree(
                        paths.activeRoot(),
                        paths.activeRoot()
                    );
                }
            } catch (IOException | RuntimeException reportFailure) {
                failure.addSuppressed(reportFailure);
            }
            for (String rollbackFailure : rollbackFailures) {
                failure.addSuppressed(new IOException(rollbackFailure));
            }
            throw new PatcherException(
                "Failed to install Sculk client profile transaction " + transactionId,
                failure
            );
        }
    }

    private LauncherProfileInstallResult alreadyComplete(
        final LauncherProfileInstallRequest request,
        final LauncherProfilePlan plan,
        final Path sourceClientJar,
        final String sourceVersion,
        final String sourceClientJarSHA256
    ) {
        LauncherProfileService.ProfileSnapshot sourceProfile = this.profileService.readSnapshot(
            plan.launcherProfilesJson()
        );
        String transactionId = transactionId();
        Instant startedAt = Instant.now();
        LauncherTransactionStore.TransactionPaths paths =
            this.transactionStore.transactionPaths(plan, transactionId);
        PublicationState publication = new PublicationState();
        publication.stagedVersionTreeSHA256 = this.treeHasher.sha256(plan.versionDirectory());
        publication.updatedProfileSHA256 = sourceProfile.sha256();
        publication.committed = true;
        publication.completedStages.add("EXACT_EXISTING_VERIFIED");
        TransactionContext context = new TransactionContext(
            transactionId,
            request.version(),
            sourceVersion,
            SculkLauncherVersionIDs.versionId(request.version(), sourceVersion),
            sourceProfile,
            sourceClientJarSHA256,
            true,
            startedAt
        );
        try {
            this.transactionStore.writeReport(
                paths,
                this.transactionRecord(
                    context,
                    publication,
                    "ALREADY_COMPLETE",
                    Instant.now(),
                    ""
                )
            );
        } catch (IOException exception) {
            throw new PatcherException("Failed to record exact existing client installation", exception);
        }
        Path backupPath = this.transactionStore.backupPath(
            plan.launcherProfilesJson(),
            sourceProfile.sha256()
        );
        return new LauncherProfileInstallResult(
            plan,
            sourceClientJar,
            backupPath,
            false,
            true,
            true,
            paths.report(),
            transactionId
        );
    }

    private LauncherProfilePlan resultPlan(
        final LauncherProfilePlan plan,
        final LauncherProfileInstallRequest request
    ) {
        LauncherProfilePlan.Decision decision;
        if (request.reinstall()) {
            decision = LauncherProfilePlan.Decision.REINSTALL;
        } else if (request.repair()) {
            decision = LauncherProfilePlan.Decision.REPAIR;
        } else {
            decision = plan.decision();
        }
        return new LauncherProfilePlan(
            plan.version(),
            plan.minecraftDirectory(),
            plan.versionDirectory(),
            plan.clientJar(),
            plan.versionJson(),
            plan.launcherProfilesJson(),
            plan.plannedProfileIcon(),
            plan.profileName(),
            plan.existingProfile(),
            plan.existingVersionDirectory(),
            decision
        );
    }

    private void validateStagedTransaction(
        final LauncherProfilePlan plan,
        final LauncherTransactionStore.TransactionPaths paths,
        final Path sourceClientJar,
        final String sourceVersion,
        final String clientJarSHA256,
        final String publicationID
    ) throws IOException {
        if (!Files.isRegularFile(paths.stagedJar())
            || Files.size(paths.stagedJar()) <= 0L
            || Files.mismatch(sourceClientJar, paths.stagedJar()) != -1L) {
            throw new PatcherException("Staged Sculk launcher client jar failed validation");
        }
        this.profileService.validateVersionJson(
            paths.stagedVersionJson(),
            plan,
            sourceVersion,
            clientJarSHA256,
            publicationID
        );
        this.profileService.validateUpdatedProfiles(
            paths.stagedProfiles(),
            plan,
            sourceVersion,
            publicationID
        );
        validateJson(Files.readString(paths.metadata()), "launcher transaction metadata");
        Path stagedClientJar = paths.stagedVersionDirectory().resolve(plan.clientJar().getFileName());
        Path stagedVersionJson = paths.stagedVersionDirectory().resolve(plan.versionJson().getFileName());
        if (!Files.isRegularFile(stagedClientJar)
            || Files.mismatch(sourceClientJar, stagedClientJar) != -1L
            || !Files.isRegularFile(stagedVersionJson)) {
            throw new PatcherException("Staged Sculk version directory failed validation");
        }
        this.profileService.validateVersionJson(
            stagedVersionJson,
            plan,
            sourceVersion,
            clientJarSHA256,
            publicationID
        );
    }

    private void validatePublishedTransaction(
        final LauncherProfilePlan plan,
        final Path sourceClientJar,
        final String sourceVersion,
        final String clientJarSHA256,
        final String publicationID
    ) throws IOException {
        if (!Files.isDirectory(plan.versionDirectory())
            || !Files.isRegularFile(plan.clientJar())
            || Files.mismatch(sourceClientJar, plan.clientJar()) != -1L) {
            throw new PatcherException("Published Sculk version jar failed validation");
        }
        this.profileService.validateVersionJson(
            plan.versionJson(),
            plan,
            sourceVersion,
            clientJarSHA256,
            publicationID
        );
        this.profileService.validateUpdatedProfiles(
            plan.launcherProfilesJson(),
            plan,
            sourceVersion,
            publicationID
        );
    }

    private boolean backupLauncherProfiles(
        final Path launcherProfiles,
        final Path backupPath,
        final LauncherProfileService.ProfileSnapshot sourceProfile
    ) throws IOException {
        if (!sourceProfile.exists()) {
            return false;
        }
        if (Files.exists(backupPath)) {
            if (!Files.isRegularFile(backupPath)
                || !sourceProfile.sha256().equals(
                    this.profileService.contentSHA256(Files.readAllBytes(backupPath))
                )) {
                throw new PatcherException(
                    "Existing content-addressed launcher profile backup is invalid: " + backupPath
                );
            }
            return true;
        }

        Path temporaryBackup = this.transactionStore.temporarySibling(
            backupPath,
            UUID.randomUUID().toString()
        );
        Files.copy(
            launcherProfiles,
            temporaryBackup,
            StandardCopyOption.COPY_ATTRIBUTES
        );
        if (!sourceProfile.sha256().equals(
            this.profileService.contentSHA256(Files.readAllBytes(temporaryBackup))
        )) {
            throw new PatcherException("Launcher profile backup hash validation failed");
        }
        this.transactionStore.moveWithFallback(
            launcherProfiles.getParent(),
            temporaryBackup,
            backupPath,
            false
        );
        return true;
    }

    private void detectPartialPublication(
        final LauncherProfilePlan plan,
        final LauncherTransactionStore.TransactionPaths paths,
        final PublicationState publication
    ) {
        try {
            if (!publication.previousVersionMoved
                && Files.isDirectory(paths.previousVersionDirectory())
                && !Files.exists(plan.versionDirectory())) {
                publication.previousVersionMoved = true;
            }
            if (publication.versionPublicationAttempted
                && !publication.versionPublished
                && !publication.stagedVersionTreeSHA256.isBlank()
                && Files.isDirectory(plan.versionDirectory())
                && publication.stagedVersionTreeSHA256.equals(
                    this.treeHasher.sha256(plan.versionDirectory())
                )) {
                publication.versionPublished = true;
            }
            if (publication.profilePublicationAttempted
                && !publication.profilePublished
                && Files.isRegularFile(plan.launcherProfilesJson())
                && publication.updatedProfileSHA256.equals(
                    this.profileService.contentSHA256(
                        Files.readAllBytes(plan.launcherProfilesJson())
                    )
                )) {
                publication.profilePublished = true;
            }
        } catch (IOException detectionFailure) {
            publication.detectionFailure = detectionFailure;
        }
    }

    private List<String> rollback(
        final LauncherProfilePlan plan,
        final LauncherTransactionStore.TransactionPaths paths,
        final LauncherProfileService.ProfileSnapshot sourceProfile,
        final PublicationState publication
    ) {
        List<String> failures = new ArrayList<>();
        if (publication.detectionFailure != null) {
            failures.add("partial publication detection failed: " + publication.detectionFailure);
        }
        if (publication.committed) {
            failures.add("transaction was already committed and cannot be rolled back");
            return failures;
        }

        if (publication.profilePublished) {
            try {
                if (sourceProfile.exists()) {
                    Path restore = this.transactionStore.temporarySibling(
                        plan.launcherProfilesJson(),
                        "rollback-" + UUID.randomUUID()
                    );
                    Files.write(restore, sourceProfile.bytes());
                    this.transactionStore.moveWithFallback(
                        plan.minecraftDirectory(),
                        restore,
                        plan.launcherProfilesJson(),
                        true
                    );
                } else {
                    Files.deleteIfExists(plan.launcherProfilesJson());
                }
            } catch (IOException | RuntimeException exception) {
                failures.add("launcher profile rollback failed: " + exception);
            }
        }

        if (publication.versionPublished) {
            try {
                if (publication.stagedVersionTreeSHA256.isBlank()
                    || !Files.isDirectory(plan.versionDirectory())
                    || !publication.stagedVersionTreeSHA256.equals(
                        this.treeHasher.sha256(plan.versionDirectory())
                    )) {
                    throw new PatcherException(
                        "Refusing to remove a version not published by this client transaction"
                    );
                }
                this.transactionStore.deleteOwnedTree(
                    plan.minecraftDirectory(),
                    plan.versionDirectory()
                );
            } catch (IOException | RuntimeException exception) {
                failures.add("published version rollback failed: " + exception);
            }
        }

        if (publication.previousVersionMoved && Files.exists(paths.previousVersionDirectory())) {
            try {
                if (Files.exists(plan.versionDirectory())) {
                    throw new PatcherException(
                        "Cannot restore previous Sculk version because target still exists"
                    );
                }
                this.transactionStore.moveWithFallback(
                    plan.minecraftDirectory(),
                    paths.previousVersionDirectory(),
                    plan.versionDirectory(),
                    false
                );
            } catch (IOException | RuntimeException exception) {
                failures.add("previous version restore failed: " + exception);
            }
        }
        return failures;
    }

    private Optional<String> profileKeyForPublication(
        final LauncherProfileInstallRequest request,
        final String sourceVersion,
        final ClientManagedInstallationClassifier.Result ownership
    ) throws IOException {
        if (ownership.managedProfileKey().isPresent()
            || !request.reinstall()
            || SculkLauncherVersionIDs.previewSource(sourceVersion)) {
            return ownership.managedProfileKey();
        }
        String previewID = SculkLauncherVersionIDs.versionId(request.version()) + "-preview";
        Path previewJson = this.pathValidator.resolveInside(request.minecraftDirectory(),
            Path.of("versions", previewID, previewID + ".json"));
        if (!Files.isRegularFile(previewJson, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return Optional.empty();
        }
        String previewSource = JSONParser.parse(Files.readString(previewJson)).asObject()
            .requiredString("inheritsFrom");
        if (!SculkLauncherVersionIDs.previewSource(previewSource)
            || !request.version().equals(SculkLauncherVersionIDs.displayVersion(previewSource))) {
            return Optional.empty();
        }
        var preview = new ClientManagedInstallationClassifier(this.pathValidator, this.fileHasher)
            .classify(request.minecraftDirectory(), request.version(), previewSource, Optional.empty());
        if (preview.status() != ClientManagedInstallationClassifier.Status.STRONGLY_MANAGED
            && preview.status() != ClientManagedInstallationClassifier.Status.STALE_MANAGED) {
            return Optional.empty();
        }
        // Retire only the verified profile; removing the old runtime requires an explicit uninstall.
        return preview.managedProfileKey().filter(previewID::equals);
    }

    private void cleanupCommittedTransaction(
        final LauncherTransactionStore.TransactionPaths paths
    ) {
        try {
            this.transactionStore.deleteOwnedTree(paths.activeRoot(), paths.activeRoot());
        } catch (IOException | RuntimeException ignored) {
            // The committed report remains authoritative; retained staging is safe for inspection.
        }
    }

    private LauncherInstallTransactionRecord transactionRecord(
        final TransactionContext context,
        final PublicationState publication,
        final String status,
        final Instant completedAt,
        final String failure
    ) {
        return new LauncherInstallTransactionRecord(
            context.transactionID(),
            status,
            context.version(),
            context.sourceVersion(),
            context.versionID(),
            context.sourceProfile().exists(),
            context.sourceProfile().sha256(),
            context.sourceProfile().size(),
            Optional.ofNullable(context.sourceProfile().modifiedTime())
                .map(FileTime::toInstant)
                .map(Instant::toString),
            context.sourceClientJarSHA256(),
            Optional.ofNullable(publication.stagedVersionTreeSHA256)
                .filter(value -> !value.isBlank()),
            Optional.ofNullable(publication.updatedProfileSHA256)
                .filter(value -> !value.isBlank()),
            context.originalVersionDirectoryExists(),
            context.startedAt(),
            Optional.ofNullable(completedAt),
            List.copyOf(publication.completedStages),
            Optional.ofNullable(failure).filter(value -> !value.isBlank())
        );
    }

    private void afterStage(
        final LauncherInstallTransactionStage stage,
        final PublicationState publication
    ) throws IOException {
        this.transactionObserver.after(stage);
        publication.completedStages.add(stage.name());
    }

    private static String describeFailure(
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

    private static String transactionId() {
        return Long.toUnsignedString(System.currentTimeMillis(), 36)
            + "-"
            + UUID.randomUUID().toString().replace("-", "");
    }

    private static void validateJson(final String json, final String description) {
        try {
            JSONParser.parse(json);
        } catch (RuntimeException exception) {
            throw new PatcherException("Invalid " + description, exception);
        }
    }

    private record TransactionContext(
        String transactionID,
        String version,
        String sourceVersion,
        String versionID,
        LauncherProfileService.ProfileSnapshot sourceProfile,
        String sourceClientJarSHA256,
        boolean originalVersionDirectoryExists,
        Instant startedAt
    ) {
    }

    private static final class PublicationState {
        private boolean backupCreated;
        private boolean previousVersionMoved;
        private boolean previousVersionMoveAtomic;
        private boolean versionPublicationAttempted;
        private boolean versionPublished;
        private boolean versionMoveAtomic;
        private boolean profilePublicationAttempted;
        private boolean profilePublished;
        private boolean profileMoveAtomic;
        private String updatedProfileSHA256 = "";
        private String stagedVersionTreeSHA256 = "";
        private boolean committed;
        private IOException detectionFailure;
        private final List<String> completedStages = new ArrayList<>();
    }
}
