package io.sculk.patcher.launcher;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.json.JSONParser;
import io.sculk.patcher.json.JSONValue;
import io.sculk.patcher.json.JSONWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

final class LauncherProfileService {
    private static final String ABSENT_PROFILE_HASH = "absent";

    ProfileSnapshot readSnapshot(final Path launcherProfiles) {
        try {
            if (!Files.isRegularFile(launcherProfiles)) {
                return new ProfileSnapshot(false, new byte[0], ABSENT_PROFILE_HASH, 0L, null);
            }
            byte[] bytes = Files.readAllBytes(launcherProfiles);
            JSONParser.parse(new String(bytes, StandardCharsets.UTF_8)).asObject();
            return new ProfileSnapshot(
                true,
                bytes,
                sha256(bytes),
                bytes.length,
                Files.getLastModifiedTime(launcherProfiles)
            );
        } catch (IOException | RuntimeException exception) {
            throw new PatcherException(
                "Failed to read launcher profile transaction source: " + launcherProfiles,
                exception
            );
        }
    }

    ProfileDocument updatedProfiles(
        final ProfileSnapshot sourceProfile,
        final LauncherProfilePlan plan,
        final String sourceVersion,
        final String publicationID,
        final Optional<String> managedProfileKey
    ) {
        JSONValue.JSONObject root = this.parseLauncherProfiles(sourceProfile);
        JSONValue.JSONObject updated = this.updatedLauncherProfiles(
            root,
            plan.profileName(),
            plan.version(),
            sourceVersion,
            plan.plannedProfileIcon(),
            publicationID,
            managedProfileKey
        );
        String json = JSONWriter.write(updated);
        return new ProfileDocument(
            json,
            sha256(json.getBytes(StandardCharsets.UTF_8))
        );
    }

    ProfileDocument orderedProfiles(
        final ProfileDocument document,
        final List<String> verifiedProfileKeys,
        final Instant newestTimestamp
    ) {
        var root = JSONParser.parse(document.json()).asObject();
        Map<String, JSONValue> profiles = new LinkedHashMap<>(root.requiredObject("profiles").values());
        Instant orderingTime = newestTimestamp.truncatedTo(ChronoUnit.SECONDS);
        for (int index = 0; index < verifiedProfileKeys.size(); index++) {
            String key = verifiedProfileKeys.get(index);
            Map<String, JSONValue> values = new LinkedHashMap<>(profiles.get(key).asObject().values());
            values.put("lastUsed", new JSONValue.JSONString(orderingTime.minusSeconds(index).toString()));
            profiles.put(key, new JSONValue.JSONObject(values));
        }
        Map<String, JSONValue> values = new LinkedHashMap<>(root.values());
        values.put("profiles", new JSONValue.JSONObject(profiles));
        Map<String, JSONValue> settings = new LinkedHashMap<>(root.optional("settings")
            .map(JSONValue::asObject).map(JSONValue.JSONObject::values).orElse(Map.of()));
        settings.put("profileSorting", new JSONValue.JSONString("ByLastPlayed"));
        values.put("settings", new JSONValue.JSONObject(settings));
        String json = JSONWriter.write(new JSONValue.JSONObject(values));
        return new ProfileDocument(json, sha256(json.getBytes(StandardCharsets.UTF_8)));
    }

    String versionJson(
        final String minecraftVersion,
        final String sourceVersion,
        final String clientJarSHA256,
        final String publicationID
    ) {
        String versionId = SculkLauncherVersionIDs.versionId(minecraftVersion, sourceVersion);
        Map<String, JSONValue> values = new LinkedHashMap<>();
        values.put("id", new JSONValue.JSONString(versionId));
        values.put("inheritsFrom", new JSONValue.JSONString(sourceVersion));
        values.put("jar", new JSONValue.JSONString(versionId));
        values.put(
            "type",
            new JSONValue.JSONString(SculkLauncherVersionIDs.launcherVersionType(sourceVersion))
        );
        values.put("complianceLevel", new JSONValue.JSONNumber("1"));
        values.put("mainClass", new JSONValue.JSONString("net.minecraft.client.main.Main"));
        Map<String, JSONValue> sculk = new LinkedHashMap<>();
        sculk.put("schemaVersion", new JSONValue.JSONNumber("1"));
        sculk.put("target", new JSONValue.JSONString("client"));
        sculk.put("version", new JSONValue.JSONString(minecraftVersion));
        sculk.put("sourceVersion", new JSONValue.JSONString(sourceVersion));
        sculk.put("versionId", new JSONValue.JSONString(versionId));
        sculk.put("publicationId", new JSONValue.JSONString(publicationID));
        sculk.put("sha256", new JSONValue.JSONString(clientJarSHA256));
        values.put("sculk", new JSONValue.JSONObject(sculk));
        return JSONWriter.write(new JSONValue.JSONObject(values));
    }

    void validateVersionJson(
        final Path path,
        final LauncherProfilePlan plan,
        final String sourceVersion,
        final String clientJarSHA256,
        final String publicationID
    ) throws IOException {
        this.validateVersionJson(
            Files.readString(path),
            path.toString(),
            plan,
            sourceVersion,
            clientJarSHA256,
            publicationID
        );
    }

    void validateVersionJson(
        final String json,
        final String description,
        final LauncherProfilePlan plan,
        final String sourceVersion,
        final String clientJarSHA256,
        final String publicationID
    ) {
        JSONValue.JSONObject version = JSONParser.parse(json).asObject();
        String expectedVersionId = SculkLauncherVersionIDs.versionId(plan.version(), sourceVersion);
        JSONValue.JSONObject sculk = version.requiredObject("sculk");
        if (!expectedVersionId.equals(version.requiredString("id"))
            || !sourceVersion.equals(version.requiredString("inheritsFrom"))
            || !expectedVersionId.equals(version.requiredString("jar"))
            || sculk.requiredLong("schemaVersion") != 1L
            || !"client".equals(sculk.requiredString("target"))
            || !plan.version().equals(sculk.requiredString("version"))
            || !sourceVersion.equals(sculk.requiredString("sourceVersion"))
            || !expectedVersionId.equals(sculk.requiredString("versionId"))
            || !publicationID.equals(sculk.requiredString("publicationId"))
            || !clientJarSHA256.equals(sculk.requiredString("sha256"))) {
            throw new PatcherException("Sculk version JSON identity validation failed: " + description);
        }
    }

    void validateUpdatedProfiles(
        final Path path,
        final LauncherProfilePlan plan,
        final String sourceVersion,
        final String publicationID
    ) throws IOException {
        this.validateUpdatedProfiles(
            Files.readString(path),
            path.toString(),
            plan,
            sourceVersion,
            publicationID
        );
    }

    void validateUpdatedProfiles(
        final String json,
        final String description,
        final LauncherProfilePlan plan,
        final String sourceVersion,
        final String publicationID
    ) {
        JSONValue.JSONObject root = JSONParser.parse(json).asObject();
        String versionId = SculkLauncherVersionIDs.versionId(plan.version(), sourceVersion);
        JSONValue.JSONObject profile = root.requiredObject("profiles").requiredObject(versionId);
        JSONValue.JSONObject sculk = profile.requiredObject("sculk");
        if (!versionId.equals(profile.requiredString("lastVersionId"))
            || !plan.profileName().equals(profile.requiredString("name"))
            || sculk.requiredLong("schemaVersion") != 1L
            || !"client".equals(sculk.requiredString("target"))
            || !plan.version().equals(sculk.requiredString("version"))
            || !sourceVersion.equals(sculk.requiredString("sourceVersion"))
            || !versionId.equals(sculk.requiredString("versionId"))
            || !publicationID.equals(sculk.requiredString("publicationId"))) {
            throw new PatcherException(
                "Sculk launcher profile identity validation failed: " + description
            );
        }
    }

    void requireUnchanged(final Path launcherProfiles, final ProfileSnapshot expected) {
        ProfileSnapshot current = this.readSnapshot(launcherProfiles);
        if (current.exists() != expected.exists()
            || !current.sha256().equals(expected.sha256())
            || current.size() != expected.size()) {
            throw new PatcherException(
                "launcher_profiles.json changed during Sculk installation; transaction aborted"
            );
        }
    }

    String contentSHA256(final byte[] bytes) {
        return sha256(bytes);
    }

    private JSONValue.JSONObject parseLauncherProfiles(final ProfileSnapshot sourceProfile) {
        if (!sourceProfile.exists()) {
            return new JSONValue.JSONObject(
                Map.of("profiles", new JSONValue.JSONObject(Map.of()))
            );
        }
        return JSONParser.parse(
            new String(sourceProfile.bytes(), StandardCharsets.UTF_8)
        ).asObject();
    }

    private JSONValue.JSONObject updatedLauncherProfiles(
        final JSONValue.JSONObject root,
        final String profileName,
        final String minecraftVersion,
        final String sourceVersion,
        final Optional<io.sculk.patcher.assets.AssetResource> profileIcon,
        final String publicationID,
        final Optional<String> managedProfileKey
    ) {
        Map<String, JSONValue> rootValues = new LinkedHashMap<>(root.values());
        JSONValue.JSONObject profiles = root.optional("profiles")
            .map(JSONValue::asObject)
            .orElseGet(() -> new JSONValue.JSONObject(Map.of()));
        Map<String, JSONValue> profileValues = new LinkedHashMap<>(profiles.values());
        String versionId = SculkLauncherVersionIDs.versionId(minecraftVersion, sourceVersion);
        JSONValue.JSONObject existingProfile = managedProfileKey
            .flatMap(profiles::optional)
            .map(JSONValue::asObject)
            .orElseGet(() -> new JSONValue.JSONObject(Map.of()));

        Map<String, JSONValue> sculkProfile = new LinkedHashMap<>(existingProfile.values());
        sculkProfile.remove("javaDir");
        sculkProfile.put("name", new JSONValue.JSONString(profileName));
        sculkProfile.put("type", new JSONValue.JSONString("custom"));
        sculkProfile.put("lastVersionId", new JSONValue.JSONString(versionId));
        Map<String, JSONValue> ownership = new LinkedHashMap<>();
        ownership.put("schemaVersion", new JSONValue.JSONNumber("1"));
        ownership.put("target", new JSONValue.JSONString("client"));
        ownership.put("version", new JSONValue.JSONString(minecraftVersion));
        ownership.put("sourceVersion", new JSONValue.JSONString(sourceVersion));
        ownership.put("versionId", new JSONValue.JSONString(versionId));
        ownership.put("publicationId", new JSONValue.JSONString(publicationID));
        sculkProfile.put("sculk", new JSONValue.JSONObject(ownership));
        profileIcon.ifPresent(icon -> sculkProfile.put(
            "icon",
            new JSONValue.JSONString(encodedProfileIcon(icon))
        ));
        managedProfileKey.filter(key -> !versionId.equals(key)).ifPresent(profileValues::remove);
        profileValues.put(versionId, new JSONValue.JSONObject(sculkProfile));
        rootValues.put("profiles", new JSONValue.JSONObject(profileValues));
        if (SculkLauncherVersionIDs.previewSource(sourceVersion)) {
            Map<String, JSONValue> settings = new LinkedHashMap<>(root.optional("settings")
                .map(JSONValue::asObject)
                .map(JSONValue.JSONObject::values)
                .orElse(Map.of()));
            settings.put("enableSnapshots", new JSONValue.JSONBoolean(true));
            rootValues.put("settings", new JSONValue.JSONObject(settings));
        }
        return new JSONValue.JSONObject(rootValues);
    }

    private static String encodedProfileIcon(final io.sculk.patcher.assets.AssetResource icon) {
        return "data:image/png;base64," + Base64.getEncoder().encodeToString(icon.bytes());
    }

    private static String sha256(final byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is required by the Java runtime", exception);
        }
    }

    record ProfileDocument(String json, String sha256) {
    }

    record ProfileSnapshot(
        boolean exists,
        byte[] bytes,
        String sha256,
        long size,
        FileTime modifiedTime
    ) {
        ProfileSnapshot {
            bytes = bytes.clone();
        }

        @Override
        public byte[] bytes() {
            return this.bytes.clone();
        }
    }
}
