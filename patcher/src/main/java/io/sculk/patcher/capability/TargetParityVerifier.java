package io.sculk.patcher.capability;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeComponent;
import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.adapter.ExactMinecraftAdapter;
import io.sculk.patcher.adapter.ExactMinecraftAdapterCatalog;
import io.sculk.patcher.adapter.MinecraftCompatibilityMatrixWriter;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.manifest.SupportedVersion;
import io.sculk.patcher.manifest.SupportedVersions;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class TargetParityVerifier {
    private final WorkspacePathValidator pathValidator;
    private final ClientIconPatchPolicyVerifier clientIconPatchPolicy;

    public TargetParityVerifier(final WorkspacePathValidator pathValidator) {
        this.pathValidator = pathValidator;
        this.clientIconPatchPolicy = new ClientIconPatchPolicyVerifier(pathValidator);
    }

    public TargetParityResult verify(
        final Path workspace,
        final SupportedVersions supportedVersions,
        final TargetCapabilityCatalog capabilities
    ) {
        ExactMinecraftAdapterCatalog adapters = ExactMinecraftAdapterCatalog.load(
            workspace,
            supportedVersions,
            this.pathValidator
        );
        return this.verify(workspace, supportedVersions, capabilities, adapters, null);
    }

    public TargetParityResult verify(
        final Path workspace,
        final SupportedVersions supportedVersions,
        final TargetCapabilityCatalog capabilities,
        final ExactMinecraftAdapterCatalog adapters,
        final Path compatibilityMatrix
    ) {
        List<SupportedVersion> stable = supportedVersions.versions().stream()
            .filter(SupportedVersion::releaseOnly)
            .toList();
        List<SupportedVersion> previews = supportedVersions.versions().stream()
            .filter(version -> !version.releaseOnly())
            .toList();
        if (stable.isEmpty()) {
            throw new PatcherException("Target parity requires at least one stable version");
        }
        Set<String> configuredIds = supportedVersions.versions().stream().map(SupportedVersion::id)
            .collect(java.util.stream.Collectors.toUnmodifiableSet());
        if (!configuredIds.containsAll(capabilities.compatibilitySteps().keySet())) {
            throw new PatcherException("Compatibility steps must name configured exact versions");
        }

        Map<RuntimeTarget, Set<String>> stableCapabilities = new EnumMap<>(RuntimeTarget.class);
        Map<RuntimeTarget, Map<String, String>> stableSteps = new EnumMap<>(RuntimeTarget.class);
        Map<String, Integer> counts = new LinkedHashMap<>();
        Map<RuntimeComponent, Map<io.sculk.patcher.adapter.RenderFeature,
            io.sculk.patcher.adapter.CapabilityState>> renderStates = new EnumMap<>(RuntimeComponent.class);
        for (SupportedVersion version : stable) {
            this.requireCanonicalTargets(version);
            this.clientIconPatchPolicy.verify(workspace, version);
            for (RuntimeTarget target : RuntimeTarget.values()) {
                for (ExactMinecraftAdapter adapter : adapters.adaptersFor(version, target)) {
                    var expected = renderStates.putIfAbsent(adapter.identity().component(), adapter.render().features());
                    if (expected != null && !expected.equals(adapter.render().features())) {
                        throw new PatcherException("Stable render-state parity mismatch for " + adapter.identity().canonicalKey());
                    }
                }
                TargetFingerprint actual = this.fingerprint(version, target, adapters, capabilities);
                Set<String> expectedCapabilities = stableCapabilities.putIfAbsent(target, actual.activeCapabilities());
                if (expectedCapabilities != null && !expectedCapabilities.equals(actual.activeCapabilities())) {
                    throw new PatcherException(
                        "Stable capability parity mismatch for " + version.id() + " " + target.id()
                            + ": " + difference(expectedCapabilities, actual.activeCapabilities())
                    );
                }
                Map<String, String> expectedSteps = stableSteps.putIfAbsent(target, actual.patchSteps());
                if (expectedSteps != null && !expectedSteps.equals(actual.patchSteps())) {
                    throw new PatcherException(
                        "Stable feature parity mismatch for " + version.id() + " " + target.id()
                            + ": " + difference(expectedSteps, actual.patchSteps())
                    );
                }
                counts.put(target.id(), actual.patchSteps().size());
            }
        }

        for (SupportedVersion preview : previews) {
            this.requireCanonicalTargets(preview);
            this.clientIconPatchPolicy.verify(workspace, preview);
            TargetCapabilityCatalog.PreviewDelta delta = capabilities.previewDeltas().get(preview.id());
            if (delta == null) {
                throw new PatcherException("Preview version lacks an explicit capability delta: " + preview.id());
            }
            for (RuntimeTarget target : RuntimeTarget.values()) {
                TargetFingerprint actual = this.fingerprint(preview, target, adapters, capabilities);
                Set<String> expectedCapabilities = new LinkedHashSet<>(stableCapabilities.get(target));
                delta.removedCapabilities().stream()
                    .filter(capability -> this.capabilityBelongsTo(capability, target, capabilities))
                    .forEach(expectedCapabilities::remove);
                delta.addedCapabilities().stream()
                    .filter(capability -> this.capabilityBelongsTo(capability, target, capabilities))
                    .forEach(expectedCapabilities::add);
                if (!Set.copyOf(expectedCapabilities).equals(actual.activeCapabilities())) {
                    throw new PatcherException(
                        "Preview capability delta mismatch for " + preview.id() + " " + target.id()
                            + ": " + difference(expectedCapabilities, actual.activeCapabilities())
                    );
                }

                Map<String, String> expectedSteps = new LinkedHashMap<>(stableSteps.get(target));
                delta.removedPatchSteps().stream()
                    .filter(step -> this.componentBelongsTo(step, target))
                    .forEach(expectedSteps::remove);
                Set<String> allowedAdded = delta.addedPatchSteps().stream()
                    .filter(step -> this.componentBelongsTo(step, target))
                    .collect(java.util.stream.Collectors.toUnmodifiableSet());
                Set<String> actualAdded = new LinkedHashSet<>(actual.patchSteps().keySet());
                actualAdded.removeAll(expectedSteps.keySet());
                if (!actualAdded.equals(allowedAdded)) {
                    throw new PatcherException(
                        "Preview patch-step delta mismatch for " + preview.id() + " " + target.id()
                            + ": expected additions " + allowedAdded + ", found " + actualAdded
                    );
                }
                for (String key : expectedSteps.keySet()) {
                    if (!expectedSteps.get(key).equals(actual.patchSteps().get(key))) {
                        throw new PatcherException("Preview does not inherit stable baseline step " + key);
                    }
                }
            }
        }

        Path matrix = compatibilityMatrix == null
            ? this.pathValidator.resolveInside(
                workspace,
                Path.of("build", "reports", "sculk", "minecraft-compatibility-matrix.json")
            )
            : compatibilityMatrix;
        if (compatibilityMatrix == null) {
            new MinecraftCompatibilityMatrixWriter().write(matrix, supportedVersions, adapters);
        }
        int capabilityCount = adapters.adapters().stream()
            .flatMap(adapter -> adapter.capabilities().stream())
            .collect(java.util.stream.Collectors.toUnmodifiableSet())
            .size();
        return new TargetParityResult(
            stable.stream().map(SupportedVersion::id).toList(),
            previews.stream().map(SupportedVersion::id).toList(),
            counts,
            capabilityCount,
            adapters.adapters().size(),
            matrix
        );
    }

    private TargetFingerprint fingerprint(
        final SupportedVersion version,
        final RuntimeTarget target,
        final ExactMinecraftAdapterCatalog adapters,
        final TargetCapabilityCatalog capabilityCatalog
    ) {
        List<ExactMinecraftAdapter> targetAdapters = adapters.adaptersFor(version, target);
        Set<String> activeCapabilities = new LinkedHashSet<>();
        Map<String, String> patchSteps = new LinkedHashMap<>();
        for (ExactMinecraftAdapter adapter : targetAdapters) {
            RuntimeComponent component = adapter.identity().component();
            List<String> baseline = capabilityCatalog.componentCapabilities().get(component);
            if (baseline == null) {
                throw new PatcherException("No baseline capability catalogue entry for " + component.id());
            }
            Set<String> allowed = new LinkedHashSet<>(baseline);
            if (!version.releaseOnly()) {
                TargetCapabilityCatalog.PreviewDelta delta = capabilityCatalog.previewDeltas().get(version.id());
                if (delta != null) {
                    allowed.removeAll(delta.removedCapabilities());
                    allowed.addAll(delta.addedCapabilities());
                }
            }
            if (!allowed.containsAll(adapter.capabilities())) {
                Set<String> unknown = new LinkedHashSet<>(adapter.capabilities());
                unknown.removeAll(allowed);
                throw new PatcherException(
                    "Exact adapter declares capabilities without authoritative semantics for "
                        + adapter.identity().canonicalKey() + ": " + unknown
                );
            }
            if (version.releaseOnly() && !adapter.capabilities().equals(baseline)) {
                throw new PatcherException(
                    "Stable exact adapter capability mismatch for " + adapter.identity().canonicalKey()
                        + ": expected " + baseline + ", found " + adapter.capabilities()
                );
            }
            activeCapabilities.addAll(adapter.capabilities());
            for (ResolvedPatchStep step : this.patchSteps(adapter)) {
                String key = component.id() + ":" + step.id();
                if (patchSteps.putIfAbsent(key, step.type()) != null) {
                    throw new PatcherException("Duplicate target patch-step identity: " + key);
                }
            }
        }
        // Different vanilla screen/widget APIs need different exact hooks for the same UI feature.
        // Every declared implementation step must exist with its exact type before normalisation.
        for (var group : capabilityCatalog.compatibilitySteps().getOrDefault(version.id(), Map.of()).entrySet()) {
            if (!this.capabilityBelongsTo(group.getKey(), target, capabilityCatalog)) {
                continue;
            }
            if (!activeCapabilities.contains(group.getKey())) {
                throw new PatcherException("Compatibility steps cannot supply a missing capability: " + group.getKey());
            }
            for (var step : group.getValue().steps().entrySet()) {
                if (!this.componentBelongsTo(step.getKey(), target)
                    || !step.getValue().equals(patchSteps.remove(step.getKey()))) {
                    throw new PatcherException("Exact compatibility step missing or changed: " + step.getKey());
                }
            }
            patchSteps.put("compatibility:" + group.getKey(), "exact-version-implementation");
        }
        return new TargetFingerprint(Set.copyOf(activeCapabilities), Map.copyOf(patchSteps));
    }

    private List<ResolvedPatchStep> patchSteps(final ExactMinecraftAdapter adapter) {
        return adapter.patchContractSummary().steps().stream()
            .map(step -> new ResolvedPatchStep(step.id(), step.type()))
            .toList();
    }

    private void requireCanonicalTargets(final SupportedVersion version) {
        if (!version.targets().equals(Set.of(RuntimeTarget.CLIENT, RuntimeTarget.SERVER))) {
            throw new PatcherException("Supported version does not expose exactly client and server: " + version.id());
        }
    }

    private boolean componentBelongsTo(final String step, final RuntimeTarget target) {
        int separator = step.indexOf(':');
        if (separator <= 0) {
            throw new PatcherException("Preview patch-step delta must use component:id form: " + step);
        }
        return RuntimeComponent.parse(step.substring(0, separator)).target() == target;
    }

    private boolean capabilityBelongsTo(
        final String capability,
        final RuntimeTarget target,
        final TargetCapabilityCatalog catalog
    ) {
        for (RuntimeComponent component : RuntimeComponent.requiredFor(target)) {
            if (catalog.componentCapabilities().get(component).contains(capability)) {
                return true;
            }
        }
        return target == RuntimeTarget.CLIENT && capability.startsWith("client.");
    }

    private static String difference(final Set<String> expected, final Set<String> actual) {
        Set<String> missing = new LinkedHashSet<>(expected);
        missing.removeAll(actual);
        Set<String> added = new LinkedHashSet<>(actual);
        added.removeAll(expected);
        return "missing=" + missing + ", added=" + added;
    }

    private static String difference(final Map<String, String> expected, final Map<String, String> actual) {
        Set<String> missing = new LinkedHashSet<>(expected.keySet());
        missing.removeAll(actual.keySet());
        Set<String> added = new LinkedHashSet<>(actual.keySet());
        added.removeAll(expected.keySet());
        List<String> changed = new ArrayList<>();
        expected.forEach((key, value) -> {
            if (actual.containsKey(key) && !value.equals(actual.get(key))) {
                changed.add(key + "=" + value + "->" + actual.get(key));
            }
        });
        return "missing=" + missing + ", added=" + added + ", changed=" + changed;
    }

    private record TargetFingerprint(Set<String> activeCapabilities, Map<String, String> patchSteps) {
    }

    private record ResolvedPatchStep(String id, String type) {
    }
}
