package io.sculk.patcher.patch;

import io.sculk.patcher.PatcherException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

final class RuntimeAssembler {
    private static final long MAX_OFFICIAL_ARCHIVE_BYTES = 1024L * 1024L * 1024L;
    private static final long MAX_ARCHIVE_ENTRY_BYTES = 256L * 1024L * 1024L;
    private static final long MAX_ARCHIVE_EXPANDED_BYTES = 2L * 1024L * 1024L * 1024L;
    private static final int MAX_ARCHIVE_ENTRIES = 100_000;
    private static final long MAX_NESTED_ARCHIVE_BYTES = 512L * 1024L * 1024L;
    private static final long MAX_NESTED_EXPANDED_BYTES = 1024L * 1024L * 1024L;
    private static final int MAX_NESTED_ARCHIVE_ENTRIES = 50_000;
    private static final long MAX_IN_MEMORY_ENTRY_BYTES = 32L * 1024L * 1024L;
    private static final PatchContractVerifier PATCH_CONTRACT = new PatchContractVerifier();

    private final RuntimeVerifier verifier = new RuntimeVerifier();

    RuntimeMetadataContractVerifier.VerificationEvidence assemble(
        final String minecraftVersion,
        final List<PatchDryRunResult.SidePlan> sidePlans,
        final Path outputJar,
        final List<Path> jvmVerificationClasspath
    ) throws IOException {
        try (
            ArchiveWorkspace archiveWorkspace = ArchiveWorkspace.create(
                outputJar.toAbsolutePath().normalize().getParent()
            )
        ) {
            return this.assemble(
                minecraftVersion,
                sidePlans,
                outputJar,
                jvmVerificationClasspath,
                archiveWorkspace
            );
        }
    }

    private RuntimeMetadataContractVerifier.VerificationEvidence assemble(
        final String minecraftVersion,
        final List<PatchDryRunResult.SidePlan> sidePlans,
        final Path outputJar,
        final List<Path> jvmVerificationClasspath,
        final ArchiveWorkspace archiveWorkspace
    ) throws IOException {
        if (sidePlans.isEmpty()) {
            throw new PatcherException("Local runtime build requires at least one patch plan");
        }

        this.validateComposableOfficialJar(sidePlans);
        LinkedHashMap<String, ArchiveEntryContent> entries =
            this.readOfficialEntries(sidePlans.getFirst(), archiveWorkspace);
        Map<String, LinkedHashMap<String, ArchiveEntryContent>> nestedContainers =
            new LinkedHashMap<>();
        ArchiveExpansionBudget nestedArchiveBudget = new ArchiveExpansionBudget(
            MAX_NESTED_ARCHIVE_ENTRIES,
            MAX_NESTED_EXPANDED_BYTES,
            "nested Sculk archive set"
        );
        Set<String> dirtyContainers = new LinkedHashSet<>();
        Map<String, Set<String>> ownedClassEntriesByScope = new LinkedHashMap<>();
        Map<String, Set<String>> jvmVerificationClassEntriesByScope = new LinkedHashMap<>();
        PatchTransformationService transformationService =
            new PatchTransformationService();
        for (PatchDryRunResult.SidePlan sidePlan : sidePlans) {
            for (PatchStep step : sidePlan.steps()) {
                if (step instanceof PatchStep.CopyOwnedFile copyOwnedFile
                        && copyOwnedFile.optionalSource()
                        && !Files.isRegularFile(copyOwnedFile.source())) {
                    continue;
                }
                LinkedHashMap<String, ArchiveEntryContent> scopeEntries = this.entriesForStep(
                    entries,
                    nestedContainers,
                    dirtyContainers,
                    nestedArchiveBudget,
                    archiveWorkspace,
                    step
                );
                Set<String> ownedClassEntries = ownedClassEntriesByScope.computeIfAbsent(
                    scopeKey(step),
                    ignored -> new HashSet<>()
                );
                Set<String> jvmVerificationClassEntries =
                    jvmVerificationClassEntriesByScope.computeIfAbsent(
                        scopeKey(step),
                        ignored -> new HashSet<>()
                    );
                if (step instanceof PatchStep.CopyOwnedFile copyOwnedFile) {
                    addOwnedSource(
                        scopeEntries,
                        copyOwnedFile.packagedSource().isPresent()
                            ? ArchiveEntrySource.ownedBytes(copyOwnedFile.packagedSource().orElseThrow().bytes(), copyOwnedFile.sourceDescription())
                            : ArchiveEntrySource.file(copyOwnedFile.source(), copyOwnedFile.sourceDescription()),
                        copyOwnedFile.target(),
                        false,
                        copyOwnedFile.expectedTargetSha256()
                    );
                } else if (step instanceof PatchStep.CopyOwnedClass copyOwnedClass) {
                    PATCH_CONTRACT.validateClassTarget(copyOwnedClass.target());
                    addOwnedSource(
                        scopeEntries,
                        copyOwnedClass.source(),
                        copyOwnedClass.target(),
                        false
                    );
                    ownedClassEntries.add(copyOwnedClass.target());
                    jvmVerificationClassEntries.add(copyOwnedClass.target());
                } else if (step instanceof PatchStep.StripSignatures) {
                    stripSignatureMetadata(scopeEntries);
                } else {
                    PatchTransformationService.TransformationResult transformation =
                        transformationService.apply(
                        scopeKey(step),
                        scopeEntries,
                        ownedClassEntries,
                        step
                    );
                    scopeEntries.put(
                        transformation.targetClass(),
                        this.stageGeneratedClass(
                            transformation.classBytes(),
                            transformation.targetClass(),
                            archiveWorkspace
                        )
                    );
                    jvmVerificationClassEntries.add(transformation.targetClass());
                }
            }
        }

        RuntimeMetadataContractVerifier.VerificationEvidence metadataEvidence =
            this.verifier.verify(
                minecraftVersion,
                sidePlans,
                entries,
                nestedContainers,
                ownedClassEntriesByScope,
                jvmVerificationClassEntriesByScope,
                jvmVerificationClasspath,
                archiveWorkspace
            );
        this.writeNestedContainers(
            entries,
            nestedContainers,
            dirtyContainers,
            archiveWorkspace
        );
        new DeterministicPackager().write(outputJar, entries);
        return metadataEvidence;
    }

    void validateComposableOfficialJar(final List<PatchDryRunResult.SidePlan> sidePlans) {
        PatchDryRunResult.SidePlan first = sidePlans.getFirst();
        for (PatchDryRunResult.SidePlan sidePlan : sidePlans) {
            if (sidePlan.mojangSide() != first.mojangSide()) {
                throw new PatcherException(
                    "Cannot compose patch targets with different Mojang sides: "
                        + first.target().id()
                        + " and "
                        + sidePlan.target().id()
                );
            }

            if (!sidePlan.officialJar().equals(first.officialJar())
                || !sidePlan.officialJarSha1().equals(first.officialJarSha1())
                || sidePlan.expectedOfficialJarSize() != first.expectedOfficialJarSize()) {
                throw new PatcherException(
                    "Cannot compose patch targets that do not share the same verified official jar: "
                        + first.target().id()
                        + " and "
                        + sidePlan.target().id()
                );
            }
        }
    }

    static void addOwnedSource(
        final Map<String, ArchiveEntryContent> entries,
        final Path source,
        final String target,
        final boolean directory
    ) throws IOException {
        addOwnedSource(entries, source, target, directory, Optional.empty());
    }

    static void addOwnedSource(
        final Map<String, ArchiveEntryContent> entries,
        final Path source,
        final String target,
        final boolean directory,
        final Optional<String> expectedTargetSha256
    ) throws IOException {
        addOwnedSource(entries, ArchiveEntrySource.file(source, target), target, directory, expectedTargetSha256);
    }

    static void addOwnedSource(
        final Map<String, ArchiveEntryContent> entries,
        final ArchiveEntrySource source,
        final String target,
        final boolean directory,
        final Optional<String> expectedTargetSha256
    ) throws IOException {
        PATCH_CONTRACT.validateJarEntryTarget(target);
        ArchiveEntryContent existing = entries.get(target);
        if (expectedTargetSha256.isEmpty() && existing != null) {
            throw new PatcherException("Duplicate jar entry in generated runtime: " + target);
        }
        if (expectedTargetSha256.isPresent()) {
            if (existing == null || existing.directory()) {
                throw new PatcherException("Expected replaceable jar entry is missing: " + target);
            }
            String actualSha256 = sha256(existing.source());
            if (!expectedTargetSha256.get().equals(actualSha256)) {
                throw new PatcherException(
                    "Existing jar entry SHA-256 mismatch for "
                        + target
                        + ": expected "
                        + expectedTargetSha256.get()
                        + " but found "
                        + actualSha256
                );
            }
        }

        entries.put(
            target,
            new ArchiveEntryContent(source, directory)
        );
    }

    private LinkedHashMap<String, ArchiveEntryContent> readOfficialEntries(
        final PatchDryRunResult.SidePlan sidePlan,
        final ArchiveWorkspace archiveWorkspace
    ) throws IOException {
        ArchiveIndex index = archiveWorkspace.openIndex(
            sidePlan.officialJar(),
            new ArchiveLimits(
                MAX_ARCHIVE_ENTRIES,
                MAX_OFFICIAL_ARCHIVE_BYTES,
                MAX_ARCHIVE_EXPANDED_BYTES,
                MAX_ARCHIVE_ENTRY_BYTES
            )
        );
        return new LinkedHashMap<>(index.entries());
    }

    private LinkedHashMap<String, ArchiveEntryContent> entriesForStep(
        final LinkedHashMap<String, ArchiveEntryContent> outerEntries,
        final Map<String, LinkedHashMap<String, ArchiveEntryContent>> nestedContainers,
        final Set<String> dirtyContainers,
        final ArchiveExpansionBudget nestedArchiveBudget,
        final ArchiveWorkspace archiveWorkspace,
        final PatchStep step
    ) throws IOException {
        if (step.containerJar().isEmpty()) {
            return outerEntries;
        }

        String containerJar = step.containerJar().orElseThrow();
        LinkedHashMap<String, ArchiveEntryContent> existing = nestedContainers.get(containerJar);
        if (existing != null) {
            dirtyContainers.add(containerJar);
            return existing;
        }

        ArchiveEntryContent container = outerEntries.get(containerJar);
        if (container == null || container.directory()) {
            throw new PatcherException("Missing nested jar container: " + containerJar);
        }
        if (container.source().size() > MAX_NESTED_ARCHIVE_BYTES) {
            throw new PatcherException(
                "Nested jar exceeds Sculk compressed-input limit: " + containerJar
            );
        }

        Path stagedContainer = archiveWorkspace.stage(
            container.source(),
            ".nested.jar",
            MAX_NESTED_ARCHIVE_BYTES
        );
        ArchiveIndex nestedIndex = archiveWorkspace.openIndex(
            stagedContainer,
            new ArchiveLimits(
                MAX_NESTED_ARCHIVE_ENTRIES,
                MAX_NESTED_ARCHIVE_BYTES,
                MAX_NESTED_EXPANDED_BYTES,
                MAX_ARCHIVE_ENTRY_BYTES
            )
        );
        nestedArchiveBudget.recordArchive(nestedIndex.statistics(), containerJar);
        LinkedHashMap<String, ArchiveEntryContent> nested =
            new LinkedHashMap<>(nestedIndex.entries());
        nestedContainers.put(containerJar, nested);
        dirtyContainers.add(containerJar);
        return nested;
    }

    private void writeNestedContainers(
        final Map<String, ArchiveEntryContent> outerEntries,
        final Map<String, LinkedHashMap<String, ArchiveEntryContent>> nestedContainers,
        final Set<String> dirtyContainers,
        final ArchiveWorkspace archiveWorkspace
    ) throws IOException {
        for (String containerJar : dirtyContainers) {
            LinkedHashMap<String, ArchiveEntryContent> nestedEntries =
                nestedContainers.get(containerJar);
            if (nestedEntries == null) {
                throw new PatcherException(
                    "Nested jar container was marked dirty but not loaded: " + containerJar
                );
            }

            Path nestedOutput = archiveWorkspace.newTemporaryFile(".nested-output.jar");
            new DeterministicPackager().write(nestedOutput, nestedEntries);
            outerEntries.put(
                containerJar,
                new ArchiveEntryContent(
                    ArchiveEntrySource.file(nestedOutput, containerJar),
                    false
                )
            );
        }
    }

    private ArchiveEntryContent stageGeneratedClass(
        final byte[] classBytes,
        final String classEntry,
        final ArchiveWorkspace archiveWorkspace
    ) throws IOException {
        Path stagedClass = archiveWorkspace.stageBytes(
            classBytes,
            ".class",
            MAX_IN_MEMORY_ENTRY_BYTES
        );
        return new ArchiveEntryContent(
            ArchiveEntrySource.file(stagedClass, classEntry),
            false
        );
    }

    private static String scopeKey(final PatchStep step) {
        return step.containerJar().orElse("");
    }

    private static void stripSignatureMetadata(
        final Map<String, ArchiveEntryContent> entries
    ) {
        entries.keySet().removeIf(RuntimeAssembler::isSignatureMetadata);
    }

    private static String sha256(final ArchiveEntrySource source) throws IOException {
        try {
            java.security.MessageDigest digest =
                java.security.MessageDigest.getInstance("SHA-256");
            try (
                java.security.DigestOutputStream digestOutput =
                    new java.security.DigestOutputStream(
                        java.io.OutputStream.nullOutputStream(),
                        digest
                    )
            ) {
                source.copyTo(digestOutput);
            }
            return java.util.HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException("JVM does not provide SHA-256", exception);
        }
    }

    private static boolean isSignatureMetadata(final String entryName) {
        String upperName = entryName.toUpperCase(Locale.ROOT);
        if (!upperName.startsWith("META-INF/")
            || upperName.indexOf('/', "META-INF/".length()) >= 0) {
            return false;
        }

        return upperName.endsWith(".SF")
            || upperName.endsWith(".RSA")
            || upperName.endsWith(".DSA");
    }
}
