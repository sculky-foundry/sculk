package io.sculk.patcher.adapter;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeComponent;
import io.sculk.patcher.RuntimeSide;
import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.manifest.SupportedVersion;
import io.sculk.patcher.manifest.SupportedVersions;
import java.nio.file.Path;
import java.nio.file.Files;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class ExactMinecraftAdapterCatalog {
    private final Map<ExactMinecraftAdapterIdentity, ExactMinecraftAdapter> adapters;

    public ExactMinecraftAdapterCatalog(final List<ExactMinecraftAdapter> adapters) {
        Map<ExactMinecraftAdapterIdentity, ExactMinecraftAdapter> indexed = new LinkedHashMap<>();
        for (ExactMinecraftAdapter adapter : adapters.stream()
            .sorted(java.util.Comparator.comparing(ExactMinecraftAdapter::identity))
            .toList()) {
            ExactMinecraftAdapter duplicate = indexed.putIfAbsent(adapter.identity(), adapter);
            if (duplicate != null) {
                throw new PatcherException(
                    "Duplicate exact Minecraft adapter identity: " + adapter.identity().canonicalKey()
                );
            }
        }
        this.adapters = Map.copyOf(indexed);
    }

    public static ExactMinecraftAdapterCatalog load(
        final Path workspace,
        final SupportedVersions supportedVersions,
        final WorkspacePathValidator pathValidator
    ) {
        ExactMinecraftAdapterLoader loader = new ExactMinecraftAdapterLoader(pathValidator);
        List<ExactMinecraftAdapter> adapters = new ArrayList<>();
        for (SupportedVersion version : supportedVersions.versions()) {
            for (RuntimeTarget target : RuntimeTarget.values()) {
                if (!version.targets().contains(target)) {
                    continue;
                }
                List<SupportedVersion.ComponentPatchSet> composition = version.compositionFor(target);
                if (!composition.stream().map(SupportedVersion.ComponentPatchSet::component).toList()
                    .equals(RuntimeComponent.requiredFor(target))) {
                    throw new PatcherException(
                        "Invalid exact-adapter composition for " + version.id() + " " + target.id()
                    );
                }
                for (SupportedVersion.ComponentPatchSet componentPatchSet : composition) {
                    ExactMinecraftAdapter adapter = loader.load(workspace, componentPatchSet.patchSet());
                    ExactMinecraftAdapterIdentity expected = identityFor(version, componentPatchSet.component());
                    if (!adapter.identity().equals(expected)) {
                        throw new PatcherException(
                            "Exact Minecraft adapter substitution rejected for " + expected.canonicalKey()
                                + ": manifest provides " + adapter.identity().canonicalKey()
                        );
                    }
                    adapters.add(adapter);
                }
            }
        }
        ExactMinecraftAdapterCatalog catalog = new ExactMinecraftAdapterCatalog(adapters);
        int expectedCount = supportedVersions.versions().stream()
            .mapToInt(version -> version.targets().stream()
                .mapToInt(target -> RuntimeComponent.requiredFor(target).size())
                .sum())
            .sum();
        if (catalog.adapters.size() != expectedCount) {
            throw new PatcherException(
                "Exact Minecraft adapter catalogue size mismatch: expected " + expectedCount
                    + ", found " + catalog.adapters.size()
            );
        }
        verifyNoOrphanAdapters(workspace, supportedVersions, pathValidator);
        new ExactMinecraftAdapterPolicyVerifier().verify(supportedVersions, catalog);
        return catalog;
    }

    public ExactMinecraftAdapter require(final ExactMinecraftAdapterIdentity identity) {
        ExactMinecraftAdapter adapter = this.adapters.get(identity);
        if (adapter == null) {
            throw new PatcherException("No exact Minecraft adapter for " + identity.canonicalKey());
        }
        return adapter;
    }

    public ExactMinecraftAdapter require(
        final String minecraftVersion,
        final String officialSourceVersion,
        final RuntimeTarget target,
        final RuntimeComponent component,
        final RuntimeSide side
    ) {
        return this.require(new ExactMinecraftAdapterIdentity(
            minecraftVersion,
            officialSourceVersion,
            target,
            component,
            side
        ));
    }

    public List<ExactMinecraftAdapter> adapters() {
        return this.adapters.entrySet().stream()
            .sorted(Map.Entry.comparingByKey())
            .map(Map.Entry::getValue)
            .toList();
    }

    public List<ExactMinecraftAdapter> adaptersFor(final SupportedVersion version, final RuntimeTarget target) {
        return RuntimeComponent.requiredFor(target).stream()
            .map(component -> this.require(identityFor(version, component)))
            .toList();
    }

    public static ExactMinecraftAdapterIdentity identityFor(
        final SupportedVersion version,
        final RuntimeComponent component
    ) {
        return new ExactMinecraftAdapterIdentity(
            version.id(),
            version.sourceVersionFor(version.id()),
            component.target(),
            component,
            component.target().mojangSide()
        );
    }

    private static void verifyNoOrphanAdapters(
        final Path workspace,
        final SupportedVersions supportedVersions,
        final WorkspacePathValidator pathValidator
    ) {
        Set<Path> referenced = supportedVersions.versions().stream()
            .flatMap(version -> version.targetCompositions().values().stream())
            .flatMap(List::stream)
            .map(SupportedVersion.ComponentPatchSet::patchSet)
            .map(Path::normalize)
            .collect(java.util.stream.Collectors.toUnmodifiableSet());
        List<Path> roots = List.of(
            Path.of("patches", "client"),
            Path.of("patches", "components", "integrated-logical-server"),
            Path.of("patches", "server")
        );
        Set<Path> discovered = new java.util.TreeSet<>(java.util.Comparator.comparing(Path::toString));
        for (Path relativeRoot : roots) {
            Path root = pathValidator.resolveInside(workspace, relativeRoot);
            if (!Files.isDirectory(root)) {
                continue;
            }
            try (var entries = Files.list(root)) {
                entries.filter(Files::isDirectory).forEach(directory -> {
                    if (Files.isRegularFile(directory.resolve("adapter.json"))) {
                        discovered.add(workspace.toAbsolutePath().normalize().relativize(directory.toAbsolutePath().normalize()));
                    }
                });
            } catch (IOException exception) {
                throw new PatcherException("Failed to enumerate exact Minecraft adapters under " + root, exception);
            }
        }
        Set<Path> orphans = new java.util.TreeSet<>(java.util.Comparator.comparing(Path::toString));
        orphans.addAll(discovered);
        orphans.removeAll(referenced);
        if (!orphans.isEmpty()) {
            throw new PatcherException("Orphan exact Minecraft adapter manifests are not permitted: " + orphans);
        }
        Set<Path> missing = new java.util.TreeSet<>(java.util.Comparator.comparing(Path::toString));
        missing.addAll(referenced);
        missing.removeAll(discovered);
        if (!missing.isEmpty()) {
            throw new PatcherException("Supported versions reference patch sets without exact adapter manifests: " + missing);
        }
    }
}
