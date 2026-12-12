package io.sculk.patcher.overlay;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeComponent;
import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.adapter.ExactMinecraftAdapter;
import io.sculk.patcher.adapter.ExactMinecraftAdapterCatalog;
import io.sculk.patcher.adapter.ExactMinecraftAdapterIdentity;
import io.sculk.patcher.adapter.ExactMinecraftAdapterLoader;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.manifest.SupportedVersion;
import io.sculk.patcher.manifest.SupportedVersions;
import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;

public final class OverlayCompiler {
    private static final int MINECRAFT_RUNTIME_JAVA_RELEASE = 25;

    private final WorkspacePathValidator pathValidator;
    private final SupportedVersions supportedVersions;
    private final AdapterSelectionResolver adapterResolver;
    private final MinecraftOverlayStubCatalog stubCatalog;

    public OverlayCompiler(
        final WorkspacePathValidator pathValidator,
        final SupportedVersions supportedVersions
    ) {
        this.pathValidator = pathValidator;
        this.supportedVersions = supportedVersions;
        ExactMinecraftAdapterLoader adapterLoader = new ExactMinecraftAdapterLoader(pathValidator);
        this.adapterResolver = (workspace, version, component) -> {
            ExactMinecraftAdapter adapter = adapterLoader.loadForComponent(
                workspace,
                version,
                component
            );
            return new AdapterSelection(
                adapter,
                adapterLoader.resolveOverlaySourceRoots(workspace, adapter)
            );
        };
        this.stubCatalog = new MinecraftOverlayStubCatalog();
    }

    OverlayCompiler(
        final WorkspacePathValidator pathValidator,
        final SupportedVersions supportedVersions,
        final AdapterSelectionResolver adapterResolver
    ) {
        this.pathValidator = Objects.requireNonNull(pathValidator, "pathValidator");
        this.supportedVersions = Objects.requireNonNull(supportedVersions, "supportedVersions");
        this.adapterResolver = Objects.requireNonNull(adapterResolver, "adapterResolver");
        this.stubCatalog = new MinecraftOverlayStubCatalog();
    }

    public List<Path> compile(
        final Path workspace,
        final String version,
        final Set<RuntimeTarget> targets,
        final Path sessionRoot
    ) {
        if (targets.isEmpty()) {
            throw new PatcherException("Overlay compilation requires at least one target");
        }
        SupportedVersion supportedVersion = this.requireExactVersion(version, targets);
        Path checkedSessionRoot = this.pathValidator.resolveInside(workspace, sessionRoot);
        List<Path> outputs = new ArrayList<>();
        for (RuntimeTarget target : targets.stream().sorted(Comparator.comparing(RuntimeTarget::id)).toList()) {
            for (RuntimeComponent component : RuntimeComponent.requiredFor(target)) {
                AdapterSelection selection = this.adapterResolver.resolve(
                    workspace,
                    supportedVersion,
                    component
                );
                this.validateSelection(workspace, supportedVersion, component, selection);
                outputs.add(this.compileComponent(selection, checkedSessionRoot));
            }
        }
        return List.copyOf(outputs);
    }

    private Path compileComponent(
        final AdapterSelection selection,
        final Path sessionRoot
    ) {
        ExactMinecraftAdapter adapter = selection.adapter();
        String version = adapter.identity().minecraftVersion();
        RuntimeComponent component = adapter.identity().component();
        List<Path> sources = new ArrayList<>();
        for (Path root : selection.overlaySourceRoots()) {
            if (!Files.isDirectory(root) && !(Files.isRegularFile(root) && root.toString().endsWith(".java"))) {
                throw new PatcherException("Missing Sculk overlay source root: " + root);
            }
            sources.addAll(javaSources(root));
        }
        Path stubRoot = this.pathValidator.resolveInside(
            sessionRoot,
            Path.of("overlay-stubs", version, component.id())
        );
        this.deleteOwnedOutput(
            sessionRoot,
            Path.of("overlay-stubs"),
            stubRoot,
            "overlay stub output"
        );
        this.stubCatalog.write(stubRoot, adapter);
        sources.addAll(javaSources(stubRoot));

        Path output = this.pathValidator.resolveInside(
            sessionRoot,
            Path.of("overlay", version, component.id(), "classes")
        );
        this.deleteOwnedOutput(sessionRoot, Path.of("overlay"), output, "overlay output");
        try {
            Files.createDirectories(output);
        } catch (IOException exception) {
            throw new PatcherException("Failed to create overlay output " + output, exception);
        }

        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new PatcherException("Sculk overlay compilation requires a full JDK");
        }
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        try (StandardJavaFileManager fileManager = compiler.getStandardFileManager(diagnostics, null, null)) {
            Iterable<? extends JavaFileObject> units = fileManager.getJavaFileObjectsFromPaths(sources);
            List<String> options = List.of(
                "-proc:none",
                "--release", Integer.toString(MINECRAFT_RUNTIME_JAVA_RELEASE),
                "-encoding", "UTF-8",
                "-d", output.toString()
            );
            boolean success = Boolean.TRUE.equals(compiler.getTask(
                null,
                fileManager,
                diagnostics,
                options,
                null,
                units
            ).call());
            if (!success) {
                String details = diagnostics.getDiagnostics().stream()
                    .map(Object::toString)
                    .collect(java.util.stream.Collectors.joining(System.lineSeparator()));
                throw new PatcherException("Failed to compile " + component.id() + " overlay for " + version + System.lineSeparator() + details);
            }
        } catch (IOException exception) {
            throw new PatcherException("Failed to close overlay compiler resources", exception);
        }
        this.verifyMinecraftRuntimeClassVersion(output);
        return output;
    }

    private SupportedVersion requireExactVersion(
        final String version,
        final Set<RuntimeTarget> targets
    ) {
        List<SupportedVersion> matches = this.supportedVersions.versions().stream()
            .filter(candidate -> candidate.id().equals(version))
            .toList();
        if (matches.size() != 1) {
            throw new PatcherException(
                "Overlay compilation requires one exact supported-version id " + version
                    + "; found " + matches.size()
            );
        }
        SupportedVersion selected = matches.getFirst();
        for (RuntimeTarget target : targets) {
            if (!selected.targets().contains(target)) {
                throw new PatcherException(
                    "Exact supported version " + version + " does not declare target " + target.id()
                );
            }
        }
        return selected;
    }

    private void validateSelection(
        final Path workspace,
        final SupportedVersion version,
        final RuntimeComponent component,
        final AdapterSelection selection
    ) {
        ExactMinecraftAdapterIdentity expected = ExactMinecraftAdapterCatalog.identityFor(
            version,
            component
        );
        if (!selection.adapter().identity().equals(expected)) {
            throw new PatcherException(
                "Overlay compiler exact-adapter substitution rejected: expected "
                    + expected.canonicalKey() + ", found "
                    + selection.adapter().identity().canonicalKey()
            );
        }
        List<Path> declaredRoots = selection.adapter().overlaySourceRoots().stream()
            .map(root -> this.pathValidator.resolveInside(workspace, root))
            .toList();
        if (!selection.overlaySourceRoots().equals(declaredRoots)) {
            throw new PatcherException(
                "Overlay compiler source roots do not exactly match adapter declaration for "
                    + expected.canonicalKey()
            );
        }
    }

    private void verifyMinecraftRuntimeClassVersion(final Path output) {
        try (Stream<Path> paths = Files.walk(output)) {
            for (Path classFile : paths.filter(path -> path.toString().endsWith(".class")).toList()) {
                int majorVersion = ClassFile.of().parse(classFile).majorVersion();
                if (majorVersion != ClassFile.JAVA_25_VERSION) {
                    throw new PatcherException(
                        "Overlay class targets unsupported Minecraft runtime class version "
                            + majorVersion + ": " + classFile
                    );
                }
            }
        } catch (IOException exception) {
            throw new PatcherException("Failed to verify overlay class versions under " + output, exception);
        }
    }

    private void deleteOwnedOutput(
        final Path sessionRoot,
        final Path outputRoot,
        final Path output,
        final String description
    ) {
        Path checkedOutputRoot = this.pathValidator.resolveInside(sessionRoot, outputRoot);
        Path checked = this.pathValidator.resolveInside(checkedOutputRoot, output);
        if (!Files.exists(checked)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(checked)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(this.pathValidator.resolveInside(checkedOutputRoot, path));
            }
        } catch (IOException exception) {
            throw new PatcherException("Failed to replace " + description + " " + checked, exception);
        }
    }

    private static List<Path> javaSources(final Path root) {
        try (Stream<Path> paths = Files.walk(root)) {
            return paths.filter(Files::isRegularFile)
                .filter(path -> path.toString().endsWith(".java"))
                .sorted()
                .toList();
        } catch (IOException exception) {
            throw new PatcherException("Failed to enumerate overlay sources under " + root, exception);
        }
    }

    @FunctionalInterface
    interface AdapterSelectionResolver {
        AdapterSelection resolve(
            Path workspace,
            SupportedVersion version,
            RuntimeComponent component
        );
    }

    record AdapterSelection(
        ExactMinecraftAdapter adapter,
        List<Path> overlaySourceRoots
    ) {
        AdapterSelection {
            adapter = Objects.requireNonNull(adapter, "adapter");
            overlaySourceRoots = List.copyOf(overlaySourceRoots);
            if (overlaySourceRoots.isEmpty()) {
                throw new PatcherException("Exact adapter must resolve at least one overlay source root");
            }
        }
    }
}
