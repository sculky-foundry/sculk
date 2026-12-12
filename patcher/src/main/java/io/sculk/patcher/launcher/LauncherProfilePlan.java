package io.sculk.patcher.launcher;

import java.nio.file.Path;
import java.util.Optional;

public record LauncherProfilePlan(
    String version,
    Path minecraftDirectory,
    Path versionDirectory,
    Path clientJar,
    Path versionJson,
    Path launcherProfilesJson,
    Optional<io.sculk.patcher.assets.AssetResource> plannedProfileIcon,
    String profileName,
    boolean existingProfile,
    boolean existingVersionDirectory,
    Decision decision
) {
    public String describe() {
        return """
            Sculk launcher profile dry run
            version=%s
            minecraftDirectory=%s
            versionDirectory=%s
            clientJar=%s
            versionJson=%s
            launcherProfilesJson=%s
            plannedProfileIcon=%s
            profileIconWritten=false
            profileName=%s
            existingProfile=%s
            existingVersionDirectory=%s
            decision=%s
            writes=false
            """.formatted(
            this.version,
            this.minecraftDirectory,
            this.versionDirectory,
            this.clientJar,
            this.versionJson,
            this.launcherProfilesJson,
            this.plannedProfileIcon.map(Object::toString).orElse("none"),
            this.profileName,
            this.existingProfile,
            this.existingVersionDirectory,
            this.decision.id()
        );
    }

    public enum Decision {
        INSTALL("install"),
        REINSTALL("reinstall"),
        REPAIR("repair"),
        SKIP("skip"),
        BLOCKED("blocked");

        private final String id;

        Decision(final String id) {
            this.id = id;
        }

        public String id() {
            return this.id;
        }
    }
}
