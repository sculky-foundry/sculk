package io.sculk.patcher.inspect;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.artifact.OfficialArtifactSession;
import io.sculk.patcher.io.SHA1Verifier;
import io.sculk.patcher.manifest.SupportedVersion;
import io.sculk.patcher.manifest.SupportedVersions;
import io.sculk.patcher.patch.PatchSetHeader;
import io.sculk.patcher.patch.PatchSetManifestLoader;
import io.sculk.patcher.io.WorkspacePathValidator;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

public final class TargetInspector {
    private final SupportedVersions supportedVersions;
    private final PatchSetManifestLoader manifestLoader;
    private final SHA1Verifier sha1Verifier;
    private final WorkspacePathValidator pathValidator;
    private final ClassInspector classInspector;
    private final OfficialArtifactSession artifactSession;

    public TargetInspector(
        final SupportedVersions supportedVersions,
        final PatchSetManifestLoader manifestLoader,
        final SHA1Verifier sha1Verifier,
        final WorkspacePathValidator pathValidator,
        final ClassInspector classInspector
    ) {
        this(supportedVersions, manifestLoader, sha1Verifier, pathValidator, classInspector, null);
    }

    public TargetInspector(
        final SupportedVersions supportedVersions,
        final PatchSetManifestLoader manifestLoader,
        final SHA1Verifier sha1Verifier,
        final WorkspacePathValidator pathValidator,
        final ClassInspector classInspector,
        final OfficialArtifactSession artifactSession
    ) {
        this.supportedVersions = supportedVersions;
        this.manifestLoader = manifestLoader;
        this.sha1Verifier = sha1Verifier;
        this.pathValidator = pathValidator;
        this.classInspector = classInspector;
        this.artifactSession = artifactSession;
    }

    public TargetInspectionResult inspect(final TargetInspectionRequest request) {
        List<TargetInspectionResult.SideInspection> sides = new ArrayList<>();
        for (RuntimeTarget target : request.targets().stream().sorted(Comparator.comparing(RuntimeTarget::id)).toList()) {
            sides.add(this.inspectTarget(request, target));
        }

        return new TargetInspectionResult(request.version(), sides);
    }

    private TargetInspectionResult.SideInspection inspectTarget(
        final TargetInspectionRequest request,
        final RuntimeTarget target
    ) {
        SupportedVersion supported = this.supportedVersions.requireSupported(request.version(), target, request.experimentalMode());
        String sourceVersion = supported.sourceVersionFor(request.version());
        List<PatchSetHeader> headers = supported.compositionFor(target).stream()
            .map(component -> this.manifestLoader.loadHeader(
                request.workspace(),
                this.pathValidator.resolveInside(request.workspace(), component.patchSet())
            ))
            .toList();
        if (headers.isEmpty()) {
            throw new PatcherException("Target inspection requires at least one component patch set");
        }
        PatchSetHeader header = headers.getFirst();
        for (PatchSetHeader candidate : headers) {
            if (!request.version().equals(candidate.minecraftVersion())
                || candidate.target() != target
                || !header.expectedOfficialJarSha1().equals(candidate.expectedOfficialJarSha1())
                || header.expectedOfficialJarSize() != candidate.expectedOfficialJarSize()) {
                throw new PatcherException("Target component patch headers disagree for " + request.version() + " " + target.id());
            }
        }
        if (this.artifactSession == null) {
            throw new PatcherException("Target inspection requires an active official-artefact session");
        }
        Path officialJar = this.artifactSession.requireAcquired(
            sourceVersion,
            target.mojangSide(),
            header.expectedOfficialJarSha1(),
            header.expectedOfficialJarSize()
        );

        String actualSha1 = this.sha1Verifier.sha1(officialJar);
        String expectedSha1 = header.expectedOfficialJarSha1().toLowerCase(Locale.ROOT);
        if (!actualSha1.equals(expectedSha1)) {
            throw new PatcherException("Leased official jar SHA-1 does not match patch manifest for "
                + request.version() + " " + target.id() + ": expected " + expectedSha1 + ", got " + actualSha1);
        }

        byte[] inspectionJar = this.readInspectionJar(officialJar, request.containerJar());
        List<ClassInspector.ClassInfo> classes = this.inspectClasses(
            inspectionJar,
            officialJar,
            request.containerJar(),
            request.classFilter(),
            request.methodFilter(),
            request.exactClassFilter(),
            request.includeBytecode()
        );
        if (request.classFilter().isPresent() && request.exactClassFilter() && classes.isEmpty()) {
            throw new PatcherException("Class entry not found in inspected jar: " + request.classFilter().orElseThrow());
        }

        Optional<Path> report = Optional.empty();
        if (request.writeReport()) {
            Path reportPath = this.pathValidator.resolveInside(
                request.workspace(),
                Path.of("build", "reports", "sculk", "inspect", request.version(), target.id(), "targets.txt")
            );
            try {
                Files.createDirectories(reportPath.getParent());
                TargetInspectionResult.SideInspection sideInspection = new TargetInspectionResult.SideInspection(
                    target,
                    target.mojangSide(),
                    officialJar,
                    request.containerJar(),
                    actualSha1,
                    classes,
                    Optional.of(reportPath)
                );
                Files.writeString(reportPath, new TargetInspectionResult(request.version(), List.of(sideInspection)).describe());
                report = Optional.of(reportPath);
            } catch (IOException exception) {
                throw new PatcherException("Failed to write inspection report: " + reportPath, exception);
            }
        }

        return new TargetInspectionResult.SideInspection(target, target.mojangSide(), officialJar, request.containerJar(), actualSha1, classes, report);
    }

    private byte[] readInspectionJar(final Path officialJar, final Optional<String> containerJar) {
        if (containerJar.isEmpty()) {
            try {
                return Files.readAllBytes(officialJar);
            } catch (IOException exception) {
                throw new PatcherException("Failed to read leased official jar: " + officialJar, exception);
            }
        }

        String container = containerJar.orElseThrow();
        PatchSetManifestLoader.validateJarEntryTarget(container);
        if (!container.endsWith(".jar")) {
            throw new PatcherException("Target inspection container must be a nested jar entry: " + container);
        }

        try (ZipInputStream input = new ZipInputStream(Files.newInputStream(officialJar))) {
            ZipEntry entry;
            while ((entry = input.getNextEntry()) != null) {
                if (!entry.isDirectory() && container.equals(entry.getName())) {
                    ByteArrayOutputStream output = new ByteArrayOutputStream();
                    input.transferTo(output);
                    return output.toByteArray();
                }
                input.closeEntry();
            }
        } catch (IOException exception) {
            throw new PatcherException("Failed to read nested jar from leased official jar: " + container, exception);
        }

        throw new PatcherException("Nested jar entry not found in leased official jar: " + container);
    }

    private List<ClassInspector.ClassInfo> inspectClasses(
        final byte[] jarBytes,
        final Path officialJar,
        final Optional<String> containerJar,
        final Optional<String> classFilter,
        final Optional<String> methodFilter,
        final boolean exactClassFilter,
        final boolean includeBytecode
    ) {
        try (ZipInputStream input = new ZipInputStream(new ByteArrayInputStream(jarBytes))) {
            List<ClassInspector.ClassInfo> classes = new ArrayList<>();
            ZipEntry entry;
            while ((entry = input.getNextEntry()) != null) {
                String entryName = entry.getName();
                if (!entry.isDirectory() && entryName.endsWith(".class") && matchesFilter(entryName, classFilter, exactClassFilter)) {
                    classes.add(this.classInspector.inspect(
                        entryName,
                        input.readAllBytes(),
                        methodFilter,
                        includeBytecode
                    ));
                }
                input.closeEntry();
            }

            return classes.stream().sorted(Comparator.comparing(ClassInspector.ClassInfo::jarEntry)).toList();
        } catch (IOException exception) {
            String source = containerJar.map(container -> officialJar + "!" + container).orElse(officialJar.toString());
            throw new PatcherException("Failed to inspect leased official jar: " + source, exception);
        }
    }

    private static boolean matchesFilter(
        final String entryName,
        final Optional<String> filter,
        final boolean exact
    ) {
        if (filter.isEmpty()) {
            return true;
        }

        String value = filter.orElseThrow();
        String className = entryName.endsWith(".class") ? entryName.substring(0, entryName.length() - ".class".length()) : entryName;
        String filterClass = value.endsWith(".class") ? value.substring(0, value.length() - ".class".length()) : value;
        return exact ? entryName.equals(value) || className.equals(filterClass) : entryName.contains(value) || className.contains(filterClass);
    }
}
