package io.sculk.patcher.patch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.RuntimeComponent;
import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.SculkBuildVersion;
import io.sculk.patcher.validation.SourceTreeIdentity;
import io.sculk.patcher.validation.ValidationIdentity;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

final class RuntimeBuildReportWriterJUnitTest {
    @Test
    void rendersStableReportFromVerifiedEvidenceAndExplicitJvmIdentity() {
        String metadataTarget = "META-INF/sculk/runtime.properties";
        Path declaredSource = Path.of("runtime.properties");
        PatchStep.CopyOwnedFile metadataStep = new PatchStep.CopyOwnedFile(
            "runtime-metadata",
            declaredSource,
            metadataTarget,
            "runtime metadata",
            Optional.empty(),
            "declared",
            Optional.empty()
        );
        PatchDryRunResult.SidePlan sidePlan = plan(metadataStep);
        LinkedHashMap<String, ArchiveEntryContent> assembledEntries =
            new LinkedHashMap<>();
        assembledEntries.put(
            metadataTarget,
            ArchiveEntryContent.bytes(metadataBytes(), metadataTarget)
        );
        RuntimeMetadataContractVerifier.VerificationEvidence metadataEvidence =
            new RuntimeMetadataContractVerifier().verify(
                "26.2",
                List.of(sidePlan),
                assembledEntries,
                Map.of()
            );
        RuntimeBuildReportWriter.JVMEnvironmentIdentity jvmEnvironment =
            new RuntimeBuildReportWriter.JVMEnvironmentIdentity(
                "Fixture JVM Vendor",
                "fixture-25"
            );
        RuntimeBuildReportWriter writer = new RuntimeBuildReportWriter(jvmEnvironment);
        SourceTreeIdentity sourceIdentity = new SourceTreeIdentity(
            Optional.empty(),
            SourceTreeIdentity.WorkingTreeState.UNAVAILABLE,
            "4".repeat(64)
        );
        PatchDryRunRequest request = new PatchDryRunRequest(
            "26.2",
            java.util.Set.of(RuntimeTarget.SERVER),
            false,
            Path.of("workspace")
        );
        String runtimeSHA256 = "5".repeat(64);

        String first = writer.buildReport(
            request,
            sidePlan,
            Path.of("sculk-26.2-server.jar"),
            runtimeSHA256,
            Optional.empty(),
            sourceIdentity,
            metadataEvidence
        );
        String second = writer.buildReport(
            request,
            sidePlan,
            Path.of("sculk-26.2-server.jar"),
            runtimeSHA256,
            Optional.empty(),
            sourceIdentity,
            metadataEvidence
        );

        assertEquals(first, second);
        assertTrue(first.contains("javaVendor=Fixture JVM Vendor"));
        assertTrue(first.contains("javaVersion=fixture-25"));
        assertTrue(first.contains(
            "runtimeMetadata=target=server,component=dedicated-logical-server,side=server,"
                + "minecraftVersion=26.2,sculkVersion="
                + SculkBuildVersion.current()
                + ",patchSetId=server-26.2"
        ));
        assertTrue(first.contains("injectedMetadata=runtime.properties"));

        String expectedIdentity = new ValidationIdentity(
            sourceIdentity,
            "26.2",
            "26.2",
            "1".repeat(64),
            "2".repeat(64),
            "3".repeat(64),
            RuntimeTarget.SERVER,
            jvmEnvironment.vendor(),
            jvmEnvironment.version(),
            runtimeSHA256,
            ValidationIdentity.AutomatedVerificationResult.PASSED,
            ValidationIdentity.ManualSmokeResult.NOT_RUN
        ).identitySHA256();
        assertTrue(first.contains("validationIdentitySha256=" + expectedIdentity));
    }

    private static byte[] metadataBytes() {
        return """
            target=server
            component=dedicated-logical-server
            side=server
            minecraftVersion=26.2
            sculkVersion=%s
            patchSetId=server-26.2
            capabilities=runtime.bootstrap,patcher.verified,server.lifecycle,server.startup.memory
            """.formatted(SculkBuildVersion.current())
            .getBytes(StandardCharsets.ISO_8859_1);
    }

    private static PatchDryRunResult.SidePlan plan(final PatchStep metadataStep) {
        return new PatchDryRunResult.SidePlan(
            RuntimeTarget.SERVER,
            RuntimeComponent.DEDICATED_LOGICAL_SERVER,
            RuntimeTarget.SERVER.mojangSide(),
            "26.2",
            Path.of("official-server.jar"),
            "0".repeat(40),
            "1".repeat(64),
            Path.of("patches", "server", "26.2"),
            "server-26.2",
            "2".repeat(64),
            "3".repeat(64),
            128L,
            List.of(metadataStep)
        );
    }
}
