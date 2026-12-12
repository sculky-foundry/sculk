package io.sculk.patcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import io.sculk.patcher.validation.SourceTreeIdentity;
import io.sculk.patcher.validation.SourceTreeIdentity.WorkingTreeState;
import io.sculk.patcher.validation.ValidationIdentity;
import io.sculk.patcher.validation.ValidationIdentity.AutomatedVerificationResult;
import io.sculk.patcher.validation.ValidationIdentity.ManualSmokeResult;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Tag("unit")
@Timeout(10)
final class ValidationIdentityJUnitTest {
    private static final SourceTreeIdentity SOURCE = new SourceTreeIdentity(
        Optional.of("1".repeat(40)),
        WorkingTreeState.CLEAN,
        "2".repeat(64)
    );

    @Test
    void exactRepeatHasStableContentAddress() {
        ValidationIdentity first = baseline();
        ValidationIdentity second = baseline();

        assertEquals(first, second);
        assertEquals(first.identitySHA256(), second.identitySHA256());
        assertEquals(first.identitySHA256(), first.identitySHA256());
    }

    @Test
    void everyRequiredIdentityFieldChangesTheContentAddress() {
        ValidationIdentity baseline = baseline();
        Map<String, ValidationIdentity> mutations = new LinkedHashMap<>();
        mutations.put("canonical source SHA-256", identity(
            new SourceTreeIdentity(Optional.of("1".repeat(40)), WorkingTreeState.CLEAN, hash('a')),
            "26.2", "26.2", hash('3'), hash('4'), hash('5'), RuntimeTarget.CLIENT,
            "OpenJDK", "25.0.1", hash('6'), AutomatedVerificationResult.PASSED, ManualSmokeResult.PASSED
        ));
        mutations.put("Minecraft version", identity(
            SOURCE, "26.1.2", "26.2", hash('3'), hash('4'), hash('5'), RuntimeTarget.CLIENT,
            "OpenJDK", "25.0.1", hash('6'), AutomatedVerificationResult.PASSED, ManualSmokeResult.PASSED
        ));
        mutations.put("official source version", identity(
            SOURCE, "26.2", "26.2-snapshot-1", hash('3'), hash('4'), hash('5'), RuntimeTarget.CLIENT,
            "OpenJDK", "25.0.1", hash('6'), AutomatedVerificationResult.PASSED, ManualSmokeResult.PASSED
        ));
        mutations.put("official input SHA-256", identity(
            SOURCE, "26.2", "26.2", hash('a'), hash('4'), hash('5'), RuntimeTarget.CLIENT,
            "OpenJDK", "25.0.1", hash('6'), AutomatedVerificationResult.PASSED, ManualSmokeResult.PASSED
        ));
        mutations.put("patch-set SHA-256", identity(
            SOURCE, "26.2", "26.2", hash('3'), hash('a'), hash('5'), RuntimeTarget.CLIENT,
            "OpenJDK", "25.0.1", hash('6'), AutomatedVerificationResult.PASSED, ManualSmokeResult.PASSED
        ));
        mutations.put("overlay-source SHA-256", identity(
            SOURCE, "26.2", "26.2", hash('3'), hash('4'), hash('a'), RuntimeTarget.CLIENT,
            "OpenJDK", "25.0.1", hash('6'), AutomatedVerificationResult.PASSED, ManualSmokeResult.PASSED
        ));
        mutations.put("target", identity(
            SOURCE, "26.2", "26.2", hash('3'), hash('4'), hash('5'), RuntimeTarget.SERVER,
            "OpenJDK", "25.0.1", hash('6'), AutomatedVerificationResult.PASSED, ManualSmokeResult.PASSED
        ));
        mutations.put("Java vendor", identity(
            SOURCE, "26.2", "26.2", hash('3'), hash('4'), hash('5'), RuntimeTarget.CLIENT,
            "OtherJDK", "25.0.1", hash('6'), AutomatedVerificationResult.PASSED, ManualSmokeResult.PASSED
        ));
        mutations.put("Java version", identity(
            SOURCE, "26.2", "26.2", hash('3'), hash('4'), hash('5'), RuntimeTarget.CLIENT,
            "OpenJDK", "25.0.2", hash('6'), AutomatedVerificationResult.PASSED, ManualSmokeResult.PASSED
        ));
        mutations.put("runtime SHA-256", identity(
            SOURCE, "26.2", "26.2", hash('3'), hash('4'), hash('5'), RuntimeTarget.CLIENT,
            "OpenJDK", "25.0.1", hash('a'), AutomatedVerificationResult.PASSED, ManualSmokeResult.PASSED
        ));
        mutations.put("automated verification", identity(
            SOURCE, "26.2", "26.2", hash('3'), hash('4'), hash('5'), RuntimeTarget.CLIENT,
            "OpenJDK", "25.0.1", hash('6'), AutomatedVerificationResult.FAILED, ManualSmokeResult.PASSED
        ));
        mutations.put("manual smoke", identity(
            SOURCE, "26.2", "26.2", hash('3'), hash('4'), hash('5'), RuntimeTarget.CLIENT,
            "OpenJDK", "25.0.1", hash('6'), AutomatedVerificationResult.PASSED, ManualSmokeResult.RETEST_REQUIRED
        ));

        mutations.forEach((field, mutation) -> assertNotEquals(
            baseline.identitySHA256(),
            mutation.identitySHA256(),
            () -> field + " did not change validation identity"
        ));
    }

    @Test
    void gitProvenanceIsRecordedSeparatelyFromTheContentAddress() {
        ValidationIdentity baseline = baseline();
        ValidationIdentity laterEvidenceCommit = identity(
            new SourceTreeIdentity(
                Optional.of("a".repeat(40)),
                WorkingTreeState.CLEAN,
                SOURCE.canonicalSourceSHA256()
            ),
            "26.2",
            "26.2",
            hash('3'),
            hash('4'),
            hash('5'),
            RuntimeTarget.CLIENT,
            "OpenJDK",
            "25.0.1",
            hash('6'),
            AutomatedVerificationResult.PASSED,
            ManualSmokeResult.PASSED
        );
        ValidationIdentity dirtyObservation = laterEvidenceCommit.withSource(
            new SourceTreeIdentity(
                Optional.of("a".repeat(40)),
                WorkingTreeState.DIRTY,
                SOURCE.canonicalSourceSHA256()
            )
        );

        assertEquals(baseline.identitySHA256(), laterEvidenceCommit.identitySHA256());
        assertEquals(baseline.identitySHA256(), dirtyObservation.identitySHA256());
        assertNotEquals(baseline.source(), laterEvidenceCommit.source());
        assertNotEquals(laterEvidenceCommit.source(), dirtyObservation.source());
    }

    private static ValidationIdentity baseline() {
        return identity(
            SOURCE,
            "26.2",
            "26.2",
            hash('3'),
            hash('4'),
            hash('5'),
            RuntimeTarget.CLIENT,
            "OpenJDK",
            "25.0.1",
            hash('6'),
            AutomatedVerificationResult.PASSED,
            ManualSmokeResult.PASSED
        );
    }

    private static ValidationIdentity identity(
        final SourceTreeIdentity source,
        final String minecraftVersion,
        final String officialSourceVersion,
        final String officialInputSHA256,
        final String patchSetSHA256,
        final String overlaySourceSHA256,
        final RuntimeTarget target,
        final String javaVendor,
        final String javaVersion,
        final String runtimeSHA256,
        final AutomatedVerificationResult automatedVerification,
        final ManualSmokeResult manualSmoke
    ) {
        return new ValidationIdentity(
            source,
            minecraftVersion,
            officialSourceVersion,
            officialInputSHA256,
            patchSetSHA256,
            overlaySourceSHA256,
            target,
            javaVendor,
            javaVersion,
            runtimeSHA256,
            automatedVerification,
            manualSmoke
        );
    }

    private static String hash(final char value) {
        return String.valueOf(value).repeat(64);
    }
}
