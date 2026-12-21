package io.sculk.patcher.patch;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.io.ClassByteSource;
import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.constantpool.StringEntry;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class RuntimeVerifier {
    private static final long MAX_ARCHIVE_ENTRY_BYTES = 256L * 1024L * 1024L;
    private static final long MAX_NESTED_ARCHIVE_BYTES = 512L * 1024L * 1024L;
    private static final long MAX_NESTED_EXPANDED_BYTES = 1024L * 1024L * 1024L;
    private static final int MAX_NESTED_ARCHIVE_ENTRIES = 50_000;
    private static final long MAX_IN_MEMORY_ENTRY_BYTES = 32L * 1024L * 1024L;
    private static final String JVM_VERIFICATION_METADATA_TARGET =
        "META-INF/sculk/jvm-verification.properties";
    private static final String BUNDLED_CLASSPATH_TARGET = "META-INF/classpath-joined";

    private final RuntimeMetadataContractVerifier metadataContract =
        new RuntimeMetadataContractVerifier();

    RuntimeMetadataContractVerifier.VerificationEvidence verify(
        final String minecraftVersion,
        final List<PatchDryRunResult.SidePlan> sidePlans,
        final LinkedHashMap<String, ArchiveEntryContent> rootEntries,
        final Map<String, LinkedHashMap<String, ArchiveEntryContent>> nestedContainers,
        final Map<String, Set<String>> ownedClassEntriesByScope,
        final Map<String, Set<String>> exactClassEntriesByScope,
        final List<Path> externalClasspath,
        final ArchiveWorkspace archiveWorkspace
    ) throws IOException {
        RuntimeMetadataContractVerifier.VerificationEvidence metadataEvidence =
            this.metadataContract.verify(
                minecraftVersion,
                sidePlans,
                rootEntries,
                nestedContainers
            );
        this.verifyOwnedOverlayABI(rootEntries, nestedContainers, ownedClassEntriesByScope);
        verifyScreenShaders(rootEntries, ownedClassEntriesByScope.getOrDefault("", Set.of()));
        this.verifyAssembledRuntimeClasses(
            rootEntries,
            nestedContainers,
            exactClassEntriesByScope,
            externalClasspath,
            archiveWorkspace
        );
        return metadataEvidence;
    }

    static void verifyScreenShaders(
        final Map<String, ArchiveEntryContent> entries,
        final Set<String> ownedClasses
    ) {
        // The JVM can link the renderer even if the exact game JAR lacks its shader resources.
        record Pass(String renderer, String fragment) {}
        for (Pass pass : List.of(
            new Pass("SculkWorldSupersamplingRuntime", "core/world_supersample_resolve"),
            new Pass("SculkBlockOutlineSupersamplingRenderer", "core/block_outline_vector"),
            new Pass("SculkDistantEdgePreviewFilterRuntime", "core/distant_edge_antialias")
        )) {
            String path = "io/sculk/overlay/client/render/" + pass.renderer() + ".class";
            if (!ownedClasses.contains(path)) {
                continue;
            }
            var model = ClassFile.of().parse(entries.get(path).readBytes(MAX_IN_MEMORY_ENTRY_BYTES));
            Set<String> shaders = new HashSet<>();
            for (var entry : model.constantPool()) {
                if (entry instanceof StringEntry literal && literal.stringValue().startsWith("core/")) {
                    shaders.add(literal.stringValue());
                }
            }
            if (!shaders.remove(pass.fragment()) || shaders.size() != 1) {
                throw new PatcherException("Unexpected screen shader identifiers for " + pass.renderer());
            }
            requireShader(entries, pass.renderer(), shaders.iterator().next() + ".vsh");
            requireShader(entries, pass.renderer(), pass.fragment() + ".fsh");
        }
    }

    private static void requireShader(
        final Map<String, ArchiveEntryContent> entries,
        final String renderer,
        final String shader
    ) {
        String path = "assets/minecraft/shaders/" + shader;
        ArchiveEntryContent content = entries.get(path);
        if (content == null || content.directory() || content.source().size() == 0) {
            throw new PatcherException("Missing or empty shader " + path + " required by " + renderer);
        }
    }

    static ClassByteSource classEntrySource(final Map<String, ArchiveEntryContent> entries) {
        return classEntry -> {
            ArchiveEntryContent content = entries.get(classEntry);
            if (content == null || content.directory() || !classEntry.endsWith(".class")) {
                return null;
            }
            return content.readBytes(MAX_IN_MEMORY_ENTRY_BYTES);
        };
    }

    private void verifyOwnedOverlayABI(
        final LinkedHashMap<String, ArchiveEntryContent> entries,
        final Map<String, LinkedHashMap<String, ArchiveEntryContent>> nestedContainers,
        final Map<String, Set<String>> ownedClassEntriesByScope
    ) {
        OverlayABIVerifier verifier = new OverlayABIVerifier();
        for (String scope : ownedClassEntriesByScope.keySet().stream().sorted().toList()) {
            Map<String, ArchiveEntryContent> scopeEntries = scope.isEmpty()
                ? entries
                : nestedContainers.get(scope);
            if (scopeEntries == null) {
                throw new PatcherException("SCULK-ABI-001 Missing overlay ABI scope: " + scope);
            }
            verifier.verify(
                classEntrySource(scopeEntries),
                ownedClassEntriesByScope.get(scope),
                scope.isEmpty() ? "root runtime jar" : scope
            );
        }
    }

    private void verifyAssembledRuntimeClasses(
        final LinkedHashMap<String, ArchiveEntryContent> rootEntries,
        final Map<String, LinkedHashMap<String, ArchiveEntryContent>> nestedContainers,
        final Map<String, Set<String>> exactClassEntriesByScope,
        final List<Path> externalClasspath,
        final ArchiveWorkspace archiveWorkspace
    ) throws IOException {
        AssembledRuntimeJVMVerifier verifier = new AssembledRuntimeJVMVerifier();
        List<AssembledRuntimeJVMVerificationResult> results = new ArrayList<>();
        List<ClassByteSource> bundledClasspathSources =
            this.bundledClasspathSources(rootEntries, nestedContainers, archiveWorkspace);
        for (String scope : exactClassEntriesByScope.keySet().stream().sorted().toList()) {
            Map<String, ArchiveEntryContent> scopeEntries = scope.isEmpty()
                ? rootEntries
                : nestedContainers.get(scope);
            if (scopeEntries == null) {
                throw new PatcherException(
                    "SCULK-JVM-001 Missing assembled JVM verification scope: " + scope
                );
            }
            List<ClassByteSource> resolutionSources = new ArrayList<>();
            resolutionSources.add(classEntrySource(scopeEntries));
            if (scopeEntries != rootEntries) {
                resolutionSources.add(classEntrySource(rootEntries));
            }
            for (String nestedScope : nestedContainers.keySet().stream().sorted().toList()) {
                Map<String, ArchiveEntryContent> nestedEntries = nestedContainers.get(nestedScope);
                if (nestedEntries != scopeEntries) {
                    resolutionSources.add(classEntrySource(nestedEntries));
                }
            }
            resolutionSources.addAll(bundledClasspathSources);
            results.add(verifier.verify(
                ClassByteSource.compose(resolutionSources),
                exactClassEntriesByScope.get(scope),
                scope.isEmpty() ? "root runtime jar" : scope,
                externalClasspath
            ));
        }

        if (rootEntries.containsKey(JVM_VERIFICATION_METADATA_TARGET)) {
            throw new PatcherException(
                "SCULK-JVM-001 Official runtime unexpectedly owns Sculk JVM verification metadata: "
                    + JVM_VERIFICATION_METADATA_TARGET
            );
        }
        rootEntries.put(
            JVM_VERIFICATION_METADATA_TARGET,
            ArchiveEntryContent.bytes(
                this.jvmVerificationMetadata(results).getBytes(StandardCharsets.UTF_8),
                JVM_VERIFICATION_METADATA_TARGET
            )
        );
    }

    private List<ClassByteSource> bundledClasspathSources(
        final Map<String, ArchiveEntryContent> rootEntries,
        final Map<String, LinkedHashMap<String, ArchiveEntryContent>> nestedContainers,
        final ArchiveWorkspace archiveWorkspace
    ) throws IOException {
        ArchiveEntryContent classpathEntry = rootEntries.get(BUNDLED_CLASSPATH_TARGET);
        if (classpathEntry == null) {
            return List.of();
        }
        if (classpathEntry.directory()) {
            throw new PatcherException(
                "SCULK-JVM-001 Bundled server classpath entry is a directory"
            );
        }

        String classpath = new String(
            classpathEntry.readBytes(MAX_IN_MEMORY_ENTRY_BYTES),
            StandardCharsets.UTF_8
        );
        List<ClassByteSource> sources = new ArrayList<>();
        ArchiveExpansionBudget budget = new ArchiveExpansionBudget(
            MAX_NESTED_ARCHIVE_ENTRIES,
            MAX_NESTED_EXPANDED_BYTES,
            "bundled server JVM verification classpath"
        );
        for (String relativeEntry : classpath.split(";", -1)) {
            if (relativeEntry.isBlank()) {
                throw new PatcherException(
                    "SCULK-JVM-001 Bundled server classpath contains an empty entry"
                );
            }
            String archiveEntry = "META-INF/" + relativeEntry.replace('\\', '/');
            validateArchiveEntryName(archiveEntry, BUNDLED_CLASSPATH_TARGET);
            if (nestedContainers.containsKey(archiveEntry)) {
                continue;
            }
            ArchiveEntryContent library = rootEntries.get(archiveEntry);
            if (library == null || library.directory()) {
                throw new PatcherException(
                    "SCULK-JVM-001 Bundled server classpath entry is missing: " + archiveEntry
                );
            }
            if (library.source().size() > MAX_NESTED_ARCHIVE_BYTES) {
                throw new PatcherException(
                    "SCULK-JVM-001 Bundled server classpath entry exceeds verification limits: "
                        + archiveEntry
                );
            }
            Path stagedLibrary = archiveWorkspace.stage(
                library.source(),
                ".classpath.jar",
                MAX_NESTED_ARCHIVE_BYTES
            );
            ArchiveIndex libraryIndex = archiveWorkspace.openIndex(
                stagedLibrary,
                new ArchiveLimits(
                    MAX_NESTED_ARCHIVE_ENTRIES,
                    MAX_NESTED_ARCHIVE_BYTES,
                    MAX_NESTED_EXPANDED_BYTES,
                    MAX_ARCHIVE_ENTRY_BYTES
                )
            );
            budget.recordArchive(libraryIndex.statistics(), archiveEntry);
            sources.add(classEntrySource(libraryIndex.entries()));
        }
        return List.copyOf(sources);
    }

    private String jvmVerificationMetadata(
        final List<AssembledRuntimeJVMVerificationResult> results
    ) {
        StringBuilder builder = new StringBuilder();
        builder.append("formatVersion=1").append(System.lineSeparator());
        builder.append("verification=java-class-file-api-and-jvm-load-resolve")
            .append(System.lineSeparator());
        builder.append("scopeCount=").append(results.size()).append(System.lineSeparator());
        for (int index = 0; index < results.size(); index++) {
            AssembledRuntimeJVMVerificationResult result = results.get(index);
            builder.append("scope.").append(index).append(".name=")
                .append(result.scope()).append(System.lineSeparator());
            builder.append("scope.").append(index).append(".classCount=")
                .append(result.verifiedClassEntries().size())
                .append(System.lineSeparator());
            builder.append("scope.").append(index).append(".classes=")
                .append(String.join(",", result.verifiedClassEntries()))
                .append(System.lineSeparator());
        }
        return builder.toString();
    }

    private static void validateArchiveEntryName(
        final String entryName,
        final String sourceName
    ) {
        if (entryName == null
            || entryName.isBlank()
            || entryName.startsWith("/")
            || entryName.startsWith("\\")
            || entryName.contains("\\")
            || entryName.indexOf('\0') >= 0
            || entryName.matches("^[A-Za-z]:.*")) {
            throw new PatcherException(
                "Unsafe archive entry name in " + sourceName + ": " + entryName
            );
        }
        for (String segment : entryName.split("/", -1)) {
            if ("..".equals(segment) || ".".equals(segment)) {
                throw new PatcherException(
                    "Archive entry traversal in " + sourceName + ": " + entryName
                );
            }
        }
    }
}
