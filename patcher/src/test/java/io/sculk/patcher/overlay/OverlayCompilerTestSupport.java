package io.sculk.patcher.overlay;

import io.sculk.patcher.RuntimeComponent;
import io.sculk.patcher.adapter.ExactMinecraftAdapter;
import io.sculk.patcher.adapter.ExactMinecraftAdapterLoader;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.manifest.SupportedVersions;
import io.sculk.patcher.manifest.SupportedVersionsLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

final class OverlayCompilerTestSupport {
    private OverlayCompilerTestSupport() {
    }

    static OverlayCompiler create(final Path workspace) {
        Path repository = repositoryRoot();
        WorkspacePathValidator pathValidator = new WorkspacePathValidator();
        SupportedVersions supportedVersions = new SupportedVersionsLoader().load(
            repository.resolve(Path.of("manifests", "supported-versions.json"))
        );
        ExactMinecraftAdapterLoader adapterLoader =
            new ExactMinecraftAdapterLoader(pathValidator);

        return new OverlayCompiler(
            pathValidator,
            supportedVersions,
            (ignoredWorkspace, version, component) -> {
                ExactMinecraftAdapter baseline = adapterLoader.loadForComponent(
                    repository,
                    version,
                    component
                );

                List<Path> roots = sourceRoots(component, version.id());

                ExactMinecraftAdapter adapter = new ExactMinecraftAdapter(
                    baseline.identity(),
                    baseline.artifact(),
                    baseline.capabilities(),
                    baseline.render(),
                    baseline.overlayAbi(),
                    roots,
                    baseline.resolvedPatchContractSha256(),
                    baseline.patchContractSummary()
                );

                return new OverlayCompiler.AdapterSelection(
                    adapter,
                    roots.stream()
                        .map(root -> pathValidator.resolveInside(workspace, root))
                        .toList()
                );
            }
        );
    }

    static ExactMinecraftAdapter exactAdapter(
        final String version,
        final RuntimeComponent component
    ) {
        Path repository = repositoryRoot();
        WorkspacePathValidator pathValidator = new WorkspacePathValidator();

        SupportedVersions supportedVersions = new SupportedVersionsLoader().load(
            repository.resolve(Path.of("manifests", "supported-versions.json"))
        );

        var supportedVersion = supportedVersions.versions().stream()
            .filter(candidate -> candidate.id().equals(version))
            .findFirst()
            .orElseThrow();

        return new ExactMinecraftAdapterLoader(pathValidator).loadForComponent(
            repository,
            supportedVersion,
            component
        );
    }

    private static List<Path> sourceRoots(
        final RuntimeComponent component,
        final String version
    ) {
        return switch (component) {
            case CLIENT_FRONTEND -> List.of(
                Path.of("overlays", "shared-client-core", "src", "main", "java"),
                Path.of("overlays", "shared-client", "src", "main", "java"),
                Path.of("overlays", "client", version, "src", "main", "java"),
                Path.of(
                    "overlays", "adapters", "client", "chunk",
                    "26.3".equals(version) ? "packet-data" : "legacy-buffer",
                    "src", "main", "java"
                )
            );

            case INTEGRATED_LOGICAL_SERVER -> List.of(
                Path.of("overlays", "shared-logical-server", "src", "main", "java"),
                Path.of(
                    "overlays",
                    "shared-logical-server-minecraft",
                    "src",
                    "main",
                    "java"
                ),
                Path.of(
                    "overlays",
                    "shared-integrated-server",
                    "src",
                    "main",
                    "java"
                ),
                Path.of(
                    "overlays",
                    "components",
                    "integrated-logical-server",
                    version,
                    "src",
                    "main",
                    "java"
                )
            );

            case DEDICATED_LOGICAL_SERVER -> List.of(
                Path.of("overlays", "shared-logical-server", "src", "main", "java"),
                Path.of(
                    "overlays",
                    "shared-logical-server-minecraft",
                    "src",
                    "main",
                    "java"
                ),
                Path.of(
                    "overlays",
                    "shared-dedicated-server",
                    "src",
                    "main",
                    "java"
                ),
                Path.of(
                    "overlays",
                    "server",
                    version,
                    "src",
                    "main",
                    "java"
                )
            );
        };
    }

    private static Path repositoryRoot() {
        Path current = Path.of("").toAbsolutePath().normalize();

        while (
            current != null
                && !Files.isRegularFile(current.resolve("settings.gradle.kts"))
        ) {
            current = current.getParent();
        }

        if (current == null) {
            throw new IllegalStateException(
                "Cannot locate the Sculk repository root"
            );
        }

        return current;
    }
}
