package io.sculk.patcher.patch;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeComponent;
import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.adapter.ExactMinecraftAdapter;
import io.sculk.patcher.adapter.ExactMinecraftAdapterLoader;
import io.sculk.patcher.artifact.WorkspaceArtifactPaths;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.json.JSONParser;
import io.sculk.patcher.json.JSONValue;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

public final class PatchSetManifestLoader {
    private static final Set<String> PATCH_SET_FIELDS = Set.of(
        "schemaVersion",
        "minecraftVersion",
        "officialSourceVersion",
        "target",
        "component",
        "side",
        "patchSetId",
        "expectedOfficialJarSha1",
        "expectedOfficialJarSize",
        "inherits",
        "stepOverrides",
        "removedSteps",
        "steps"
    );
    private static final Set<String> TEMPLATE_FIELDS = Set.of("schemaVersion", "steps");
    private static final PatchContractVerifier STATIC_CONTRACTS = new PatchContractVerifier();

    private final WorkspacePathValidator pathValidator;
    private final Path overlayRoot;
    private final PatchPlanResolver planResolver;
    private final PatchStepDecoder stepDecoder;
    private final PatchContractVerifier contracts;
    private final ExactMinecraftAdapterLoader adapterLoader;

    public PatchSetManifestLoader(final WorkspacePathValidator pathValidator) {
        this(pathValidator, null);
    }

    public PatchSetManifestLoader(
        final WorkspacePathValidator pathValidator,
        final Path overlayRoot
    ) {
        this.pathValidator = pathValidator;
        this.overlayRoot = overlayRoot;
        this.contracts = new PatchContractVerifier();
        this.planResolver = new PatchPlanResolver(pathValidator);
        this.stepDecoder = new PatchStepDecoder(pathValidator, this.contracts);
        this.adapterLoader = new ExactMinecraftAdapterLoader(pathValidator);
    }

    public PatchSetManifest load(final Path workspace, final Path patchSetDirectory) {
        ResolvedPatchContract resolvedContract = this.resolveContract(workspace, patchSetDirectory);
        ExactMinecraftAdapter adapter = this.adapterLoader.load(workspace, resolvedContract);
        PatchSetHeader header = resolvedContract.header();
        Path resolvedOverlayRoot = this.overlayRoot == null
            ? this.pathValidator.resolveInside(workspace, WorkspaceArtifactPaths.defaultOverlayRoot())
            : this.pathValidator.resolveInside(workspace, this.overlayRoot);
        Path overlayClassesRoot = this.pathValidator.resolveInside(
            resolvedOverlayRoot,
            Path.of(header.minecraftVersion(), header.component().id(), "classes")
        );

        List<PatchStep> steps = resolvedContract.steps().stream()
            .map(step -> this.stepDecoder.decode(
                workspace,
                io.sculk.patcher.release.MinecraftSourceChannel.fromVersionId(header.officialSourceVersion())
                    == io.sculk.patcher.release.MinecraftSourceChannel.PREVIEW,
                resolvedContract.patchSetRoot(),
                step.sourceRoot(),
                overlayClassesRoot,
                step.object(),
                step.origin()
            ))
            .toList();
        if (steps.isEmpty()) {
            throw new PatcherException(
                "Patch set must contain at least one ordered step: " + resolvedContract.manifestPath()
            );
        }

        return new PatchSetManifest(
            header.minecraftVersion(),
            header.target(),
            header.component(),
            header.expectedOfficialJarSha1(),
            header.patchSetId(),
            header.expectedOfficialJarSize(),
            steps,
            java.util.Optional.of(adapter)
        );
    }

    public ResolvedPatchContract resolveContract(final Path workspace, final Path patchSetDirectory) {
        Path patchSetRoot = this.pathValidator.resolveInside(workspace, patchSetDirectory);
        Path manifestPath = this.pathValidator.resolveInside(patchSetRoot, Path.of("patch-set.json"));
        if (!Files.isRegularFile(manifestPath)) {
            throw new PatcherException("Missing patch-set manifest: " + manifestPath);
        }

        try {
            JSONValue.JSONObject root = JSONParser.parse(Files.readString(manifestPath)).asObject();
            PatchSetHeader header = this.readHeader(root, manifestPath);
            List<ResolvedPatchContract.Step> resolvedSteps = this.planResolver.resolve(
                workspace,
                patchSetRoot,
                root,
                header,
                this::readPatchJson
            ).stream().map(step -> new ResolvedPatchContract.Step(
                step.object(),
                step.origin(),
                step.sourceRoot()
            )).toList();
            if (resolvedSteps.isEmpty()) {
                throw new PatcherException("Patch set must contain at least one ordered step: " + manifestPath);
            }
            return new ResolvedPatchContract(header, patchSetRoot, manifestPath, resolvedSteps);
        } catch (IOException exception) {
            throw new PatcherException("Failed to read patch-set manifest: " + manifestPath, exception);
        } catch (IllegalArgumentException | IllegalStateException exception) {
            throw new PatcherException("Invalid patch-set manifest: " + manifestPath, exception);
        }
    }

    public PatchSetHeader loadHeader(final Path workspace, final Path patchSetDirectory) {
        Path patchSetRoot = this.pathValidator.resolveInside(workspace, patchSetDirectory);
        Path manifestPath = this.pathValidator.resolveInside(patchSetRoot, Path.of("patch-set.json"));
        if (!Files.isRegularFile(manifestPath)) {
            throw new PatcherException("Missing patch-set manifest: " + manifestPath);
        }

        try {
            JSONValue.JSONObject root = JSONParser.parse(Files.readString(manifestPath)).asObject();
            return this.readHeader(root, manifestPath);
        } catch (IOException exception) {
            throw new PatcherException("Failed to read patch-set manifest: " + manifestPath, exception);
        } catch (IllegalArgumentException | IllegalStateException exception) {
            throw new PatcherException("Invalid patch-set manifest: " + manifestPath, exception);
        }
    }

    private PatchSetHeader readHeader(final JSONValue.JSONObject root, final Path manifestPath) {
        root.requireOnlyFields(PATCH_SET_FIELDS, "$");
        long schemaVersion = root.requiredLong("schemaVersion");
        if (schemaVersion != 1L) {
            throw new PatcherException("Unsupported patch-set schema: " + schemaVersion);
        }

        String minecraftVersion = root.requiredString("minecraftVersion");
        String officialSourceVersion = root.optional("officialSourceVersion")
            .map(JSONValue::asString)
            .filter(value -> !value.isBlank())
            .orElse(minecraftVersion);
        RuntimeTarget target = RuntimeTarget.parse(root.requiredString("target"));
        RuntimeComponent component = RuntimeComponent.parse(root.requiredString("component"));
        if (component.target() != target) {
            throw new PatcherException(
                "Patch-set component " + component.id() + " does not belong to target "
                    + target.id() + " in " + manifestPath
            );
        }
        io.sculk.patcher.RuntimeSide side = io.sculk.patcher.RuntimeSide.parse(root.requiredString("side"));
        if (side != target.mojangSide()) {
            throw new PatcherException(
                "Patch-set side does not match target " + target.id() + " in " + manifestPath
            );
        }
        String expectedSha1 = root.requiredString("expectedOfficialJarSha1");
        this.contracts.validateOfficialJarSha1(expectedSha1, manifestPath.toString());

        String patchSetId = root.requiredString("patchSetId");
        if (patchSetId.isBlank()
            || patchSetId.contains("/")
            || patchSetId.contains("\\")
            || patchSetId.contains("..")) {
            throw new PatcherException("Unsafe patch-set id in " + manifestPath + ": " + patchSetId);
        }

        long expectedSize = root.requiredLong("expectedOfficialJarSize");
        if (expectedSize <= 0L) {
            throw new PatcherException(
                "Invalid expected official jar size in " + manifestPath + ": " + expectedSize
            );
        }

        return new PatchSetHeader(
            minecraftVersion,
            officialSourceVersion,
            target,
            component,
            expectedSha1,
            patchSetId,
            expectedSize
        );
    }

    private JSONValue.JSONObject readPatchJson(final Path path) {
        if (!Files.isRegularFile(path)) {
            throw new PatcherException("Missing inherited patch-set template: " + path);
        }

        try {
            JSONValue.JSONObject root = JSONParser.parse(Files.readString(path)).asObject();
            root.requireOnlyFields(TEMPLATE_FIELDS, "$");
            long schemaVersion = root.requiredLong("schemaVersion");
            if (schemaVersion != 1L) {
                throw new PatcherException("Unsupported inherited patch-set schema: " + schemaVersion);
            }
            return root;
        } catch (IOException exception) {
            throw new PatcherException("Failed to read inherited patch-set template: " + path, exception);
        }
    }

    public static void validateJarEntryTarget(final String target) {
        STATIC_CONTRACTS.validateJarEntryTarget(target);
    }

    public static void validateClassTarget(final String target) {
        STATIC_CONTRACTS.validateClassTarget(target);
    }

    public record ResolvedPatchContract(
        PatchSetHeader header,
        Path patchSetRoot,
        Path manifestPath,
        List<Step> steps
    ) {
        public ResolvedPatchContract {
            steps = List.copyOf(steps);
        }

        public List<JSONValue.JSONObject> stepContracts() {
            return this.steps.stream().map(Step::object).toList();
        }

        public record Step(JSONValue.JSONObject object, String origin, Path sourceRoot) {
        }
    }
}
