package io.sculk.patcher.launcher;

import java.nio.file.Path;

public record LauncherProfileInstallResult(
    LauncherProfilePlan plan,
    Path sourceClientJar,
    Path backupLauncherProfiles,
    boolean backupCreated,
    boolean atomicVersionDirectoryWrite,
    boolean atomicLauncherProfilesWrite,
    Path transactionReport,
    String transactionId
) {
    public String describe() {
        return """
            Sculk launcher profile install
            version=%s
            minecraftDirectory=%s
            versionDirectory=%s
            clientJar=%s
            versionJson=%s
            launcherProfilesJson=%s
            profileIcon=%s
            profileIconWritten=%s
            profileName=%s
            decision=%s
            sourceClientJar=%s
            backupCreated=%s
            backupLauncherProfiles=%s
            atomicVersionDirectoryWrite=%s
            atomicLauncherProfilesWrite=%s
            transactionId=%s
            transactionReport=%s
            writes=true
            """.formatted(
            this.plan.version(),
            this.plan.minecraftDirectory(),
            this.plan.versionDirectory(),
            this.plan.clientJar(),
            this.plan.versionJson(),
            this.plan.launcherProfilesJson(),
            this.plan.plannedProfileIcon().map(Object::toString).orElse("none"),
            this.plan.plannedProfileIcon().isPresent(),
            this.plan.profileName(),
            this.plan.decision().id(),
            this.sourceClientJar,
            this.backupCreated,
            this.backupLauncherProfiles,
            this.atomicVersionDirectoryWrite,
            this.atomicLauncherProfilesWrite,
            this.transactionId,
            this.transactionReport
        );
    }
}
