package io.sculk.patcher.patch;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeComponent;
import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.SculkBuildVersion;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;

final class RuntimeMetadataContractVerifier {
    private static final long MAX_RUNTIME_METADATA_BYTES = 256L * 1024L * 1024L;
    private static final String RUNTIME_METADATA_TARGET =
        "META-INF/sculk/runtime.properties";

    VerificationEvidence verify(
        final String minecraftVersion,
        final List<PatchDryRunResult.SidePlan> sidePlans,
        final LinkedHashMap<String, ArchiveEntryContent> rootEntries,
        final Map<String, LinkedHashMap<String, ArchiveEntryContent>> nestedContainers
    ) {
        List<VerifiedRuntimeMetadata> verified = new ArrayList<>();
        for (PatchDryRunResult.SidePlan sidePlan : sidePlans) {
            List<PatchStep.CopyOwnedFile> declarations = sidePlan.steps().stream()
                .filter(PatchStep.CopyOwnedFile.class::isInstance)
                .map(PatchStep.CopyOwnedFile.class::cast)
                .filter(step -> isRuntimeMetadataTarget(step.target()))
                .toList();
            if (declarations.size() != 1) {
                throw new PatcherException(
                    "Runtime component "
                        + sidePlan.component().id()
                        + " must declare exactly one runtime metadata contract; found "
                        + declarations.size()
                );
            }

            PatchStep.CopyOwnedFile declaration = declarations.getFirst();
            Map<String, ArchiveEntryContent> scopeEntries = entriesFor(
                sidePlan,
                declaration,
                rootEntries,
                nestedContainers
            );
            ArchiveEntryContent embedded = scopeEntries.get(declaration.target());
            if (embedded == null || embedded.directory()) {
                throw new PatcherException(
                    "Assembled runtime metadata is missing for component "
                        + sidePlan.component().id()
                        + ": "
                        + scopedTarget(declaration)
                );
            }

            byte[] embeddedBytes = embedded.readBytes(MAX_RUNTIME_METADATA_BYTES);
            RuntimeMetadata metadata = this.readRuntimeMetadata(
                embeddedBytes,
                declaration.source().toString()
            );
            this.validateRuntimeMetadata(sidePlan, metadata);
            this.validateRuntimeMetadataVersion(
                metadata,
                minecraftVersion,
                sidePlan.target()
            );

            // Freeze the verified bytes so packaging cannot observe a later source-file change.
            scopeEntries.put(
                declaration.target(),
                ArchiveEntryContent.bytes(embeddedBytes, scopedTarget(declaration))
            );
            verified.add(new VerifiedRuntimeMetadata(
                sidePlan.component(),
                sidePlan.patchSetId(),
                declaration.target(),
                declaration.containerJar(),
                metadata
            ));
        }

        return new VerificationEvidence(verified);
    }

    private static Map<String, ArchiveEntryContent> entriesFor(
        final PatchDryRunResult.SidePlan sidePlan,
        final PatchStep.CopyOwnedFile declaration,
        final LinkedHashMap<String, ArchiveEntryContent> rootEntries,
        final Map<String, LinkedHashMap<String, ArchiveEntryContent>> nestedContainers
    ) {
        if (declaration.containerJar().isEmpty()) {
            return rootEntries;
        }
        String container = declaration.containerJar().orElseThrow();
        Map<String, ArchiveEntryContent> nestedEntries = nestedContainers.get(container);
        if (nestedEntries == null) {
            throw new PatcherException(
                "Assembled runtime metadata scope is missing for component "
                    + sidePlan.component().id()
                    + ": "
                    + container
            );
        }
        return nestedEntries;
    }

    private RuntimeMetadata readRuntimeMetadata(
        final byte[] embeddedBytes,
        final String metadataSource
    ) {
        Properties properties = new Properties();
        try (ByteArrayInputStream input = new ByteArrayInputStream(embeddedBytes)) {
            properties.load(input);
        } catch (IOException exception) {
            throw new PatcherException(
                "Failed to read injected runtime metadata: " + metadataSource,
                exception
            );
        }

        String declaredSculkVersion = requiredMetadata(properties, "sculkVersion");
        if (!SculkBuildVersion.current().equals(declaredSculkVersion)) {
            throw new PatcherException(
                "Runtime metadata "
                    + metadataSource
                    + " declares Sculk "
                    + declaredSculkVersion
                    + " but this build is "
                    + SculkBuildVersion.current()
            );
        }
        return new RuntimeMetadata(
            requiredMetadata(properties, "target"),
            requiredMetadata(properties, "component"),
            requiredMetadata(properties, "side"),
            requiredMetadata(properties, "minecraftVersion"),
            declaredSculkVersion,
            requiredMetadata(properties, "patchSetId"),
            runtimeCapabilities(properties),
            metadataSource
        );
    }

    private static boolean isRuntimeMetadataTarget(final String target) {
        return RUNTIME_METADATA_TARGET.equals(target)
            || (target.startsWith("META-INF/sculk/")
                && target.endsWith("runtime.properties"));
    }

    private static List<String> runtimeCapabilities(final Properties properties) {
        String configured = properties.getProperty("capabilities");
        if (configured == null || configured.isBlank()) {
            throw new PatcherException(
                "Runtime metadata is missing required field: capabilities"
            );
        }
        Set<String> capabilities = new LinkedHashSet<>();
        for (String part : configured.split(",")) {
            String capability = part.trim();
            if (!capability.isEmpty() && !capabilities.add(capability)) {
                throw new PatcherException(
                    "Runtime metadata contains duplicate capability: " + capability
                );
            }
        }
        if (capabilities.isEmpty()) {
            throw new PatcherException(
                "Runtime metadata capabilities must not be empty"
            );
        }
        return List.copyOf(capabilities);
    }

    private void validateRuntimeMetadata(
        final PatchDryRunResult.SidePlan sidePlan,
        final RuntimeMetadata metadata
    ) {
        String expectedSide = sidePlan.target().mojangSide().id();
        if (!sidePlan.target().id().equals(metadata.target())) {
            throw new PatcherException(
                "Runtime metadata target mismatch for " + sidePlan.component().id()
            );
        }
        if (!sidePlan.component().id().equals(metadata.component())) {
            throw new PatcherException(
                "Runtime metadata component mismatch for " + sidePlan.component().id()
            );
        }
        if (!expectedSide.equals(metadata.side())) {
            throw new PatcherException(
                "Runtime metadata side mismatch for "
                    + sidePlan.target().id()
                    + ": expected "
                    + expectedSide
                    + ", found "
                    + metadata.side()
            );
        }
        if (!sidePlan.patchSetId().equals(metadata.patchSetId())) {
            throw new PatcherException(
                "Runtime metadata patch-set mismatch for " + sidePlan.target().id()
            );
        }
        if (!metadata.capabilities().contains("runtime.bootstrap")
            || !metadata.capabilities().contains("patcher.verified")) {
            throw new PatcherException(
                "Runtime metadata must explicitly declare runtime.bootstrap and patcher.verified for "
                    + sidePlan.target().id()
            );
        }
        switch (sidePlan.component()) {
            case CLIENT_FRONTEND -> {
                rejectCapability(
                    metadata,
                    "client.integrated-logical-server.lifecycle",
                    sidePlan.target()
                );
                rejectCapability(metadata, "server.lifecycle", sidePlan.target());
            }
            case INTEGRATED_LOGICAL_SERVER -> {
                requireCapability(
                    metadata,
                    "client.integrated-logical-server.lifecycle",
                    sidePlan.target()
                );
                rejectCapability(metadata, "server.lifecycle", sidePlan.target());
            }
            case DEDICATED_LOGICAL_SERVER -> {
                requireCapability(metadata, "server.lifecycle", sidePlan.target());
                requireCapability(metadata, "server.startup.memory", sidePlan.target());
                rejectCapability(
                    metadata,
                    "client.integrated-logical-server.lifecycle",
                    sidePlan.target()
                );
            }
        }
    }

    private static void validateRuntimeMetadataVersion(
        final RuntimeMetadata metadata,
        final String expectedMinecraftVersion,
        final RuntimeTarget target
    ) {
        if (!expectedMinecraftVersion.equals(metadata.minecraftVersion())) {
            throw new PatcherException(
                "Runtime metadata Minecraft version mismatch for "
                    + target.id()
                    + ": expected "
                    + expectedMinecraftVersion
                    + ", found "
                    + metadata.minecraftVersion()
            );
        }
    }

    private static void requireCapability(
        final RuntimeMetadata metadata,
        final String capability,
        final RuntimeTarget target
    ) {
        if (!metadata.capabilities().contains(capability)) {
            throw new PatcherException(
                "Runtime metadata for "
                    + target.id()
                    + " is missing capability "
                    + capability
            );
        }
    }

    private static void rejectCapability(
        final RuntimeMetadata metadata,
        final String capability,
        final RuntimeTarget target
    ) {
        if (metadata.capabilities().contains(capability)) {
            throw new PatcherException(
                "Runtime metadata for "
                    + target.id()
                    + " declares incompatible capability "
                    + capability
            );
        }
    }

    private static String requiredMetadata(final Properties properties, final String key) {
        String value = properties.getProperty(key);
        if (value == null || value.isBlank()) {
            throw new PatcherException(
                "Runtime metadata is missing required field: " + key
            );
        }

        return value;
    }

    private static String scopedTarget(final PatchStep.CopyOwnedFile declaration) {
        return declaration.containerJar()
            .map(container -> container + "!" + declaration.target())
            .orElse(declaration.target());
    }

    record VerificationEvidence(List<VerifiedRuntimeMetadata> entries) {
        VerificationEvidence {
            entries = List.copyOf(entries);
        }

        VerifiedRuntimeMetadata forPlan(final PatchDryRunResult.SidePlan sidePlan) {
            List<VerifiedRuntimeMetadata> matches = this.entries.stream()
                .filter(entry -> entry.component() == sidePlan.component())
                .filter(entry -> entry.patchSetId().equals(sidePlan.patchSetId()))
                .toList();
            if (matches.size() != 1) {
                throw new PatcherException(
                    "Verified runtime metadata evidence mismatch for component "
                        + sidePlan.component().id()
                );
            }
            return matches.getFirst();
        }

        List<String> reportEntries(final List<PatchDryRunResult.SidePlan> sidePlans) {
            return sidePlans.stream()
                .map(this::forPlan)
                .map(VerifiedRuntimeMetadata::reportEntry)
                .toList();
        }
    }

    record VerifiedRuntimeMetadata(
        RuntimeComponent component,
        String patchSetId,
        String metadataTarget,
        Optional<String> containerJar,
        RuntimeMetadata metadata
    ) {
        VerifiedRuntimeMetadata {
            containerJar = containerJar == null ? Optional.empty() : containerJar;
        }

        String reportEntry() {
            return this.component.id()
                + ":"
                + this.metadata.summary()
                + ",capabilities="
                + String.join(",", this.metadata.capabilities());
        }

        boolean describes(final PatchStep.CopyOwnedFile step) {
            return this.metadataTarget.equals(step.target())
                && this.containerJar.equals(step.containerJar());
        }
    }

    record RuntimeMetadata(
        String target,
        String component,
        String side,
        String minecraftVersion,
        String sculkVersion,
        String patchSetId,
        List<String> capabilities,
        String metadataSource
    ) {
        RuntimeMetadata {
            capabilities = List.copyOf(capabilities);
        }

        String summary() {
            return "target="
                + this.target
                + ",component="
                + this.component
                + ",side="
                + this.side
                + ",minecraftVersion="
                + this.minecraftVersion
                + ",sculkVersion="
                + this.sculkVersion
                + ",patchSetId="
                + this.patchSetId;
        }
    }
}
