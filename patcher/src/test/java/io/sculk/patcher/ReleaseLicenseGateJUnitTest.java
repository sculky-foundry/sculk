package io.sculk.patcher;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.io.SHA256Hasher;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.release.ReleaseLicenseGate;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Tag("unit")
@Timeout(value = 10, unit = TimeUnit.SECONDS)
final class ReleaseLicenseGateJUnitTest {
    @TempDir
    Path tempRoot;

    @Test
    void currentRepositoryRecordsTheOwnerApprovedApacheLicense() {
        ReleaseLicenseGate.Result result = gate().evaluate(Path.of("."));

        assertTrue(result.ready());
        assertTrue(result.blockers().isEmpty());
    }

    @Test
    void exactHashAndExplicitOwnerApprovalPermitAFinalState() throws Exception {
        writeState(this.tempRoot, "final", true, true, false);

        ReleaseLicenseGate.Result result = gate().evaluate(this.tempRoot);

        assertTrue(result.ready());
        assertTrue(result.blockers().isEmpty());
    }

    @Test
    void changedLicenseInvalidatesTheOwnerApprovedState() throws Exception {
        writeState(this.tempRoot, "final", true, true, false);
        Files.writeString(this.tempRoot.resolve("LICENSE"), "changed after approval\n");

        ReleaseLicenseGate.Result result = gate().evaluate(this.tempRoot);

        assertFalse(result.ready());
        assertTrue(result.blockers().contains("release licence state hash does not match LICENSE"));
    }

    @Test
    void unknownManifestFieldsFailClosed() throws Exception {
        writeState(this.tempRoot, "final", true, true, true);

        ReleaseLicenseGate.Result result = gate().evaluate(this.tempRoot);

        assertFalse(result.ready());
        assertTrue(result.blockers().stream().anyMatch(blocker ->
            blocker.startsWith("release licence state is invalid:")));
    }

    private static ReleaseLicenseGate gate() {
        return new ReleaseLicenseGate(new WorkspacePathValidator(), new SHA256Hasher());
    }

    private static void writeState(
        final Path workspace,
        final String status,
        final boolean ownerApproval,
        final boolean distributionGrant,
        final boolean unknownField
    ) throws Exception {
        Files.createDirectories(workspace.resolve("manifests"));
        Path license = workspace.resolve("LICENSE");
        Files.writeString(license, "Synthetic final licence grant for a unit-test workspace.\n");
        String hash = new SHA256Hasher().sha256(license);
        String extra = unknownField ? ",\n  \"unexpected\": true" : "";
        Files.writeString(workspace.resolve(Path.of("manifests", "release-license-state.json")), """
            {
              "schemaVersion": 1,
              "status": "%s",
              "licenseFile": "LICENSE",
              "licenseSHA256": "%s",
              "ownerApprovalRecorded": %s,
              "publicDistributionGranted": %s,
              "decisionRequired": "unit-test state"%s
            }
            """.formatted(status, hash, ownerApproval, distributionGrant, extra));
    }
}
