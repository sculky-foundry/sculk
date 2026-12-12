package io.sculk.patcher.capability;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeComponent;
import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.adapter.ExactMinecraftAdapter;
import io.sculk.patcher.adapter.ExactMinecraftAdapterLoader;
import io.sculk.patcher.adapter.RendererAPI;
import io.sculk.patcher.adapter.OverlayABI;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.json.JSONParser;
import io.sculk.patcher.json.JSONValue;
import io.sculk.patcher.manifest.SupportedVersion;
import io.sculk.patcher.release.MinecraftSourceChannel;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.imageio.ImageIO;

public final class ClientIconPatchPolicyVerifier {
    private static final String BRAND_TEXTURE_PATH_TOKEN = "{{clientBrandTexturePath}}";
    private static final String APPLY_STEP_ID = "client-window-icon-apply";
    private static final String STARTUP_ATLAS_STEP_ID = "inject-client-startup-branding-atlas";
    private static final String STARTUP_ATLAS_LOCATION_STEP_ID = "client-startup-branding-atlas-location";
    private static final String STARTUP_PIPELINE_INJECTION_STEP_ID = "inject-client-startup-logo-pipeline-class";
    private static final String STARTUP_PIPELINE_CLASS = "io/sculk/overlay/client/branding/SculkRenderPipelines";
    private static final String STARTUP_PIPELINE_LEFT_STEP_ID = "client-startup-logo-pipeline-left";
    private static final String STARTUP_PIPELINE_RIGHT_STEP_ID = "client-startup-logo-pipeline-right";
    private static final String LOADING_OVERLAY_CLASS = "net/minecraft/client/gui/screens/LoadingOverlay.class";
    private static final String LOADING_OVERLAY_RENDER_DESCRIPTOR =
        "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIF)V";
    private static final String PROGRESS_DESCRIPTOR = "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIIIF)V";
    private static final String WINDOW_ICON_CLASS = "io/sculk/overlay/client/branding/SculkClientWindowIcon";
    private static final String PREVIEW_WINDOW_ICON_CLASS =
        "io/sculk/overlay/client/branding/SculkClientWindowIconPreview";
    private static final int[] ICON_SIZES = {16, 32, 48, 128, 256};

    private final WorkspacePathValidator pathValidator;

    public ClientIconPatchPolicyVerifier(final WorkspacePathValidator pathValidator) {
        this.pathValidator = pathValidator;
    }

    public void verify(final Path workspace, final SupportedVersion version) {
        SupportedVersion.ComponentPatchSet frontend = version.compositionFor(RuntimeTarget.CLIENT).stream()
            .filter(component -> component.component() == RuntimeComponent.CLIENT_FRONTEND)
            .findFirst()
            .orElseThrow(() -> new PatcherException("Missing client frontend composition for " + version.id()));
        Path patchSetRoot = this.pathValidator.resolveInside(workspace, frontend.patchSet());
        ExactMinecraftAdapter adapter = new ExactMinecraftAdapterLoader(this.pathValidator)
            .loadForComponent(workspace, version, RuntimeComponent.CLIENT_FRONTEND);
        JSONValue.JSONObject manifest = readJson(patchSetRoot.resolve("patch-set.json"));

        String declaredSource = manifest.optional("officialSourceVersion")
            .map(JSONValue::asString)
            .orElseGet(() -> manifest.requiredString("minecraftVersion"));
        String expectedSource = version.sourceVersionFor(version.id());
        if (!expectedSource.equals(declaredSource)) {
            throw new PatcherException(
                "Client icon source mismatch for " + version.id() + ": expected " + expectedSource + ", found " + declaredSource
            );
        }

        MinecraftSourceChannel channel = MinecraftSourceChannel.fromVersionId(declaredSource);
        if (version.releaseOnly() != channel.release()) {
            throw new PatcherException(
                "Client icon source channel disagrees with releaseOnly for " + version.id() + ": " + declaredSource
            );
        }

        Path inherited = this.pathValidator.resolveInside(
            workspace,
            Path.of(manifest.optional("inherits")
                .map(JSONValue::asString)
                .orElseThrow(() -> new PatcherException("Client patch set must inherit the shared client template: " + version.id())))
        );
        JSONValue.JSONObject template = readJson(inherited);
        Map<String, JSONValue.JSONObject> templateSteps = indexedSteps(template.requiredArray("steps"), "template");
        Map<String, JSONValue.JSONObject> resolvedSteps = new LinkedHashMap<>(templateSteps);
        manifest.optional("removedSteps").ifPresent(value -> {
            for (JSONValue removed : value.asArray().values()) {
                if (resolvedSteps.remove(removed.asString()) == null) {
                    throw new PatcherException("Unknown client patch-step removal: " + removed.asString());
                }
            }
        });
        Map<String, JSONValue.JSONObject> overrides = manifest.optional("stepOverrides")
            .map(JSONValue::asArray)
            .map(value -> indexedSteps(value, "override"))
            .orElseGet(Map::of);
        for (Map.Entry<String, JSONValue.JSONObject> override : overrides.entrySet()) {
            JSONValue.JSONObject inheritedStep = resolvedSteps.get(override.getKey());
            if (inheritedStep == null) {
                throw new PatcherException("Unknown client patch-step override: " + override.getKey());
            }
            resolvedSteps.put(override.getKey(), merge(inheritedStep, override.getValue()));
        }
        manifest.optional("steps").ifPresent(value -> {
            for (Map.Entry<String, JSONValue.JSONObject> step : indexedSteps(value.asArray(), "declared").entrySet()) {
                if (resolvedSteps.putIfAbsent(step.getKey(), step.getValue()) != null) {
                    throw new PatcherException("Duplicate resolved client patch step: " + step.getKey());
                }
            }
        });

        this.verifyAssets(workspace, resolvedSteps, channel);
        this.verifyStartupBrandingAssets(workspace, resolvedSteps, channel,
            adapter.render().rendererApi() == RendererAPI.RENDERPEARL_MINECRAFT_PIPELINE ? 6 : 0);
        this.verifyApplication(
            templateSteps,
            resolvedSteps,
            overrides,
            version.id(),
            adapter.overlayAbi().windowIconResources(),
            adapter.render().rendererApi()
        );
    }

    private void verifyAssets(
        final Path workspace,
        final Map<String, JSONValue.JSONObject> steps,
        final MinecraftSourceChannel selectedChannel
    ) {
        for (int size : ICON_SIZES) {
            String fileName = "icon_" + size + "x" + size + ".png";
            String id = "brand-client-window-icon-" + size;
            JSONValue.JSONObject step = requireStep(steps, id);
            requireEquals(id + " type", "copyOwnedFile", step.requiredString("type"));
            requireEquals(
                id + " target",
                "META-INF/sculk/client-icons/" + fileName,
                step.requiredString("target")
            );
            String selectedSource = step.requiredString("asset").replace(
                "{{clientIconAssetDirectory}}", selectedChannel.clientIconAssetDirectory());
            requireEquals(id + " asset", selectedChannel.clientIconAssetDirectory() + "/icons/" + fileName,
                selectedSource);
            if (step.optional("source").isPresent() || step.optionalBoolean("optionalSource", false)
                || step.optionalBoolean("invertRgbForPreview", false)) {
                throw new PatcherException("Window icons require mandatory, unmodified packaged assets");
            }
            for (MinecraftSourceChannel channel : MinecraftSourceChannel.values()) {
                var asset = io.sculk.patcher.assets.AssetsPackage.resource(workspace,
                    channel.clientIconAssetDirectory() + "/icons/" + fileName, false);
                var info = new io.sculk.patcher.assets.PNGIconValidator().inspect(asset);
                if (info.width() != size || info.height() != size) {
                    throw new PatcherException("Packaged window icon dimensions do not match " + size);
                }
            }
        }
    }

    private void verifyApplication(
        final Map<String, JSONValue.JSONObject> templateSteps,
        final Map<String, JSONValue.JSONObject> resolvedSteps,
        final Map<String, JSONValue.JSONObject> overrides,
        final String version,
        final OverlayABI.WindowIconResources windowIconResources,
        final RendererAPI rendererApi
    ) {
        this.verifyStartupPipeline(templateSteps, resolvedSteps, overrides, version, rendererApi);
        WindowIconContract windowIcon = WindowIconContract.forResources(windowIconResources);
        verifyInjectedClass(
            resolvedSteps,
            "inject-client-window-icon-class",
            windowIcon.owner() + ".class"
        );
        verifyInjectedClass(
            resolvedSteps,
            "inject-client-window-icon-pack-class",
            windowIcon.owner() + windowIcon.nestedClassSuffix()
        );

        JSONValue.JSONObject templateApplication = requireStep(templateSteps, APPLY_STEP_ID);
        if (templateApplication.optional("expectedInvokeOffset").isPresent()) {
            throw new PatcherException("Shared client window-icon application must not contain a reusable bytecode offset");
        }
        JSONValue.JSONObject offsetOverride = overrides.get(APPLY_STEP_ID);
        if (offsetOverride == null || offsetOverride.optional("expectedInvokeOffset").isEmpty()) {
            throw new PatcherException(
                "Client " + version + " must declare an exact expectedInvokeOffset override for " + APPLY_STEP_ID
            );
        }

        JSONValue.JSONObject application = requireStep(resolvedSteps, APPLY_STEP_ID);
        requireEquals("window-icon application type", "bytecodeReplaceExactInvoke", application.requiredString("type"));
        requireEquals(
            "window-icon application target",
            "net/minecraft/client/Minecraft.class",
            application.requiredString("targetClass")
        );
        requireEquals("window-icon application method", "<init>", application.requiredString("methodName"));
        requireEquals(
            "window-icon application method descriptor",
            "(Lnet/minecraft/client/main/GameConfig;)V",
            application.requiredString("methodDescriptor")
        );
        requireEquals("window-icon application opcode", "invokevirtual", application.requiredString("expectedInvokeOpcode"));
        requireEquals(
            "window-icon application owner",
            "com/mojang/blaze3d/platform/Window",
            application.requiredString("expectedInvokeOwner")
        );
        requireEquals("window-icon application method name", "setIcon", application.requiredString("expectedInvokeName"));
        requireEquals(
            "window-icon application descriptor",
            windowIcon.invokeDescriptor(),
            application.requiredString("expectedInvokeDescriptor")
        );
        requireEquals(
            "window-icon application replacement owner",
            windowIcon.owner(),
            application.requiredString("replacementStaticOwner")
        );
        requireEquals(
            "window-icon application replacement method",
            "setIcon",
            application.requiredString("replacementStaticName")
        );
        requireEquals(
            "window-icon application replacement descriptor",
            windowIcon.replacementDescriptor(),
            application.requiredString("replacementStaticDescriptor")
        );
        long offset = application.requiredLong("expectedInvokeOffset");
        if (offset < 0L || offset > Integer.MAX_VALUE) {
            throw new PatcherException("Invalid exact client window-icon application offset for " + version + ": " + offset);
        }
    }

    private void verifyStartupPipeline(
        final Map<String, JSONValue.JSONObject> templateSteps,
        final Map<String, JSONValue.JSONObject> resolvedSteps,
        final Map<String, JSONValue.JSONObject> overrides,
        final String version,
        final RendererAPI rendererApi
    ) {
        verifyInjectedClass(
            resolvedSteps,
            STARTUP_PIPELINE_INJECTION_STEP_ID,
            STARTUP_PIPELINE_CLASS + ".class"
        );

        long leftOffset = this.verifyStartupPipelineRead(
            templateSteps,
            resolvedSteps,
            overrides,
            STARTUP_PIPELINE_LEFT_STEP_ID,
            version,
            rendererApi
        );
        long rightOffset = this.verifyStartupPipelineRead(
            templateSteps,
            resolvedSteps,
            overrides,
            STARTUP_PIPELINE_RIGHT_STEP_ID,
            version,
            rendererApi
        );
        if (leftOffset >= rightOffset) {
            throw new PatcherException("Client startup-logo pipeline offsets must preserve left/right draw order for " + version);
        }
    }

    private long verifyStartupPipelineRead(
        final Map<String, JSONValue.JSONObject> templateSteps,
        final Map<String, JSONValue.JSONObject> resolvedSteps,
        final Map<String, JSONValue.JSONObject> overrides,
        final String stepId,
        final String version,
        final RendererAPI rendererApi
    ) {
        JSONValue.JSONObject templateStep = requireStep(templateSteps, stepId);
        if (templateStep.optional("expectedFieldOffset").isPresent()
            || templateStep.optional("expectedFieldDescriptor").isPresent()
            || templateStep.optional("replacementStaticDescriptor").isPresent()) {
            throw new PatcherException("Shared startup-logo pipeline patch must not contain reusable bytecode details: " + stepId);
        }

        JSONValue.JSONObject override = overrides.get(stepId);
        if (override == null
            || override.optional("expectedFieldOffset").isEmpty()
            || override.optional("expectedFieldDescriptor").isEmpty()
            || override.optional("replacementStaticDescriptor").isEmpty()) {
            throw new PatcherException(
                "Client " + version + " must declare exact field offset and descriptor overrides for " + stepId
            );
        }

        JSONValue.JSONObject step = requireStep(resolvedSteps, stepId);
        requireEquals(stepId + " type", "bytecodeReplaceExactFieldAccess", step.requiredString("type"));
        requireEquals(stepId + " target", LOADING_OVERLAY_CLASS, step.requiredString("targetClass"));
        requireEquals(stepId + " method", "extractRenderState", step.requiredString("methodName"));
        boolean minecraftPipeline = rendererApi == RendererAPI.RENDERPEARL_MINECRAFT_PIPELINE;
        requireEquals(stepId + " method descriptor", minecraftPipeline
            ? "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V"
            : LOADING_OVERLAY_RENDER_DESCRIPTOR, step.requiredString("methodDescriptor"));
        requireEquals(stepId + " opcode", "getstatic", step.requiredString("expectedFieldOpcode"));
        requireEquals(
            stepId + " owner",
            minecraftPipeline ? "net/minecraft/client/gui/GuiPipeline" : "net/minecraft/client/renderer/RenderPipelines",
            step.requiredString("expectedFieldOwner")
        );
        requireEquals(stepId + " field", "MOJANG_LOGO", step.requiredString("expectedFieldName"));
        requireEquals(stepId + " replacement owner", STARTUP_PIPELINE_CLASS, step.requiredString("replacementStaticOwner"));
        requireEquals(stepId + " replacement method", "sculkLogo", step.requiredString("replacementStaticName"));

        String descriptor = step.requiredString("expectedFieldDescriptor");
        requireEquals(
            stepId + " replacement descriptor",
            "()" + descriptor,
            step.requiredString("replacementStaticDescriptor")
        );
        if (minecraftPipeline) {
            requireEquals(stepId + " GUI pipeline descriptor", "Lnet/minecraft/client/gui/GuiPipeline;", descriptor);
        } else if (!descriptor.startsWith("Lcom/mojang/") || !descriptor.endsWith("/pipeline/RenderPipeline;")) {
            throw new PatcherException("Invalid exact RenderPipeline descriptor for " + version + ": " + descriptor);
        }

        long offset = step.requiredLong("expectedFieldOffset");
        if (offset < 0L || offset > Integer.MAX_VALUE) {
            throw new PatcherException("Invalid exact startup-logo pipeline offset for " + version + ": " + offset);
        }
        return offset;
    }

    private void verifyStartupBrandingAssets(
        final Path workspace,
        final Map<String, JSONValue.JSONObject> steps,
        final MinecraftSourceChannel selectedChannel,
        final int staticInitializerOffsetShift
    ) {
        JSONValue.JSONObject atlasStep = requireStep(steps, STARTUP_ATLAS_STEP_ID);
        requireEquals(STARTUP_ATLAS_STEP_ID + " type", "copyOwnedFile", atlasStep.requiredString("type"));
        requireEquals(
            STARTUP_ATLAS_STEP_ID + " target",
            "assets/minecraft/" + selectedChannel.clientBrandTexturePath(),
            atlasStep.requiredString("target").replace(
                BRAND_TEXTURE_PATH_TOKEN,
                selectedChannel.clientBrandTexturePath()
            )
        );
        requireEquals("startup atlas asset", "brand/sculk-atlas.png", atlasStep.requiredString("asset"));
        if (atlasStep.optional("source").isPresent() || atlasStep.optionalBoolean("optionalSource", false)
            || !atlasStep.optionalBoolean("invertRgbForPreview", false)) {
            throw new PatcherException("Startup atlas requires the packaged source and exact Preview RGB inversion");
        }

        JSONValue.JSONObject locationStep = requireStep(steps, STARTUP_ATLAS_LOCATION_STEP_ID);
        requireEquals(
            STARTUP_ATLAS_LOCATION_STEP_ID + " type",
            "replaceExactStringConstant",
            locationStep.requiredString("type")
        );
        requireEquals(
            STARTUP_ATLAS_LOCATION_STEP_ID + " target",
            LOADING_OVERLAY_CLASS,
            locationStep.requiredString("targetClass")
        );
        requireEquals(STARTUP_ATLAS_LOCATION_STEP_ID + " method", "<clinit>", locationStep.requiredString("methodName"));
        requireEquals(STARTUP_ATLAS_LOCATION_STEP_ID + " descriptor", "()V", locationStep.requiredString("methodDescriptor"));
        requireEquals(
            STARTUP_ATLAS_LOCATION_STEP_ID + " expected resource",
            "textures/gui/title/mojangstudios.png",
            locationStep.requiredString("expectedValue")
        );
        requireEquals(
            STARTUP_ATLAS_LOCATION_STEP_ID + " replacement resource",
            selectedChannel.clientBrandTexturePath(),
            locationStep.requiredString("replacementValue").replace(
                BRAND_TEXTURE_PATH_TOKEN,
                selectedChannel.clientBrandTexturePath()
            )
        );
        if ("textures/gui/title/mojangstudios.png".equals(selectedChannel.clientBrandTexturePath())) {
            throw new PatcherException("Sculk startup branding must use an owned resource path");
        }

        verifyInvertedAtlas(workspace);

        int background = selectedChannel.clientBrandBackgroundRgb();
        verifyColorStep(
            steps, "client-startup-background-dark-blue", "<clinit>", "()V", "iconst_0", 0, 30 + staticInitializerOffsetShift,
            blue(background)
        );
        verifyColorStep(
            steps, "client-startup-background-dark-green", "<clinit>", "()V", "iconst_0", 0, 29 + staticInitializerOffsetShift,
            green(background)
        );
        verifyColorStep(
            steps, "client-startup-background-dark-red", "<clinit>", "()V", "iconst_0", 0, 28 + staticInitializerOffsetShift,
            red(background)
        );
        verifyColorStep(
            steps, "client-startup-background-blue", "<clinit>", "()V", "bipush", 61, 17 + staticInitializerOffsetShift,
            blue(background)
        );
        verifyColorStep(
            steps, "client-startup-background-green", "<clinit>", "()V", "bipush", 50, 15 + staticInitializerOffsetShift,
            green(background)
        );
        verifyColorStep(
            steps, "client-startup-background-red", "<clinit>", "()V", "sipush", 239, 12 + staticInitializerOffsetShift,
            red(background)
        );

        int progress = selectedChannel.clientBrandProgressRgb();
        if (blue(progress) == 255) {
            if (steps.containsKey("client-startup-progress-blue")) {
                throw new PatcherException("Unnecessary stable startup progress blue replacement");
            }
        } else {
            verifyColorStep(
                steps, "client-startup-progress-blue", "extractProgressBar", PROGRESS_DESCRIPTOR,
                "sipush", 255, 35, blue(progress)
            );
        }
        verifyColorStep(
            steps, "client-startup-progress-green", "extractProgressBar", PROGRESS_DESCRIPTOR,
            "sipush", 255, 32, green(progress)
        );
        verifyColorStep(
            steps, "client-startup-progress-red", "extractProgressBar", PROGRESS_DESCRIPTOR,
            "sipush", 255, 29, red(progress)
        );

        for (String withdrawn : new String[] {
            "inject-client-startup-branding-palette",
            "inject-client-startup-branding-class",
            "inject-client-startup-logo-texture-class",
            "inject-client-startup-branding-renderer-class",
            "client-startup-branding-register-textures",
            "client-startup-branding-minimum-duration",
            "client-startup-branding-progress-bar-colour",
            "client-startup-branding-fade-background",
            "client-startup-branding-base-background",
            "client-startup-branding-left-logo",
            "client-startup-branding-right-logo",
            "client-startup-branding-clear-background"
        }) {
            if (steps.containsKey(withdrawn)) {
                throw new PatcherException("Withdrawn custom startup patch step remains active: " + withdrawn);
            }
        }
    }

    private static void verifyColorStep(
        final Map<String, JSONValue.JSONObject> steps,
        final String id,
        final String methodName,
        final String methodDescriptor,
        final String expectedOpcode,
        final long expectedValue,
        final long expectedOffset,
        final long replacementValue
    ) {
        JSONValue.JSONObject step = requireStep(steps, id);
        requireEquals(id + " type", "bytecodeReplaceExactIntConstant", step.requiredString("type"));
        requireEquals(id + " target", LOADING_OVERLAY_CLASS, step.requiredString("targetClass"));
        requireEquals(id + " method", methodName, step.requiredString("methodName"));
        requireEquals(id + " descriptor", methodDescriptor, step.requiredString("methodDescriptor"));
        requireEquals(id + " opcode", expectedOpcode, step.requiredString("expectedOpcode"));
        requireEquals(id + " expected value", expectedValue, step.requiredLong("expectedValue"));
        requireEquals(id + " expected offset", expectedOffset, step.requiredLong("expectedOffset"));
        requireEquals(id + " replacement value", replacementValue, step.requiredLong("replacementValue"));
    }

    private static void verifyInvertedAtlas(final Path workspace) {
        var releaseAtlas = io.sculk.patcher.assets.AssetsPackage.resource(workspace, "brand/sculk-atlas.png", false);
        var png = new io.sculk.patcher.assets.PNGIconValidator();
        BufferedImage release = png.readAtlas(releaseAtlas);
        var previewAtlas = io.sculk.patcher.assets.AssetsPackage.resource(workspace, "brand/sculk-atlas.png", true);
        BufferedImage preview = png.readAtlas(previewAtlas);
        if (release == null || preview == null) {
            throw new PatcherException("Sculk startup atlas is not a readable PNG");
        }
        if (release.getWidth() != 2048 || release.getHeight() != 2048) {
            throw new PatcherException("Sculk startup atlas must be 2048 x 2048 pixels");
        }
        if (release.getWidth() != preview.getWidth() || release.getHeight() != preview.getHeight()) {
            throw new PatcherException("Release and preview Sculk startup atlases must have identical dimensions");
        }
        for (int y = 0; y < release.getHeight(); y++) {
            for (int x = 0; x < release.getWidth(); x++) {
                int sourcePixel = release.getRGB(x, y);
                int expectedPixel = sourcePixel & 0xFF000000 | ~sourcePixel & 0x00FFFFFF;
                if (preview.getRGB(x, y) != expectedPixel) {
                    throw new PatcherException(
                        "Preview Sculk startup atlas is not an exact RGB inversion at " + x + "," + y
                    );
                }
            }
        }
    }

    private static int red(final int rgb) {
        return rgb >>> 16 & 0xFF;
    }

    private static int green(final int rgb) {
        return rgb >>> 8 & 0xFF;
    }

    private static int blue(final int rgb) {
        return rgb & 0xFF;
    }

    private static void verifyInjectedClass(
        final Map<String, JSONValue.JSONObject> resolvedSteps,
        final String stepId,
        final String classFile
    ) {
        JSONValue.JSONObject injection = requireStep(resolvedSteps, stepId);
        requireEquals(stepId + " type", "copyOwnedClass", injection.requiredString("type"));
        requireEquals(stepId + " source", classFile, injection.requiredString("source"));
        requireEquals(stepId + " target", classFile, injection.requiredString("target"));
    }

    private static Map<String, JSONValue.JSONObject> indexedSteps(final JSONValue.JSONArray array, final String origin) {
        Map<String, JSONValue.JSONObject> result = new LinkedHashMap<>();
        for (JSONValue value : array.values()) {
            JSONValue.JSONObject step = value.asObject();
            String id = step.requiredString("id");
            if (result.putIfAbsent(id, step) != null) {
                throw new PatcherException("Duplicate " + origin + " client patch step: " + id);
            }
        }
        return result;
    }

    private static JSONValue.JSONObject merge(
        final JSONValue.JSONObject inherited,
        final JSONValue.JSONObject override
    ) {
        Map<String, JSONValue> values = new LinkedHashMap<>(inherited.values());
        values.putAll(override.values());
        return new JSONValue.JSONObject(values);
    }

    private static JSONValue.JSONObject requireStep(
        final Map<String, JSONValue.JSONObject> steps,
        final String id
    ) {
        JSONValue.JSONObject step = steps.get(id);
        if (step == null) {
            throw new PatcherException("Missing required client icon patch step: " + id);
        }
        return step;
    }

    private static void requireEquals(final String label, final String expected, final String actual) {
        if (!expected.equals(actual)) {
            throw new PatcherException(label + " must be " + expected + ", found " + actual);
        }
    }

    private static void requireEquals(final String label, final long expected, final long actual) {
        if (expected != actual) {
            throw new PatcherException(label + " must be " + expected + ", found " + actual);
        }
    }

    private static JSONValue.JSONObject readJson(final Path path) {
        try {
            return JSONParser.parse(Files.readString(path)).asObject();
        } catch (IOException exception) {
            throw new PatcherException("Failed to inspect client icon patch policy at " + path, exception);
        }
    }

    private record WindowIconContract(
        String owner,
        String nestedClassSuffix,
        String invokeDescriptor,
        String replacementDescriptor
    ) {
        private static WindowIconContract forResources(final OverlayABI.WindowIconResources resources) {
            return switch (resources) {
                case PACK_RESOURCES -> new WindowIconContract(
                    WINDOW_ICON_CLASS,
                    "$IconPackResources.class",
                    "(Lnet/minecraft/server/packs/PackResources;Lcom/mojang/blaze3d/platform/IconSet;)V",
                    "(Lcom/mojang/blaze3d/platform/Window;Lnet/minecraft/server/packs/PackResources;"
                        + "Lcom/mojang/blaze3d/platform/IconSet;)V"
                );
                case PACK_METADATA_RESOURCES -> new WindowIconContract(
                    PREVIEW_WINDOW_ICON_CLASS,
                    "$IconMetadataResources.class",
                    "(Lnet/minecraft/server/packs/PackMetadataResources;Lcom/mojang/blaze3d/platform/IconSet;)V",
                    "(Lcom/mojang/blaze3d/platform/Window;Lnet/minecraft/server/packs/PackMetadataResources;"
                        + "Lcom/mojang/blaze3d/platform/IconSet;)V"
                );
                case NONE -> throw new PatcherException(
                    "Client frontend exact adapter does not declare a window-icon resource ABI"
                );
            };
        }
    }
}
