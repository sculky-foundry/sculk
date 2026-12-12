package io.sculk.patcher.verify;

import java.util.ArrayList;
import java.util.List;

public final class SculkRepairPlanner {
    public SculkRepairPlanResult plan(final SculkVerifyResult verification) {
        List<SculkRepairPlanResult.Action> actions = new ArrayList<>();
        for (SculkVerifyResult.TargetResult target : verification.targets()) {
            boolean rebuildRuntime = false;
            boolean reinstallClient = false;
            boolean downloadOfficial = false;
            boolean inspectMetadata = false;
            boolean copyServerIcon = false;
            for (VerificationFinding finding : target.findings()) {
                if (finding.severity() == VerificationSeverity.PASS) {
                    continue;
                }

                switch (finding.component()) {
                    case "official-jar" -> downloadOfficial = true;
                    case "generated-runtime", "build-report", "build-report-version", "build-report-target", "build-report-patch-set", "build-report-capability" -> rebuildRuntime = true;
                    case "launcher-version-folder", "launcher-profile", "launcher-version-id", "launcher-profile-icon",
                        "installed-runtime", "installed-runtime-metadata", "installed-runtime-jvm-verification",
                        "launcher-version-json", "installed-client-stale", "installed-client-missing" ->
                        reinstallClient = true;
                    case "installed-client-user-owned", "installed-client-ambiguous" -> actions.add(action(
                        VerificationSeverity.FAIL,
                        target,
                        "manual-client-destination-selection",
                        "refusing to repair a launcher destination without strong Sculk ownership"
                    ));
                    case "installed-server-missing", "installed-server-stale",
                        "installed-server-modified-or-incompatible" ->
                        actions.add(action(
                            VerificationSeverity.FAIL,
                            target,
                            "repair-server-install",
                            "server destination must be rebuilt through the transactional server installer"
                        ));
                    case "installed-server-user-owned" -> actions.add(action(
                        VerificationSeverity.FAIL,
                        target,
                        "manual-server-destination-selection",
                        "refusing to repair a destination without Sculk ownership metadata"
                    ));
                    case "installed-server-recoverable" -> actions.add(action(
                        VerificationSeverity.WARN,
                        target,
                        "recover-server-install",
                        "rerun the transactional server installer to recover its journalled state"
                    ));
                    case "patch-set-id", "patch-set-sha1", "patch-set-size", "supported-version" -> inspectMetadata = true;
                    case "server-icon", "server-icon-source" -> copyServerIcon = true;
                    default -> inspectMetadata = true;
                }
            }

            if (downloadOfficial) {
                actions.add(action(VerificationSeverity.FAIL, target, "download-and-verify-official-jar", "official Mojang input is missing or stale"));
            }
            if (rebuildRuntime) {
                actions.add(action(VerificationSeverity.FAIL, target, "rebuild-local-runtime", "generated runtime or build report is missing or stale"));
            }
            if (reinstallClient) {
                actions.add(action(VerificationSeverity.FAIL, target, "repair-launcher-profile", "Sculk launcher profile or generated version folder is missing or stale"));
            }
            if (inspectMetadata) {
                actions.add(action(VerificationSeverity.FAIL, target, "inspect-patch-catalog", "supported-version, patch-set, or validation metadata mismatch"));
            }
            if (copyServerIcon) {
                actions.add(action(VerificationSeverity.WARN, target, "copy-server-icon", "server icon asset should be copied beside generated server output"));
            }
        }

        return new SculkRepairPlanResult(actions);
    }

    private static SculkRepairPlanResult.Action action(
        final VerificationSeverity severity,
        final SculkVerifyResult.TargetResult target,
        final String action,
        final String reason
    ) {
        return new SculkRepairPlanResult.Action(severity, target.version(), target.target().id(), action, reason);
    }
}
