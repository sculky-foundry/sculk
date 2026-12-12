package io.sculk.patcher.release;

import io.sculk.patcher.io.SHA256Hasher;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.json.JSONParser;
import io.sculk.patcher.json.JSONValue;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

public final class ReleaseLicenseGate {
    private static final Set<String> STATE_FIELDS = Set.of(
        "schemaVersion",
        "status",
        "licenseFile",
        "licenseSHA256",
        "ownerApprovalRecorded",
        "publicDistributionGranted",
        "decisionRequired"
    );

    private final WorkspacePathValidator pathValidator;
    private final SHA256Hasher hasher;

    public ReleaseLicenseGate(
        final WorkspacePathValidator pathValidator,
        final SHA256Hasher hasher
    ) {
        this.pathValidator = Objects.requireNonNull(pathValidator, "pathValidator");
        this.hasher = Objects.requireNonNull(hasher, "hasher");
    }

    public Result evaluate(final Path workspace) {
        Path license = this.pathValidator.resolveInside(workspace, Path.of("LICENSE"));
        Path statePath = this.pathValidator.resolveInside(
            workspace,
            Path.of("manifests", "release-license-state.json")
        );
        ArrayList<String> blockers = new ArrayList<>();
        if (!Files.isRegularFile(license)) {
            blockers.add("release licence file is missing");
        }
        if (!Files.isRegularFile(statePath)) {
            blockers.add("release licence state is missing");
        }
        if (!blockers.isEmpty()) {
            return new Result(false, blockers);
        }

        try {
            JSONValue.JSONObject state = JSONParser.parse(Files.readString(statePath)).asObject();
            state.requireOnlyFields(STATE_FIELDS, "$releaseLicenseState");
            if (state.requiredLong("schemaVersion") != 1L) {
                blockers.add("release licence state schema is unsupported");
            }
            if (!"LICENSE".equals(state.requiredString("licenseFile"))) {
                blockers.add("release licence state targets an unexpected file");
            }
            String expectedSHA256 = state.requiredString("licenseSHA256");
            if (!expectedSHA256.equals(this.hasher.sha256(license))) {
                blockers.add("release licence state hash does not match LICENSE");
            }

            String status = state.requiredString("status");
            boolean ownerApproval = state.required("ownerApprovalRecorded").asBoolean();
            boolean distributionGrant = state.required("publicDistributionGranted").asBoolean();
            if ("pending".equals(status)) {
                blockers.add("publication licence decision is pending");
            } else if (!"final".equals(status)) {
                blockers.add("release licence state has an unsupported status");
            } else {
                if (!ownerApproval) {
                    blockers.add("release licence owner approval is not recorded");
                }
                if (!distributionGrant) {
                    blockers.add("release licence does not grant public distribution");
                }
            }
        } catch (Exception exception) {
            blockers.add("release licence state is invalid: " + exception.getMessage());
        }
        return new Result(blockers.isEmpty(), blockers);
    }

    public record Result(boolean ready, List<String> blockers) {
        public Result {
            blockers = List.copyOf(blockers);
            if (ready != blockers.isEmpty()) {
                throw new IllegalArgumentException("Release licence readiness must match its blockers");
            }
        }
    }
}
