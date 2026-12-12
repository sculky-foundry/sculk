package io.sculk.patcher.patch;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.json.JSONValue;
import io.sculk.patcher.release.MinecraftSourceChannel;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

final class PatchPlanResolver {
    private final WorkspacePathValidator pathValidator;

    PatchPlanResolver(final WorkspacePathValidator pathValidator) {
        this.pathValidator = pathValidator;
    }

    List<ResolvedStep> resolve(
        final Path workspace,
        final Path patchSetRoot,
        final JSONValue.JSONObject root,
        final PatchSetHeader header,
        final Function<Path, JSONValue.JSONObject> templateLoader
    ) {
        List<ResolvedStep> resolved = new ArrayList<>();
        Optional<JSONValue> inherited = root.optional("inherits");
        if (inherited.isPresent()) {
            Path inheritPath = Path.of(inherited.orElseThrow().asString());
            if (inheritPath.isAbsolute()) {
                throw new PatcherException("Patch-set inheritance path must be relative: " + inheritPath);
            }

            Path templatePath = this.pathValidator.resolveInside(workspace, inheritPath);
            Path templateDirectory = templatePath.getParent();
            String inheritOrigin = inheritPath.toString().replace('\\', '/');
            JSONValue.JSONObject templateRoot = templateLoader.apply(templatePath);
            Map<String, JSONValue.JSONObject> stepObjects = new LinkedHashMap<>();
            for (JSONValue value : templateRoot.requiredArray("steps").values()) {
                JSONValue.JSONObject step = value.asObject();
                String stepId = step.requiredString("id");
                if (stepObjects.putIfAbsent(stepId, step) != null) {
                    throw new PatcherException(
                        "Duplicate inherited patch step id in " + inheritPath + ": " + stepId
                    );
                }
            }

            Set<String> overriddenIds = new HashSet<>();
            root.optional("removedSteps").ifPresent(value -> {
                for (JSONValue removed : value.asArray().values()) {
                    String id = removed.asString();
                    if (stepObjects.remove(id) == null) {
                        throw new PatcherException("Patch-set removal references missing inherited step: " + id);
                    }
                }
            });
            root.optional("stepOverrides").ifPresent(value -> {
                for (JSONValue overrideValue : value.asArray().values()) {
                    JSONValue.JSONObject override = overrideValue.asObject();
                    override.requireOnlyFields(PatchStepDecoder.allStepFields(), "$.stepOverrides[]");
                    String id = override.requiredString("id");
                    if (!overriddenIds.add(id)) {
                        throw new PatcherException("Duplicate patch step override id: " + id);
                    }
                    JSONValue.JSONObject inheritedStep = stepObjects.get(id);
                    if (inheritedStep == null) {
                        throw new PatcherException("Patch-set override references unknown inherited step: " + id);
                    }

                    stepObjects.put(id, mergeStep(inheritedStep, override));
                }
            });

            for (JSONValue.JSONObject step : stepObjects.values()) {
                String stepId = step.requiredString("id");
                String origin = overriddenIds.contains(stepId)
                    ? "overridden:" + inheritOrigin
                    : "inherited:" + inheritOrigin;
                resolved.add(new ResolvedStep(substituteStepValues(step, header), origin, templateDirectory));
            }
        }
        if (inherited.isEmpty() && root.optional("removedSteps").isPresent()) {
            throw new PatcherException("Patch-set removals require an inherited template");
        }

        root.optional("steps").ifPresent(value -> {
            for (JSONValue step : value.asArray().values()) {
                resolved.add(new ResolvedStep(substituteStepValues(step.asObject(), header), "declared", patchSetRoot));
            }
        });

        Set<String> resolvedIds = new HashSet<>();
        for (ResolvedStep step : resolved) {
            String stepId = step.object().requiredString("id");
            if (!resolvedIds.add(stepId)) {
                throw new PatcherException(
                    "Duplicate patch step id after inheritance resolution: " + stepId
                );
            }
        }

        return List.copyOf(resolved);
    }

    private static JSONValue.JSONObject mergeStep(
        final JSONValue.JSONObject inheritedStep,
        final JSONValue.JSONObject override
    ) {
        Map<String, JSONValue> merged = new LinkedHashMap<>(inheritedStep.values());
        for (Map.Entry<String, JSONValue> entry : override.values().entrySet()) {
            merged.put(entry.getKey(), entry.getValue());
        }
        return new JSONValue.JSONObject(merged);
    }

    private static JSONValue.JSONObject substituteStepValues(
        final JSONValue.JSONObject object,
        final PatchSetHeader header
    ) {
        MinecraftSourceChannel sourceChannel = MinecraftSourceChannel.fromVersionId(header.officialSourceVersion());
        Map<String, JSONValue> substituted = new LinkedHashMap<>();
        for (Map.Entry<String, JSONValue> entry : object.values().entrySet()) {
            JSONValue value = entry.getValue();
            if (value instanceof JSONValue.JSONString string) {
                String substitutedString = string.value()
                    .replace("{{minecraftVersion}}", header.minecraftVersion())
                    .replace("{{officialSourceVersion}}", header.officialSourceVersion())
                    .replace(
                        "{{minecraftDisplayVersion}}",
                        sourceChannel.displayVersion(header.minecraftVersion())
                    )
                    .replace("{{clientIconAssetDirectory}}", sourceChannel.clientIconAssetDirectory())
                    .replace("{{clientIconSourceDirectory}}", sourceChannel.clientIconSourceDirectory())
                    .replace("{{clientBrandSourceDirectory}}", sourceChannel.clientBrandSourceDirectory())
                    .replace("{{clientBrandTexturePath}}", sourceChannel.clientBrandTexturePath());
                substituted.put(entry.getKey(), new JSONValue.JSONString(substitutedString));
            } else {
                substituted.put(entry.getKey(), value);
            }
        }
        return new JSONValue.JSONObject(substituted);
    }

    record ResolvedStep(JSONValue.JSONObject object, String origin, Path sourceRoot) {
    }
}
