package io.sculk.patcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.sculk.patcher.validation.RuntimeBuildEvidenceLoader;
import io.sculk.patcher.validation.SourceTreeIdentity;
import io.sculk.patcher.validation.SourceTreeIdentity.WorkingTreeState;
import io.sculk.patcher.validation.ValidationIdentity;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class RuntimeBuildEvidenceLoaderJUnitTest {
    @TempDir
    Path tempRoot;

    @Test
    void exactBuildEvidenceRoundTrips() throws Exception {
        ValidationIdentity identity = identity();
        Path report = writeReport(report(identity));

        var loaded = new RuntimeBuildEvidenceLoader().load(report);

        assertEquals(identity, loaded.identity());
        assertEquals(identity.identitySHA256(), loaded.evidenceIdentitySHA256());
    }

    @Test
    void staleFieldCannotRetainThePriorEvidenceIdentity() throws Exception {
        ValidationIdentity identity = identity();
        String altered = report(identity).replace(
            "canonicalSourceSha256=" + identity.source().canonicalSourceSHA256(),
            "canonicalSourceSha256=" + "a".repeat(64)
        );

        Path report = writeReport(altered);

        assertThrows(PatcherException.class, () -> new RuntimeBuildEvidenceLoader().load(report));
    }

    @Test
    void duplicateOrMissingIdentityFieldsFailClosed() throws Exception {
        ValidationIdentity identity = identity();
        String valid = report(identity);
        Path duplicate = writeReport(valid + "outputJarSha256=" + identity.runtimeSHA256() + "\n");
        Path missing = this.tempRoot.resolve("missing-report.txt");
        Files.writeString(
            missing,
            valid.replace("officialSourceVersion=26.2\n", "")
        );

        RuntimeBuildEvidenceLoader loader = new RuntimeBuildEvidenceLoader();
        assertThrows(PatcherException.class, () -> loader.load(duplicate));
        assertThrows(PatcherException.class, () -> loader.load(missing));
    }

    private Path writeReport(final String content) throws Exception {
        Path report = this.tempRoot.resolve("report-" + Math.abs(content.hashCode()) + ".txt");
        Files.writeString(report, content);
        return report;
    }

    private static String report(final ValidationIdentity identity) {
        return """
            Sculk local runtime build report
            sculkVersion=1.0.0
            version=%s
            officialSourceVersion=%s
            target=%s
            officialJarSha256=%s
            outputJarSha256=%s
            sourceCommitSha=%s
            workingTreeState=%s
            canonicalSourceSha256=%s
            javaVendor=%s
            javaVersion=%s
            patchSetSha256=%s
            overlaySourceSha256=%s
            automatedVerification=%s
            manualSmoke=%s
            validationIdentitySha256=%s
            """.formatted(
            identity.minecraftVersion(),
            identity.officialSourceVersion(),
            identity.target().id(),
            identity.officialInputSHA256(),
            identity.runtimeSHA256(),
            identity.source().commitSHA().orElse("unavailable"),
            identity.source().workingTreeState().id(),
            identity.source().canonicalSourceSHA256(),
            identity.javaVendor(),
            identity.javaVersion(),
            identity.patchSetSHA256(),
            identity.overlaySourceSHA256(),
            identity.automatedVerification().id(),
            identity.manualSmoke().id(),
            identity.identitySHA256()
        );
    }

    private static ValidationIdentity identity() {
        return new ValidationIdentity(
            new SourceTreeIdentity(
                Optional.of("1".repeat(40)),
                WorkingTreeState.CLEAN,
                "2".repeat(64)
            ),
            "26.2",
            "26.2",
            "3".repeat(64),
            "4".repeat(64),
            "5".repeat(64),
            RuntimeTarget.SERVER,
            "Synthetic Vendor",
            "26",
            "6".repeat(64),
            ValidationIdentity.AutomatedVerificationResult.PASSED,
            ValidationIdentity.ManualSmokeResult.NOT_RUN
        );
    }
}
