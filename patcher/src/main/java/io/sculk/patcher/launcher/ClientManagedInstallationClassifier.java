package io.sculk.patcher.launcher;

import io.sculk.patcher.io.SHA256Hasher;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.json.JSONParser;
import io.sculk.patcher.json.JSONValue;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

public final class ClientManagedInstallationClassifier {
    private static final String CLIENT_TARGET = "client";
    private static final int OWNERSHIP_SCHEMA_VERSION = 1;

    private final WorkspacePathValidator pathValidator;
    private final SHA256Hasher sha256Hasher;

    public ClientManagedInstallationClassifier(final WorkspacePathValidator pathValidator) {
        this(pathValidator, new SHA256Hasher());
    }

    ClientManagedInstallationClassifier(
        final WorkspacePathValidator pathValidator,
        final SHA256Hasher sha256Hasher
    ) {
        this.pathValidator = pathValidator;
        this.sha256Hasher = sha256Hasher;
    }

    public Result classify(
        final Path minecraftDirectory,
        final String version,
        final String sourceVersion,
        final Optional<String> expectedClientJarSHA256
    ) {
        LauncherProfilePlanner.validateVersionId(version);
        LauncherProfilePlanner.validateVersionId(sourceVersion);
        Optional<String> expectedHash = expectedClientJarSHA256 == null
            ? Optional.empty()
            : expectedClientJarSHA256;
        expectedHash.ifPresent(hash -> {
            if (!hash.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("Expected client jar SHA-256 is invalid");
            }
        });

        Path root = minecraftDirectory.toAbsolutePath().normalize();
        String currentVersionID = SculkLauncherVersionIDs.versionId(version, sourceVersion);
        List<String> candidateVersionIDs = candidateVersionIDs(version, sourceVersion);
        List<VersionEvidence> versions = candidateVersionIDs.stream()
            .map(versionID -> this.inspectVersion(root, version, sourceVersion, versionID, expectedHash))
            .filter(VersionEvidence::present)
            .toList();
        ProfileInspection profiles = this.inspectProfiles(
            root,
            version,
            sourceVersion,
            currentVersionID,
            candidateVersionIDs,
            versions
        );

        List<Path> presentVersionDirectories = versions.stream()
            .map(VersionEvidence::directory)
            .toList();
        List<Path> managedVersionDirectories = versions.stream()
            .filter(VersionEvidence::managed)
            .map(VersionEvidence::directory)
            .toList();
        List<String> relevantProfileKeys = profiles.evidence().stream()
            .map(ProfileEvidence::key)
            .toList();
        Optional<String> managedProfileKey = profiles.evidence().size() == 1
            && profiles.evidence().getFirst().managed()
            ? Optional.of(profiles.evidence().getFirst().key())
            : Optional.empty();

        boolean ambiguous = profiles.malformed()
            || versions.stream().anyMatch(value -> value.kind() == EvidenceKind.AMBIGUOUS)
            || profiles.evidence().stream().anyMatch(value -> value.kind() == EvidenceKind.AMBIGUOUS)
            || versions.size() > 1
            || profiles.evidence().size() > 1;
        boolean userOwned = versions.stream().anyMatch(value -> value.kind() == EvidenceKind.USER_OWNED)
            || profiles.evidence().stream().anyMatch(value -> value.kind() == EvidenceKind.USER_OWNED);
        boolean managed = !managedVersionDirectories.isEmpty() || managedProfileKey.isPresent();

        Status status;
        String detail;
        Optional<String> publicationID = Optional.empty();
        boolean exactRuntime = false;
        boolean currentVersionManaged = false;
        boolean currentProfileManaged = false;
        if (ambiguous || (userOwned && managed)) {
            status = Status.AMBIGUOUS;
            detail = "client destination contains conflicting or partially managed state";
        } else if (userOwned) {
            status = Status.USER_OWNED;
            detail = "client destination collision has no strong Sculk ownership identity";
        } else if (!managed) {
            status = Status.MISSING;
            detail = "managed client installation is absent";
        } else {
            Optional<VersionEvidence> currentVersion = versions.stream()
                .filter(value -> value.versionID().equals(currentVersionID))
                .findFirst();
            Optional<ProfileEvidence> currentProfile = profiles.evidence().stream()
                .filter(value -> value.key().equals(currentVersionID))
                .findFirst();
            currentVersionManaged = currentVersion.filter(VersionEvidence::managed).isPresent();
            currentProfileManaged = currentProfile.filter(ProfileEvidence::managed).isPresent();
            boolean exactPublication = currentVersion
                .filter(value -> value.kind() == EvidenceKind.MANAGED)
                .flatMap(VersionEvidence::publicationID)
                .flatMap(versionPublication -> currentProfile
                    .filter(value -> value.kind() == EvidenceKind.MANAGED)
                    .flatMap(ProfileEvidence::publicationID)
                    .filter(versionPublication::equals))
                .isPresent();
            exactRuntime = currentVersion.map(VersionEvidence::exactRuntime).orElse(false);
            if (exactPublication && exactRuntime && versions.size() == 1 && profiles.evidence().size() == 1) {
                status = Status.STRONGLY_MANAGED;
                publicationID = currentVersion.flatMap(VersionEvidence::publicationID);
                detail = "version, source, target, publication, profile linkage, and runtime hash are exact";
            } else {
                status = Status.STALE_MANAGED;
                publicationID = currentVersion.flatMap(VersionEvidence::publicationID);
                detail = "strong Sculk ownership exists but the managed client state is incomplete or stale";
            }
        }

        Path currentVersionDirectory = this.pathValidator.resolveInside(
            root,
            Path.of("versions", currentVersionID)
        );
        Path launcherProfiles = this.pathValidator.resolveInside(root, Path.of("launcher_profiles.json"));
        return new Result(
            status,
            currentVersionID,
            currentVersionDirectory,
            launcherProfiles,
            presentVersionDirectories,
            managedVersionDirectories,
            relevantProfileKeys,
            managedProfileKey,
            publicationID,
            exactRuntime,
            currentVersionManaged,
            currentProfileManaged,
            detail
        );
    }

    private VersionEvidence inspectVersion(
        final Path root,
        final String version,
        final String sourceVersion,
        final String versionID,
        final Optional<String> expectedHash
    ) {
        Path directory = this.pathValidator.resolveInside(root, Path.of("versions", versionID));
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
            return VersionEvidence.missing(versionID, directory);
        }
        if (!safeDirectory(directory)) {
            return new VersionEvidence(versionID, directory, true, EvidenceKind.AMBIGUOUS, Optional.empty(), false);
        }
        Path versionJson = this.pathValidator.resolveInside(directory, Path.of(versionID + ".json"));
        Path clientJar = this.pathValidator.resolveInside(directory, Path.of(versionID + ".jar"));
        if (!safeRegularFile(versionJson)) {
            return new VersionEvidence(versionID, directory, true, EvidenceKind.USER_OWNED, Optional.empty(), false);
        }

        try {
            JSONValue.JSONObject value = JSONParser.parse(Files.readString(versionJson)).asObject();
            Optional<JSONValue> sculkValue = value.optional("sculk");
            if (sculkValue.isEmpty()) {
                return new VersionEvidence(versionID, directory, true, EvidenceKind.USER_OWNED, Optional.empty(), false);
            }
            JSONValue.JSONObject sculk = sculkValue.orElseThrow().asObject();
            String declaredHash = sculk.requiredString("sha256");
            if (!versionID.equals(value.requiredString("id"))
                || !versionID.equals(value.requiredString("jar"))
                || !CLIENT_TARGET.equals(sculk.requiredString("target"))
                || !declaredHash.matches("[0-9a-f]{64}")) {
                return new VersionEvidence(versionID, directory, true, EvidenceKind.AMBIGUOUS, Optional.empty(), false);
            }

            boolean anyNewMarker = Set.of("schemaVersion", "version", "sourceVersion", "versionId", "publicationId")
                .stream()
                .anyMatch(key -> sculk.optional(key).isPresent());
            Optional<String> publicationID = Optional.empty();
            boolean sourceCurrent;
            if (anyNewMarker) {
                String markerSourceVersion = sculk.requiredString("sourceVersion");
                if (sculk.requiredLong("schemaVersion") != OWNERSHIP_SCHEMA_VERSION
                    || !version.equals(sculk.requiredString("version"))
                    || !versionID.equals(sculk.requiredString("versionId"))
                    || !markerSourceVersion.equals(value.requiredString("inheritsFrom"))) {
                    return new VersionEvidence(versionID, directory, true, EvidenceKind.AMBIGUOUS, Optional.empty(), false);
                }
                String candidatePublicationID = sculk.requiredString("publicationId");
                if (candidatePublicationID.isBlank()) {
                    return new VersionEvidence(versionID, directory, true, EvidenceKind.AMBIGUOUS, Optional.empty(), false);
                }
                publicationID = Optional.of(candidatePublicationID);
                sourceCurrent = sourceVersion.equals(markerSourceVersion);
            } else {
                sourceCurrent = sourceVersion.equals(value.requiredString("inheritsFrom"));
                if (!sourceCurrent) {
                    return new VersionEvidence(versionID, directory, true, EvidenceKind.AMBIGUOUS, Optional.empty(), false);
                }
            }

            if (!safeRegularFile(clientJar)) {
                return new VersionEvidence(
                    versionID,
                    directory,
                    true,
                    publicationID.isPresent() ? EvidenceKind.STALE_MANAGED : EvidenceKind.AMBIGUOUS,
                    publicationID,
                    false
                );
            }
            String actualHash = this.sha256Hasher.sha256(clientJar);
            if (!declaredHash.equals(actualHash)) {
                return new VersionEvidence(
                    versionID,
                    directory,
                    true,
                    publicationID.isPresent() ? EvidenceKind.STALE_MANAGED : EvidenceKind.AMBIGUOUS,
                    publicationID,
                    false
                );
            }
            boolean exactRuntime = expectedHash.map(actualHash::equals).orElse(true);
            return new VersionEvidence(
                versionID,
                directory,
                true,
                publicationID.isEmpty()
                    ? EvidenceKind.LEGACY_MANAGED
                    : sourceCurrent ? EvidenceKind.MANAGED : EvidenceKind.STALE_MANAGED,
                publicationID,
                exactRuntime
            );
        } catch (IOException | RuntimeException exception) {
            return new VersionEvidence(versionID, directory, true, EvidenceKind.AMBIGUOUS, Optional.empty(), false);
        }
    }

    private ProfileInspection inspectProfiles(
        final Path root,
        final String version,
        final String sourceVersion,
        final String currentVersionID,
        final List<String> candidateVersionIDs,
        final List<VersionEvidence> versions
    ) {
        Path launcherProfiles = this.pathValidator.resolveInside(root, Path.of("launcher_profiles.json"));
        if (!Files.exists(launcherProfiles, LinkOption.NOFOLLOW_LINKS)) {
            return new ProfileInspection(false, List.of());
        }
        if (!safeRegularFile(launcherProfiles)) {
            return new ProfileInspection(true, List.of());
        }

        Set<String> expectedNames = new LinkedHashSet<>();
        expectedNames.add(SculkLauncherVersionIDs.profileName(version, sourceVersion));
        expectedNames.add(SculkLauncherVersionIDs.legacyProfileName(version));
        expectedNames.add(SculkLauncherVersionIDs.legacyProfileName(sourceVersion));
        try {
            JSONValue.JSONObject profiles = JSONParser.parse(Files.readString(launcherProfiles))
                .asObject()
                .requiredObject("profiles");
            List<ProfileEvidence> evidence = new ArrayList<>();
            for (var entry : profiles.values().entrySet()) {
                if (!(entry.getValue() instanceof JSONValue.JSONObject profile)) {
                    if (candidateVersionIDs.contains(entry.getKey())) {
                        evidence.add(new ProfileEvidence(entry.getKey(), EvidenceKind.AMBIGUOUS, Optional.empty()));
                    }
                    continue;
                }
                Optional<String> name = optionalString(profile, "name");
                Optional<String> lastVersionID = optionalString(profile, "lastVersionId");
                boolean hasSculk = profile.optional("sculk").isPresent();
                boolean relevant = candidateVersionIDs.contains(entry.getKey())
                    || name.filter(expectedNames::contains).isPresent()
                    || lastVersionID.filter(candidateVersionIDs::contains).isPresent()
                    || hasSculk && markerMayMatch(profile, version, currentVersionID);
                if (!relevant) {
                    continue;
                }

                if (hasSculk) {
                    try {
                        JSONValue.JSONObject sculk = profile.requiredObject("sculk");
                        String markerVersionID = sculk.requiredString("versionId");
                        String publicationID = sculk.requiredString("publicationId");
                        String markerSourceVersion = sculk.requiredString("sourceVersion");
                        boolean managedIdentity = sculk.requiredLong("schemaVersion") == OWNERSHIP_SCHEMA_VERSION
                            && CLIENT_TARGET.equals(sculk.requiredString("target"))
                            && version.equals(sculk.requiredString("version"))
                            && currentVersionID.equals(markerVersionID)
                            && currentVersionID.equals(entry.getKey())
                            && currentVersionID.equals(lastVersionID.orElse(""))
                            && expectedNames.contains(name.orElse(""))
                            && !publicationID.isBlank();
                        boolean exact = managedIdentity && sourceVersion.equals(markerSourceVersion);
                        evidence.add(new ProfileEvidence(
                            entry.getKey(),
                            exact
                                ? EvidenceKind.MANAGED
                                : managedIdentity ? EvidenceKind.STALE_MANAGED : EvidenceKind.AMBIGUOUS,
                            managedIdentity ? Optional.of(publicationID) : Optional.empty()
                        ));
                    } catch (RuntimeException exception) {
                        evidence.add(new ProfileEvidence(entry.getKey(), EvidenceKind.AMBIGUOUS, Optional.empty()));
                    }
                    continue;
                }

                Optional<VersionEvidence> linkedVersion = lastVersionID.flatMap(candidate -> versions.stream()
                    .filter(value -> value.versionID().equals(candidate) && value.managed())
                    .findFirst());
                boolean legacyManaged = linkedVersion.isPresent() && name.filter(expectedNames::contains).isPresent();
                evidence.add(new ProfileEvidence(
                    entry.getKey(),
                    legacyManaged ? EvidenceKind.LEGACY_MANAGED : EvidenceKind.USER_OWNED,
                    Optional.empty()
                ));
            }
            return new ProfileInspection(false, List.copyOf(evidence));
        } catch (IOException | RuntimeException exception) {
            return new ProfileInspection(true, List.of());
        }
    }

    private static Optional<String> optionalString(
        final JSONValue.JSONObject value,
        final String key
    ) {
        try {
            return value.optional(key).map(JSONValue::asString);
        } catch (RuntimeException exception) {
            return Optional.empty();
        }
    }

    private static boolean markerMayMatch(
        final JSONValue.JSONObject profile,
        final String version,
        final String currentVersionID
    ) {
        try {
            JSONValue.JSONObject sculk = profile.requiredObject("sculk");
            if (!CLIENT_TARGET.equals(sculk.requiredString("target"))
                || !version.equals(sculk.requiredString("version"))) {
                return false;
            }
            String markerVersionID = sculk.requiredString("versionId");
            return currentVersionID.equals(markerVersionID)
                || !markerVersionID.equals(SculkLauncherVersionIDs.versionId(
                    version, sculk.requiredString("sourceVersion")));
        } catch (RuntimeException exception) {
            return true;
        }
    }

    private static List<String> candidateVersionIDs(final String version, final String sourceVersion) {
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        ids.add(SculkLauncherVersionIDs.versionId(version, sourceVersion));
        ids.add(SculkLauncherVersionIDs.legacyVersionId(version));
        ids.add(SculkLauncherVersionIDs.legacyVersionId(sourceVersion));
        return List.copyOf(ids);
    }

    private static boolean safeDirectory(final Path path) {
        return safeType(path, true);
    }

    private static boolean safeRegularFile(final Path path) {
        return safeType(path, false);
    }

    private static boolean safeType(final Path path, final boolean directory) {
        try {
            BasicFileAttributes attributes = Files.readAttributes(
                path,
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            return !attributes.isSymbolicLink()
                && !attributes.isOther()
                && (directory ? attributes.isDirectory() : attributes.isRegularFile());
        } catch (IOException exception) {
            return false;
        }
    }

    public enum Status {
        STRONGLY_MANAGED,
        STALE_MANAGED,
        USER_OWNED,
        AMBIGUOUS,
        MISSING
    }

    public record Result(
        Status status,
        String versionID,
        Path currentVersionDirectory,
        Path launcherProfiles,
        List<Path> presentVersionDirectories,
        List<Path> managedVersionDirectories,
        List<String> relevantProfileKeys,
        Optional<String> managedProfileKey,
        Optional<String> publicationID,
        boolean exactRuntime,
        boolean currentVersionManaged,
        boolean currentProfileManaged,
        String detail
    ) {
        public Result {
            presentVersionDirectories = List.copyOf(presentVersionDirectories);
            managedVersionDirectories = List.copyOf(managedVersionDirectories);
            relevantProfileKeys = List.copyOf(relevantProfileKeys);
        }

        public boolean versionPresent() {
            return !this.presentVersionDirectories.isEmpty();
        }

        public boolean profilePresent() {
            return !this.relevantProfileKeys.isEmpty();
        }
    }

    private enum EvidenceKind {
        MANAGED,
        LEGACY_MANAGED,
        STALE_MANAGED,
        USER_OWNED,
        AMBIGUOUS;

        private boolean managed() {
            return this == MANAGED || this == LEGACY_MANAGED || this == STALE_MANAGED;
        }
    }

    private record VersionEvidence(
        String versionID,
        Path directory,
        boolean present,
        EvidenceKind kind,
        Optional<String> publicationID,
        boolean exactRuntime
    ) {
        private static VersionEvidence missing(final String versionID, final Path directory) {
            return new VersionEvidence(versionID, directory, false, EvidenceKind.USER_OWNED, Optional.empty(), false);
        }

        private boolean managed() {
            return this.kind.managed();
        }
    }

    private record ProfileEvidence(
        String key,
        EvidenceKind kind,
        Optional<String> publicationID
    ) {
        private boolean managed() {
            return this.kind.managed();
        }
    }

    private record ProfileInspection(boolean malformed, List<ProfileEvidence> evidence) {
    }
}
