package io.sculk.patcher.adapter;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeComponent;
import io.sculk.patcher.RuntimeSide;
import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.json.JSONParser;
import io.sculk.patcher.json.JSONValue;
import io.sculk.patcher.manifest.SupportedVersion;
import io.sculk.patcher.patch.PatchSetHeader;
import io.sculk.patcher.patch.PatchSetManifestLoader;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

public final class ExactMinecraftAdapterLoader {
    private static final Set<String> ADAPTER_FIELDS = Set.of(
        "schemaVersion",
        "expectedResolvedPatchContractSha256",
        "overlaySourceRoots",
        "render",
        "overlayAbi"
    );
    private static final Set<String> RENDER_FIELDS = Set.of(
        "rendererApi",
        "backendIdentity",
        "shaderDialects",
        "features"
    );
    private static final Set<String> OVERLAY_ABI_FIELDS = Set.of(
        "screenAccess",
        "chunkPacketAccessor",
        "windowIconResources",
        "meshQueue"
    );
    private static final Set<String> RUNTIME_IDENTITY_PROPERTIES = Set.of(
        "minecraftVersion",
        "target",
        "component",
        "side",
        "patchSetId",
        "capabilities"
    );
    private static final String RENDERER_API_PROPERTY = "rendererApi";
    private static final String RENDERER_BACKEND_PROPERTY = "rendererBackend";
    private static final String SHADER_DIALECTS_PROPERTY = "shaderDialects";
    private static final String RENDER_FEATURE_PROPERTY_PREFIX = "renderFeature.";

    private final WorkspacePathValidator pathValidator;

    public ExactMinecraftAdapterLoader(final WorkspacePathValidator pathValidator) {
        this.pathValidator = pathValidator;
    }

    public ExactMinecraftAdapter load(final Path workspace, final Path patchSetDirectory) {
        PatchSetManifestLoader.ResolvedPatchContract contract = new PatchSetManifestLoader(
            this.pathValidator
        ).resolveContract(workspace, patchSetDirectory);
        return this.load(workspace, contract);
    }

    public ExactMinecraftAdapter load(
        final Path workspace,
        final PatchSetManifestLoader.ResolvedPatchContract contract
    ) {
        Path adapterPath = this.pathValidator.resolveInside(contract.patchSetRoot(), Path.of("adapter.json"));
        if (!Files.isRegularFile(adapterPath)) {
            throw new PatcherException("Missing exact Minecraft adapter manifest: " + adapterPath);
        }
        Path metadataPath = this.pathValidator.resolveInside(contract.patchSetRoot(), Path.of("runtime.properties"));
        if (!Files.isRegularFile(metadataPath)) {
            throw new PatcherException("Missing exact Minecraft adapter runtime metadata: " + metadataPath);
        }

        try {
            JSONValue.JSONObject root = JSONParser.parse(Files.readString(adapterPath)).asObject();
            root.requireOnlyFields(ADAPTER_FIELDS, "$");
            if (root.requiredLong("schemaVersion") != 1L) {
                throw new PatcherException("Unsupported exact Minecraft adapter schema in " + adapterPath);
            }

            String actualContractSha256 = ResolvedPatchContractFingerprint.sha256(contract.stepContracts());
            String expectedContractSha256 = root.requiredString("expectedResolvedPatchContractSha256")
                .toLowerCase(java.util.Locale.ROOT);
            if (!expectedContractSha256.matches("[0-9a-f]{64}")) {
                throw new PatcherException(
                    "Invalid expectedResolvedPatchContractSha256 in exact adapter " + adapterPath
                );
            }
            if (!expectedContractSha256.equals(actualContractSha256)) {
                throw new PatcherException(
                    "Resolved patch-contract SHA-256 mismatch for exact adapter " + adapterPath
                        + ": expected " + expectedContractSha256 + ", found " + actualContractSha256
                );
            }

            Properties metadata = readRuntimeMetadata(metadataPath);
            PatchSetHeader header = contract.header();
            ExactMinecraftAdapterIdentity identity = identity(header, metadata, metadataPath);
            ExactMinecraftAdapterArtifact artifact = new ExactMinecraftAdapterArtifact(
                header.patchSetId(),
                header.expectedOfficialJarSha1(),
                header.expectedOfficialJarSize()
            );
            List<String> capabilities = capabilities(metadata, metadataPath);
            RenderCapabilities render = this.render(root.requiredObject("render"), adapterPath);
            verifyRuntimeRenderMetadata(render, metadata, metadataPath);
            OverlayABI overlayAbi = this.overlayAbi(root.requiredObject("overlayAbi"), adapterPath);
            List<Path> overlaySourceRoots = this.overlaySourceRoots(
                workspace,
                root.requiredArray("overlaySourceRoots"),
                adapterPath
            );
            return new ExactMinecraftAdapter(
                identity,
                artifact,
                capabilities,
                render,
                overlayAbi,
                overlaySourceRoots,
                actualContractSha256,
                ResolvedPatchContractSummary.from(contract.stepContracts())
            );
        } catch (IOException exception) {
            throw new PatcherException("Failed to read exact Minecraft adapter " + adapterPath, exception);
        } catch (IllegalArgumentException | IllegalStateException exception) {
            throw new PatcherException("Invalid exact Minecraft adapter " + adapterPath, exception);
        }
    }

    public String computeResolvedContractSha256(final Path workspace, final Path patchSetDirectory) {
        PatchSetManifestLoader.ResolvedPatchContract contract = new PatchSetManifestLoader(
            this.pathValidator
        ).resolveContract(workspace, patchSetDirectory);
        return ResolvedPatchContractFingerprint.sha256(contract.stepContracts());
    }

    public ExactMinecraftAdapter loadForComponent(
        final Path workspace,
        final SupportedVersion version,
        final RuntimeComponent component
    ) {
        List<SupportedVersion.ComponentPatchSet> matches = version.compositionFor(component.target()).stream()
            .filter(candidate -> candidate.component() == component)
            .toList();
        if (matches.size() != 1) {
            throw new PatcherException(
                "Expected exactly one patch set for " + version.id() + " " + component.id()
                    + ", found " + matches.size()
            );
        }
        ExactMinecraftAdapter adapter = this.load(workspace, matches.getFirst().patchSet());
        ExactMinecraftAdapterIdentity expected = new ExactMinecraftAdapterIdentity(
            version.id(),
            version.sourceVersionFor(version.id()),
            component.target(),
            component,
            component.target().mojangSide()
        );
        if (!adapter.identity().equals(expected)) {
            throw new PatcherException(
                "Exact Minecraft adapter identity mismatch: expected " + expected.canonicalKey()
                    + ", found " + adapter.identity().canonicalKey()
            );
        }
        return adapter;
    }

    public OverlayABI resolveOverlayAbi(
        final Path workspace,
        final SupportedVersion version,
        final RuntimeComponent component
    ) {
        return this.loadForComponent(workspace, version, component).overlayAbi();
    }

    public List<Path> resolveOverlaySourceRoots(
        final Path workspace,
        final SupportedVersion version,
        final RuntimeComponent component
    ) {
        return this.resolveOverlaySourceRoots(workspace, this.loadForComponent(workspace, version, component));
    }

    public List<Path> resolveOverlaySourceRoots(
        final Path workspace,
        final ExactMinecraftAdapter adapter
    ) {
        return adapter.overlaySourceRoots().stream()
            .map(path -> this.pathValidator.resolveInside(workspace, path))
            .toList();
    }

    private RenderCapabilities render(final JSONValue.JSONObject object, final Path adapterPath) {
        object.requireOnlyFields(RENDER_FIELDS, "$.render");
        RendererAPI rendererApi = RendererAPI.parse(object.requiredString("rendererApi"));
        RendererBackendIdentity backendIdentity = RendererBackendIdentity.parse(
            object.requiredString("backendIdentity")
        );
        LinkedHashSet<ShaderDialect> dialects = new LinkedHashSet<>();
        for (JSONValue value : object.requiredArray("shaderDialects").values()) {
            ShaderDialect dialect = ShaderDialect.parse(value.asString());
            if (!dialects.add(dialect)) {
                throw new PatcherException("Duplicate shader dialect in exact adapter " + adapterPath);
            }
        }

        JSONValue.JSONObject featureObject = object.requiredObject("features");
        Set<String> requiredFeatureFields = java.util.Arrays.stream(RenderFeature.values())
            .map(RenderFeature::id)
            .collect(java.util.stream.Collectors.toUnmodifiableSet());
        featureObject.requireOnlyFields(requiredFeatureFields, "$.render.features");
        if (!featureObject.values().keySet().equals(requiredFeatureFields)) {
            throw new PatcherException("Exact adapter must declare every render feature in " + adapterPath);
        }
        Map<RenderFeature, CapabilityState> features = new EnumMap<>(RenderFeature.class);
        for (RenderFeature feature : RenderFeature.values()) {
            features.put(feature, CapabilityState.parse(featureObject.requiredString(feature.id())));
        }
        return new RenderCapabilities(rendererApi, backendIdentity, List.copyOf(dialects), features);
    }

    private OverlayABI overlayAbi(final JSONValue.JSONObject object, final Path adapterPath) {
        object.requireOnlyFields(OVERLAY_ABI_FIELDS, "$.overlayAbi");
        if (!object.values().keySet().equals(OVERLAY_ABI_FIELDS)) {
            throw new PatcherException("Exact adapter must declare every overlay ABI fact in " + adapterPath);
        }
        return new OverlayABI(
            OverlayABI.ScreenAccess.parse(object.requiredString("screenAccess")),
            OverlayABI.ChunkPacketAccessor.parse(object.requiredString("chunkPacketAccessor")),
            OverlayABI.WindowIconResources.parse(object.requiredString("windowIconResources")),
            OverlayABI.MeshQueue.parse(object.requiredString("meshQueue"))
        );
    }

    private List<Path> overlaySourceRoots(
        final Path workspace,
        final JSONValue.JSONArray values,
        final Path adapterPath
    ) {
        List<Path> result = new ArrayList<>();
        Set<Path> seen = new LinkedHashSet<>();
        for (JSONValue value : values.values()) {
            String declared = value.asString();
            Path path = Path.of(declared);
            if (declared.isBlank() || path.isAbsolute()) {
                throw new PatcherException("Exact-adapter overlay source root must be a non-blank relative path: " + declared);
            }
            Path normalized = path.normalize();
            if (normalized.getNameCount() == 0 || normalized.startsWith("..")) {
                throw new PatcherException("Exact-adapter overlay source root escapes the workspace: " + declared);
            }
            this.pathValidator.resolveInside(workspace, normalized);
            if (!seen.add(normalized)) {
                throw new PatcherException("Duplicate overlay source root in exact adapter " + adapterPath + ": " + declared);
            }
            result.add(normalized);
        }
        if (result.isEmpty()) {
            throw new PatcherException("Exact adapter must declare at least one overlay source root: " + adapterPath);
        }
        return List.copyOf(result);
    }

    private static ExactMinecraftAdapterIdentity identity(
        final PatchSetHeader header,
        final Properties metadata,
        final Path metadataPath
    ) {
        for (String property : RUNTIME_IDENTITY_PROPERTIES) {
            requiredProperty(metadata, property, metadataPath);
        }
        RuntimeTarget runtimeTarget = RuntimeTarget.parse(requiredProperty(metadata, "target", metadataPath));
        RuntimeComponent runtimeComponent = RuntimeComponent.parse(requiredProperty(metadata, "component", metadataPath));
        RuntimeSide runtimeSide = RuntimeSide.parse(requiredProperty(metadata, "side", metadataPath));
        requireEqual("minecraftVersion", header.minecraftVersion(), requiredProperty(metadata, "minecraftVersion", metadataPath), metadataPath);
        requireEqual("target", header.target().id(), runtimeTarget.id(), metadataPath);
        requireEqual("component", header.component().id(), runtimeComponent.id(), metadataPath);
        requireEqual("side", header.target().mojangSide().id(), runtimeSide.id(), metadataPath);
        requireEqual("patchSetId", header.patchSetId(), requiredProperty(metadata, "patchSetId", metadataPath), metadataPath);
        return new ExactMinecraftAdapterIdentity(
            header.minecraftVersion(),
            header.officialSourceVersion(),
            runtimeTarget,
            runtimeComponent,
            runtimeSide
        );
    }

    private static List<String> capabilities(final Properties metadata, final Path metadataPath) {
        String value = requiredProperty(metadata, "capabilities", metadataPath);
        List<String> capabilities = List.of(value.split(",", -1));
        if (capabilities.stream().anyMatch(capability -> capability.isBlank() || !capability.equals(capability.trim()))
            || new LinkedHashSet<>(capabilities).size() != capabilities.size()) {
            throw new PatcherException("Runtime capabilities must be unique, non-blank exact values: " + metadataPath);
        }
        return capabilities;
    }

    private static void verifyRuntimeRenderMetadata(
        final RenderCapabilities render,
        final Properties metadata,
        final Path metadataPath
    ) {
        requireEqual(
            RENDERER_API_PROPERTY,
            render.rendererApi().id(),
            requiredProperty(metadata, RENDERER_API_PROPERTY, metadataPath),
            metadataPath
        );
        requireEqual(
            RENDERER_BACKEND_PROPERTY,
            render.backendIdentity().id(),
            requiredProperty(metadata, RENDERER_BACKEND_PROPERTY, metadataPath),
            metadataPath
        );
        String expectedDialects = String.join(",", render.shaderDialects().stream().map(ShaderDialect::id).toList());
        String actualDialects = metadata.getProperty(SHADER_DIALECTS_PROPERTY);
        if (actualDialects == null) {
            throw new PatcherException(
                "Missing exact adapter runtime property " + SHADER_DIALECTS_PROPERTY + ": " + metadataPath
            );
        }
        requireEqual(SHADER_DIALECTS_PROPERTY, expectedDialects, actualDialects, metadataPath);
        for (RenderFeature feature : RenderFeature.values()) {
            String property = RENDER_FEATURE_PROPERTY_PREFIX + feature.id();
            requireEqual(
                property,
                render.state(feature).id(),
                requiredProperty(metadata, property, metadataPath),
                metadataPath
            );
        }
    }

    private static Properties readRuntimeMetadata(final Path path) throws IOException {
        Properties properties = new Properties();
        try (InputStream input = Files.newInputStream(path)) {
            properties.load(input);
        }
        return properties;
    }

    private static String requiredProperty(final Properties properties, final String name, final Path path) {
        String value = properties.getProperty(name);
        if (value == null || value.isBlank()) {
            throw new PatcherException("Missing exact adapter runtime property " + name + ": " + path);
        }
        return value;
    }

    private static void requireEqual(
        final String field,
        final String expected,
        final String actual,
        final Path metadataPath
    ) {
        if (!expected.equals(actual)) {
            throw new PatcherException(
                "Exact adapter " + field + " mismatch in " + metadataPath
                    + ": expected " + expected + ", found " + actual
            );
        }
    }
}
