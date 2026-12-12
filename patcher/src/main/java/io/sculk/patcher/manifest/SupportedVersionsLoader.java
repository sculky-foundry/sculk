package io.sculk.patcher.manifest;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeComponent;
import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.SculkBuildVersion;
import io.sculk.patcher.json.JSONParser;
import io.sculk.patcher.json.JSONValue;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.Set;

public final class SupportedVersionsLoader {
    private static final Set<String> ROOT_FIELDS = Set.of("schemaVersion", "versions");
    private static final Set<String> VERSION_FIELDS = Set.of(
        "id",
        "minecraftVersionPattern",
        "officialSourceVersion",
        "releaseOnly",
        "sculkVersion",
        "installerStatus",
        "installerDescription",
        "targets",
        "targetCompositions"
    );
    private static final Set<String> COMPONENT_FIELDS = Set.of("component", "patchSet");

    public SupportedVersions load(final Path manifestPath) {
        try {
            JSONValue.JSONObject root = JSONParser.parse(Files.readString(manifestPath)).asObject();
            root.requireOnlyFields(ROOT_FIELDS, "$");
            long schemaVersion = root.requiredLong("schemaVersion");
            if (schemaVersion != 1L) {
                throw new PatcherException("Unsupported supported-versions schema: " + schemaVersion);
            }

            List<SupportedVersion> versions = root.requiredArray("versions").values().stream()
                .map(JSONValue::asObject)
                .map(this::readSupportedVersion)
                .toList();
            SupportedVersions catalog = new SupportedVersions(versions);
            SupportedVersionsPolicyVerifier.verify(catalog);
            return catalog;
        } catch (IOException exception) {
            throw failed(manifestPath, exception);
        } catch (RuntimeException exception) {
            throw failed(manifestPath, exception);
        }
    }

    private SupportedVersion readSupportedVersion(final JSONValue.JSONObject object) {
        object.requireOnlyFields(VERSION_FIELDS, "$.versions[]");
        String id = object.requiredString("id");
        String declaredSculkVersion = object.requiredString("sculkVersion");
        if (!SculkBuildVersion.current().equals(declaredSculkVersion)) {
            throw new PatcherException(
                "Supported version "
                    + id
                    + " declares Sculk "
                    + declaredSculkVersion
                    + " but this build is "
                    + SculkBuildVersion.current()
            );
        }
        Pattern pattern = Pattern.compile(object.requiredString("minecraftVersionPattern"));
        String officialSourceVersion = object.optional("officialSourceVersion")
            .map(JSONValue::asString)
            .orElse(id);
        boolean releaseOnly = object.optionalBoolean("releaseOnly", true);
        InstallerStatus installerStatus = InstallerStatus.parse(object.requiredString("installerStatus"));
        String installerDescription = object.requiredString("installerDescription");
        if (installerDescription.isBlank()) {
            throw new PatcherException("Supported version " + id + " has a blank installerDescription");
        }

        EnumSet<RuntimeTarget> targets = EnumSet.noneOf(RuntimeTarget.class);
        for (JSONValue target : object.requiredArray("targets").values()) {
            targets.add(RuntimeTarget.parse(target.asString()));
        }
        if (targets.isEmpty()) {
            throw new PatcherException("Supported version " + id + " must declare at least one target");
        }

        Map<RuntimeTarget, List<SupportedVersion.ComponentPatchSet>> compositions = new EnumMap<>(RuntimeTarget.class);
        JSONValue.JSONObject compositionObject = object.requiredObject("targetCompositions");
        for (String targetName : compositionObject.values().keySet()) {
            RuntimeTarget declaredTarget = RuntimeTarget.parse(targetName);
            if (!targets.contains(declaredTarget)) {
                throw new PatcherException(
                    "Supported version "
                        + id
                        + " declares a composition for undeclared target "
                        + targetName
                );
            }
        }

        for (RuntimeTarget target : targets) {
            JSONValue.JSONArray entries = compositionObject.optional(target.id())
                .orElseThrow(() -> new PatcherException("Supported version " + id + " is missing targetCompositions entry for " + target.id()))
                .asArray();
            List<SupportedVersion.ComponentPatchSet> componentPatchSets = new ArrayList<>();
            EnumSet<RuntimeComponent> seen = EnumSet.noneOf(RuntimeComponent.class);
            for (JSONValue value : entries.values()) {
                JSONValue.JSONObject entry = value.asObject();
                entry.requireOnlyFields(COMPONENT_FIELDS, "$.versions[].targetCompositions." + target.id() + "[]");
                RuntimeComponent component = RuntimeComponent.parse(entry.requiredString("component"));
                if (component.target() != target) {
                    throw new PatcherException(
                        "Supported version " + id + " assigns component " + component.id() + " to target " + target.id()
                    );
                }
                if (!seen.add(component)) {
                    throw new PatcherException("Supported version " + id + " repeats component " + component.id());
                }
                componentPatchSets.add(new SupportedVersion.ComponentPatchSet(
                    component,
                    Path.of(entry.requiredString("patchSet"))
                ));
            }
            List<RuntimeComponent> required = RuntimeComponent.requiredFor(target);
            if (!seen.equals(EnumSet.copyOf(required))) {
                throw new PatcherException(
                    "Supported version " + id + " " + target.id() + " composition must be "
                        + required.stream().map(RuntimeComponent::id).toList()
                        + ", found "
                        + seen.stream().map(RuntimeComponent::id).toList()
                );
            }
            compositions.put(target, List.copyOf(componentPatchSets));
        }

        return new SupportedVersion(
            id,
            pattern,
            officialSourceVersion,
            releaseOnly,
            installerStatus,
            installerDescription,
            targets,
            compositions
        );
    }

    private static PatcherException failed(final Path manifestPath, final RuntimeException exception) {
        if (exception instanceof PatcherException patcherException
            && patcherException.getMessage() != null
            && patcherException.getMessage().startsWith("Failed to read supported versions from ")) {
            return patcherException;
        }

        return new PatcherException(
            "Failed to read supported versions from " + manifestPath
                + " (" + exception.getClass().getSimpleName() + ": " + exception.getMessage() + ")",
            exception
        );
    }

    private static PatcherException failed(final Path manifestPath, final IOException exception) {
        return new PatcherException(
            "Failed to read supported versions from " + manifestPath
                + " (" + exception.getClass().getSimpleName() + ": " + exception.getMessage() + ")",
            exception
        );
    }
}
