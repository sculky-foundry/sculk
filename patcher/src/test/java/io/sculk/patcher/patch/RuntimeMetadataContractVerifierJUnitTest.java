package io.sculk.patcher.patch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeComponent;
import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.SculkBuildVersion;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class RuntimeMetadataContractVerifierJUnitTest {
    private static final String METADATA_TARGET =
        "META-INF/sculk/integrated-logical-server-runtime.properties";

    @TempDir
    Path temporaryDirectory;

    @Test
    void validatesEmbeddedBytesWithoutRereadingTheDeclaredSource() throws Exception {
        Path source = Files.writeString(
            this.temporaryDirectory.resolve("runtime.properties"),
            "this source no longer contains the assembled metadata"
        );
        PatchDryRunResult.SidePlan plan = plan(List.of(metadataStep(source, METADATA_TARGET)));
        Path assembledSource = Files.write(
            this.temporaryDirectory.resolve("assembled-runtime.properties"),
            metadataBytes(
                "integrated-logical-server",
                "runtime.bootstrap,patcher.verified,client.integrated-logical-server.lifecycle"
            )
        );
        LinkedHashMap<String, ArchiveEntryContent> entries = new LinkedHashMap<>();
        entries.put(
            METADATA_TARGET,
            new ArchiveEntryContent(
                ArchiveEntrySource.file(assembledSource, METADATA_TARGET),
                false
            )
        );

        RuntimeMetadataContractVerifier.VerificationEvidence evidence =
            new RuntimeMetadataContractVerifier().verify(
                "26.2",
                List.of(plan),
                entries,
                Map.of()
            );

        RuntimeMetadataContractVerifier.RuntimeMetadata metadata =
            evidence.forPlan(plan).metadata();
        assertEquals("integrated-logical-server", metadata.component());
        assertTrue(metadata.capabilities().contains(
            "client.integrated-logical-server.lifecycle"
        ));

        Files.writeString(source, "changed again after verification");
        Files.writeString(assembledSource, "the verified backing file also changed");
        assertEquals(
            "integrated-logical-server",
            evidence.forPlan(plan).metadata().component()
        );
        assertTrue(new String(
            entries.get(METADATA_TARGET).readBytes(32L * 1024L * 1024L),
            StandardCharsets.ISO_8859_1
        ).contains("component=integrated-logical-server"));
    }

    @Test
    void rejectsMissingAndDuplicateComponentMetadataContracts() {
        RuntimeMetadataContractVerifier verifier = new RuntimeMetadataContractVerifier();

        PatcherException missing = assertThrows(
            PatcherException.class,
            () -> verifier.verify("26.2", List.of(plan(List.of())), new LinkedHashMap<>(), Map.of())
        );
        assertTrue(missing.getMessage().contains("exactly one runtime metadata contract; found 0"));

        PatchStep.CopyOwnedFile first = metadataStep(
            Path.of("first-runtime.properties"),
            METADATA_TARGET
        );
        String duplicateTarget = "META-INF/sculk/duplicate-runtime.properties";
        PatchStep.CopyOwnedFile second = metadataStep(
            Path.of("second-runtime.properties"),
            duplicateTarget
        );
        byte[] valid = metadataBytes(
            "integrated-logical-server",
            "runtime.bootstrap,patcher.verified,client.integrated-logical-server.lifecycle"
        );
        LinkedHashMap<String, ArchiveEntryContent> duplicateEntries = entries(
            METADATA_TARGET,
            valid
        );
        duplicateEntries.put(
            duplicateTarget,
            ArchiveEntryContent.bytes(valid, duplicateTarget)
        );

        PatcherException duplicate = assertThrows(
            PatcherException.class,
            () -> verifier.verify(
                "26.2",
                List.of(plan(List.of(first, second))),
                duplicateEntries,
                Map.of()
            )
        );
        assertTrue(duplicate.getMessage().contains("exactly one runtime metadata contract; found 2"));
    }

    @Test
    void rejectsWrongEmbeddedComponentIdentityAndMissingLifecycleCapability() {
        RuntimeMetadataContractVerifier verifier = new RuntimeMetadataContractVerifier();
        PatchDryRunResult.SidePlan plan = plan(List.of(metadataStep(
            Path.of("runtime.properties"),
            METADATA_TARGET
        )));

        PatcherException wrongIdentity = assertThrows(
            PatcherException.class,
            () -> verifier.verify(
                "26.2",
                List.of(plan),
                entries(
                    METADATA_TARGET,
                    metadataBytes(
                        "client-frontend",
                        "runtime.bootstrap,patcher.verified"
                    )
                ),
                Map.of()
            )
        );
        assertTrue(wrongIdentity.getMessage().contains("component mismatch"));

        PatcherException missingCapability = assertThrows(
            PatcherException.class,
            () -> verifier.verify(
                "26.2",
                List.of(plan),
                entries(
                    METADATA_TARGET,
                    metadataBytes(
                        "integrated-logical-server",
                        "runtime.bootstrap,patcher.verified"
                    )
                ),
                Map.of()
            )
        );
        assertTrue(missingCapability.getMessage().contains(
            "missing capability client.integrated-logical-server.lifecycle"
        ));
    }

    private static LinkedHashMap<String, ArchiveEntryContent> entries(
        final String target,
        final byte[] bytes
    ) {
        LinkedHashMap<String, ArchiveEntryContent> entries = new LinkedHashMap<>();
        entries.put(target, ArchiveEntryContent.bytes(bytes, target));
        return entries;
    }

    private static byte[] metadataBytes(
        final String component,
        final String capabilities
    ) {
        return """
            target=client
            component=%s
            side=client
            minecraftVersion=26.2
            sculkVersion=%s
            patchSetId=integrated-26.2
            capabilities=%s
            """.formatted(component, SculkBuildVersion.current(), capabilities)
            .getBytes(StandardCharsets.ISO_8859_1);
    }

    private static PatchStep.CopyOwnedFile metadataStep(
        final Path source,
        final String target
    ) {
        return new PatchStep.CopyOwnedFile(
            "runtime-metadata-" + Integer.toUnsignedString(target.hashCode()),
            source,
            target,
            "runtime metadata",
            Optional.empty(),
            "declared",
            Optional.empty()
        );
    }

    private static PatchDryRunResult.SidePlan plan(final List<PatchStep> steps) {
        return new PatchDryRunResult.SidePlan(
            RuntimeTarget.CLIENT,
            RuntimeComponent.INTEGRATED_LOGICAL_SERVER,
            RuntimeTarget.CLIENT.mojangSide(),
            "26.2",
            Path.of("official-client.jar"),
            "0".repeat(40),
            "1".repeat(64),
            Path.of("patches", "components", "integrated-logical-server", "26.2"),
            "integrated-26.2",
            "2".repeat(64),
            "3".repeat(64),
            128L,
            steps
        );
    }
}
