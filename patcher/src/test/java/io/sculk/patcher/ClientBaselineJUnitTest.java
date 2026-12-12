package io.sculk.patcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.json.JSONParser;
import io.sculk.patcher.json.JSONValue;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

final class ClientBaselineJUnitTest {
    private static final List<String> VERSIONS = List.of("26.1", "26.1.1", "26.1.2", "26.2", "26.3");

    @Test
    void mapLabelMeasurementAndRenderingKeepTheirExactVersionOffsets() throws Exception {
        for (String version : VERSIONS) {
            boolean latest = "26.3".equals(version);
            JSONValue.JSONArray steps = latest ? template().requiredArray("steps")
                : patch(version).requiredArray("stepOverrides");
            assertEquals(latest ? 217L : 222L,
                step(steps, "client-map-decoration-label-width-font").requiredLong("expectedInvokeOffset"));
            assertEquals(latest ? 321L : 326L,
                step(steps, "client-map-decoration-label-font").requiredLong("expectedInvokeOffset"));
        }
    }

    @Test
    void bookPageNumbersAndLegacySystemToastsUseTheirInspectedAbis() throws Exception {
        JSONValue.JSONObject page = step(template().requiredArray("steps"), "client-book-page-number-font");
        assertEquals("(Lnet/minecraft/client/gui/TextAlignment;IILnet/minecraft/network/chat/Component;)V",
            page.requiredString("expectedInvokeDescriptor"));
        assertEquals(92L, page.requiredLong("expectedInvokeOffset"));
        for (String version : List.of("26.1", "26.1.1", "26.1.2")) {
            JSONValue.JSONObject toast = step(patch(version).requiredArray("stepOverrides"), "client-system-toast-font");
            assertEquals("multiline", toast.requiredString("methodName"));
            assertEquals(12L, toast.requiredLong("expectedInvokeOffset"));
            JSONValue.JSONArray steps = patch(version).requiredArray("steps");
            assertEquals(19L, step(steps, "client-system-toast-title-width-font").requiredLong("expectedInvokeOffset"));
            assertEquals(37L, step(steps, "client-system-toast-message-width-font").requiredLong("expectedInvokeOffset"));
            assertEquals(46L, step(steps, "client-system-toast-single-title-font").requiredLong("expectedInvokeOffset"));
            assertEquals(66L, step(steps, "client-system-toast-multiline-title-font").requiredLong("expectedInvokeOffset"));
            assertEquals("nullToEmpty", step(steps, "client-system-toast-single-message-font").requiredString("methodName"));
        }
    }

    @Test
    void allClientsRetainMaximumBrightnessRoundedAudioAndAnisotropicFiltering() throws Exception {
        for (String version : VERSIONS) {
            JSONValue.JSONArray steps = patch(version).requiredArray("steps");
            JSONValue.JSONObject audio = step(steps, "client-audio-rounded-value-set");
            assertEquals("roundedSoundUnitDouble", audio.requiredString("replacementStaticName"));
            assertEquals(13L, audio.requiredLong("expectedFieldOffset"));
            assertEquals("gammaValueLabel", step(steps, "client-brightness-full-bright-label").requiredString("replacementStaticName"));
            assertEquals("gammaEffectiveFloat", step(steps, "client-brightness-full-bright-effective-lightmap").requiredString("replacementStaticName"));
            assertEquals(4L, step(steps, "client-anisotropic-filtering-16x-ceiling").requiredLong("replacementValue"));
        }
    }

    @Test
    void legacyTerrainAndRenderTypesFollowTheSupersampledWorldTarget() throws Exception {
        for (String version : List.of("26.1", "26.1.1", "26.1.2", "26.2")) {
            JSONValue.JSONArray steps = patch(version).requiredArray("steps");
            boolean usesGameRenderer = "26.2".equals(version);
            String owner = usesGameRenderer ? "net/minecraft/client/renderer/GameRenderer" : "net/minecraft/client/Minecraft";
            String targetDescriptor = "Lcom/mojang/blaze3d/pipeline/RenderTarget;";
            for (var entry : Map.of(
                "terrain-opaque-target", usesGameRenderer ? 42L : 39L,
                "terrain-translucent-fallback", usesGameRenderer ? 58L : 52L,
                "render-type-main-target", usesGameRenderer ? 6L : 3L,
                "render-type-fallback", usesGameRenderer ? 27L : 24L
            ).entrySet()) {
                boolean terrain = entry.getKey().startsWith("terrain-");
                JSONValue.JSONObject route = step(steps, "client-world-supersampling-" + entry.getKey());
                assertEquals("bytecodeReplaceExactInvoke", route.requiredString("type"));
                assertEquals("net/minecraft/client/renderer/" + (terrain
                    ? "chunk/ChunkSectionLayerGroup.class" : "rendertype/OutputTarget.class"), route.requiredString("targetClass"));
                assertEquals(terrain ? "outputTarget" : entry.getKey().equals("render-type-main-target")
                    ? "lambda$static$0" : "getRenderTarget", route.requiredString("methodName"));
                assertEquals(entry.getValue().longValue(), route.requiredLong("expectedInvokeOffset"));
                assertEquals(owner, route.requiredString("expectedInvokeOwner"));
                assertEquals(usesGameRenderer ? "mainRenderTarget" : "getMainRenderTarget", route.requiredString("expectedInvokeName"));
                assertEquals("io/sculk/overlay/client/render/SculkDistantEdgeAntialiasing", route.requiredString("replacementStaticOwner"));
                assertEquals("mainRenderTarget", route.requiredString("replacementStaticName"));
                assertEquals("(L" + owner + ";)" + targetDescriptor, route.requiredString("replacementStaticDescriptor"));
            }
        }
    }

    @Test
    void mouseNavigationFocusTargetsTheExactVanillaFocusOwnerForEveryClient() throws Exception {
        Map<String, String> exactClassSha256 = Map.of(
            "26.1", "b7eb7bfbdaa75039a7c1beb0c70e9f3f5716b69cc60cec732cc3dba1a430f9e6",
            "26.1.1", "b7eb7bfbdaa75039a7c1beb0c70e9f3f5716b69cc60cec732cc3dba1a430f9e6",
            "26.1.2", "b7eb7bfbdaa75039a7c1beb0c70e9f3f5716b69cc60cec732cc3dba1a430f9e6",
            "26.2", "9ef51386be81470d3e6f52568eccc4390b53449707567957e72b0a3200476e83",
            "26.3", "70cb2e231c1e54ab5498aae9648391b06f4b0cf6e54b82fa84ea8c02cc42bc5a"
        );
        for (String version : VERSIONS) {
            JSONValue.JSONArray steps = patch(version).requiredArray("steps");
            JSONValue.JSONObject focus = step(steps, "client-mouse-navigation-focus-owner");
            assertEquals("bytecodeReplaceExactInvoke", focus.requiredString("type"));
            assertEquals(
                "net/minecraft/client/gui/components/events/ContainerEventHandler.class",
                focus.requiredString("targetClass")
            );
            assertEquals("mouseClicked", focus.requiredString("methodName"));
            assertEquals(
                "(Lnet/minecraft/client/input/MouseButtonEvent;Z)Z",
                focus.requiredString("methodDescriptor")
            );
            assertEquals(exactClassSha256.get(version), focus.requiredString("expectedClassSha256"));
            assertEquals("invokeinterface", focus.requiredString("expectedInvokeOpcode"));
            assertEquals(
                "net/minecraft/client/gui/components/events/ContainerEventHandler",
                focus.requiredString("expectedInvokeOwner")
            );
            assertEquals("setFocused", focus.requiredString("expectedInvokeName"));
            assertEquals(
                "(Lnet/minecraft/client/gui/components/events/GuiEventListener;)V",
                focus.requiredString("expectedInvokeDescriptor")
            );
            assertEquals(58L, focus.requiredLong("expectedInvokeOffset"));
            assertEquals(
                "io/sculk/overlay/client/ui/SculkMouseFocus",
                focus.requiredString("replacementStaticOwner")
            );
            assertEquals("setFocusedAfterMouseInteraction", focus.requiredString("replacementStaticName"));
            assertEquals(
                "(Lnet/minecraft/client/gui/components/events/ContainerEventHandler;"
                    + "Lnet/minecraft/client/gui/components/events/GuiEventListener;)V",
                focus.requiredString("replacementStaticDescriptor")
            );
            assertFalse(focus.optional("allowRepeatedTarget").isPresent());
            assertEquals("copyOwnedClass", step(steps, "inject-client-mouse-focus-owner").requiredString("type"));
            assertEquals("copyOwnedClass", step(steps, "inject-client-active-screen-access").requiredString("type"));
        }

        String semantics = Files.readString(Path.of("manifests", "target-capabilities.json"));
        assertTrue(semantics.contains("client.ui.navigation-focus"));
        assertFalse(semantics.contains("client.settings.options-focus"));
        assertTrue(semantics.contains("inactive parent screen"));
    }

    @Test
    void previewInactivityFpsLabelUsesOwnedUppercaseTranslation() throws Exception {
        JSONValue.JSONArray steps = patch("26.3").requiredArray("steps");
        JSONValue.JSONObject language = step(template().requiredArray("steps"), "inject-client-inactivity-fps-language");
        assertEquals("copyOwnedFile", language.requiredString("type"));
        assertEquals("render/lang/en_us.json", language.requiredString("source"));
        assertEquals("assets/sculk/lang/en_us.json", language.requiredString("target"));

        JSONValue.JSONObject label = step(steps, "client-inactivity-fps-label");
        assertEquals("replaceExactStringConstant", label.requiredString("type"));
        assertEquals("net/minecraft/client/Options.class", label.requiredString("targetClass"));
        assertEquals("<init>", label.requiredString("methodName"));
        assertEquals("options.inactivityFpsLimit", label.requiredString("expectedValue"));
        assertEquals("sculk.options.inactivityFpsLimit", label.requiredString("replacementValue"));

        String translations = Files.readString(Path.of("patches", "templates", "render", "lang", "en_us.json"));
        assertTrue(translations.contains("\"sculk.options.inactivityFpsLimit\": \"Reduce FPS when\""));
        assertFalse(translations.contains("\"options.inactivityFpsLimit\""));
    }

    @Test
    void multiplayerServerBrandLabelsAreUnquotedAndCapitalizeOnlyVanilla() throws Exception {
        JSONValue.JSONArray steps = template().requiredArray("steps");
        JSONValue.JSONObject displayName = step(steps, "brand-client-debug-server-name");
        assertEquals("bytecodeReplaceExactInvoke", displayName.requiredString("type"));
        assertEquals("serverBrand", displayName.requiredString("expectedInvokeName"));
        assertEquals(220L, displayName.requiredLong("expectedInvokeOffset"));
        assertEquals("displayName", displayName.requiredString("replacementStaticName"));

        JSONValue.JSONObject label = step(steps, "brand-client-debug-server-label");
        assertEquals("\"%s\" server%s, %.0f tx, %.0f rx", label.requiredString("expectedValue"));
        assertEquals("%s server%s, %.0f tx, %.0f rx", label.requiredString("replacementValue"));

        String source = Files.readString(Path.of(
            "overlays", "shared-client", "src", "main", "java", "io", "sculk", "overlay", "client",
            "branding", "SculkServerBrandDisplay.java"
        ));
        assertTrue(source.contains("VANILLA_PROTOCOL_BRAND.equals(brand) ? VANILLA_DISPLAY_BRAND : brand"));
    }

    @Test
    void disprovenRgssPathIsRemovedAndPreviewUsesExactDistantEdgePass() throws Exception {
        JSONValue.JSONArray commonSteps = template().requiredArray("steps");
        for (String removed : List.of(
            "inject-client-distant-terrain-sampling-policy-class",
            "inject-client-terrain-sampling-adapter-class",
            "client-extended-distance-rgss-minification"
        )) {
            assertFalse(hasStep(commonSteps, removed), removed);
        }
        assertFalse(Files.exists(Path.of(
            "overlays", "shared-client-core", "src", "main", "java", "io", "sculk", "overlay", "client",
            "render", "SculkDistantTerrainSamplingPolicy.java"
        )));
        assertFalse(Files.exists(Path.of(
            "overlays", "shared-client", "src", "main", "java", "io", "sculk", "overlay", "client",
            "render", "SculkTerrainSamplingPolicy.java"
        )));

        for (String version : VERSIONS) {
            assertFalse(hasStep(patch(version).requiredArray("stepOverrides"), "client-extended-distance-rgss-minification"));
            String metadata = Files.readString(Path.of("patches", "client", version, "runtime.properties"));
            assertFalse(metadata.contains("client.rendering.extended-distance-rgss"));
        }

        JSONValue.JSONArray previewSteps = patch("26.3").requiredArray("steps");
        JSONValue.JSONObject classInjection = step(commonSteps, "inject-client-distant-edge-antialiasing-class");
        assertEquals("copyOwnedClass", classInjection.requiredString("type"));
        assertEquals(
            "io/sculk/overlay/client/render/SculkDistantEdgeAntialiasing.class",
            classInjection.requiredString("target")
        );
        JSONValue.JSONObject previewFilterRuntime = step(
            commonSteps,
            "inject-client-distant-edge-preview-filter-runtime-class"
        );
        assertEquals("copyOwnedClass", previewFilterRuntime.requiredString("type"));
        assertEquals(
            "io/sculk/overlay/client/render/SculkDistantEdgePreviewFilterRuntime.class",
            previewFilterRuntime.requiredString("target")
        );
        JSONValue.JSONObject supersamplingRuntime = step(
            commonSteps,
            "inject-client-world-supersampling-runtime-class"
        );
        assertEquals("copyOwnedClass", supersamplingRuntime.requiredString("type"));
        assertEquals(
            "io/sculk/overlay/client/render/SculkWorldSupersamplingRuntime.class",
            supersamplingRuntime.requiredString("target")
        );
        JSONValue.JSONObject shaderInjection = step(commonSteps, "inject-client-distant-edge-antialiasing-shader");
        assertEquals("copyOwnedFile", shaderInjection.requiredString("type"));
        assertEquals(
            "assets/minecraft/shaders/core/distant_edge_antialias.fsh",
            shaderInjection.requiredString("target")
        );

        JSONValue.JSONObject renderHook = step(previewSteps, "client-distant-edge-antialiasing");
        assertEquals("bytecodeReplaceExactInvoke", renderHook.requiredString("type"));
        assertEquals("net/minecraft/client/renderer/GameRenderer.class", renderHook.requiredString("targetClass"));
        assertEquals("renderLevel", renderHook.requiredString("methodName"));
        assertEquals("()V", renderHook.requiredString("methodDescriptor"));
        assertEquals("invokevirtual", renderHook.requiredString("expectedInvokeOpcode"));
        assertEquals("net/minecraft/client/renderer/LevelRenderer", renderHook.requiredString("expectedInvokeOwner"));
        assertEquals("render", renderHook.requiredString("expectedInvokeName"));
        assertEquals(
            "(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;Z"
                + "Lnet/minecraft/client/renderer/state/level/CameraRenderState;"
                + "Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;Lorg/joml/Vector4f;ZZ)V",
            renderHook.requiredString("expectedInvokeDescriptor")
        );
        assertEquals(385L, renderHook.requiredLong("expectedInvokeOffset"));
        assertEquals(
            "io/sculk/overlay/client/render/SculkDistantEdgeAntialiasing",
            renderHook.requiredString("replacementStaticOwner")
        );
        assertEquals("renderAndApply", renderHook.requiredString("replacementStaticName"));
        assertEquals(
            "(Lnet/minecraft/client/renderer/LevelRenderer;Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;"
                + "ZLnet/minecraft/client/renderer/state/level/CameraRenderState;"
                + "Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;Lorg/joml/Vector4f;ZZ)V",
            renderHook.requiredString("replacementStaticDescriptor")
        );

        JSONValue.JSONObject closeHook = step(previewSteps, "hook-client-distant-edge-antialiasing-close");
        assertEquals("bytecodeHook", closeHook.requiredString("type"));
        assertEquals("close", closeHook.requiredString("methodName"));
        assertEquals("()V", closeHook.requiredString("methodDescriptor"));
        assertEquals("close", closeHook.requiredString("hookMethodName"));

        String shader = Files.readString(Path.of(
            "patches", "templates", "render", "shaders", "core", "distant_edge_antialias.fsh"
        ));
        assertTrue(shader.contains("uniform sampler2D DepthSampler"));
        assertTrue(shader.contains("FILTER_START_DISTANCE = 96.0"));
        assertTrue(shader.contains("FILTER_FULL_DISTANCE = 256.0"));
        assertTrue(shader.contains("layout(std140) uniform Projection"));
        assertTrue(shader.contains("ProjMat"));
        assertTrue(shader.contains("viewDistance(representativeDepth, texCoord)"));
        assertTrue(shader.contains("return length(vec3(x, y, z))"));
        assertTrue(shader.contains("northEast"));
        assertTrue(shader.contains("southWest"));
        assertTrue(shader.contains("edgeTangent"));
        assertFalse(shader.contains("viewDepth(representativeDepth)"));
        assertFalse(shader.contains("#moj_import"));
        String bridge = Files.readString(Path.of(
            "overlays", "client", "26.3", "src", "main", "java", "io", "sculk", "overlay", "client",
            "render", "SculkDistantEdgePreviewFilterRuntime.java"
        ));
        assertTrue(bridge.contains("MINIMUM_FILTER_RENDER_DISTANCE = 16"));
        assertTrue(bridge.contains("getEffectiveRenderDistance() >= MINIMUM_FILTER_RENDER_DISTANCE"));
        assertFalse(bridge.contains("VANILLA_RENDER_DISTANCE_CEILING"));
    }

    @Test
    void allClientsExposeExact64DistanceControlsWithoutChangingVanillaDefaults() throws Exception {
        Map<String, Long> renderOffsets = Map.of(
            "26.1", 4849L,
            "26.1.1", 4849L,
            "26.1.2", 4849L,
            "26.2", 4940L,
            "26.3", 5060L
        );
        Map<String, Long> simulationOffsets = Map.of(
            "26.1", 4912L,
            "26.1.1", 4912L,
            "26.1.2", 4912L,
            "26.2", 5003L,
            "26.3", 5123L
        );
        for (String version : VERSIONS) {
            JSONValue.JSONArray steps = patch(version).requiredArray("steps");
            assertDistanceControlStep(
                steps,
                "client-render-distance-64-ceiling",
                "options.renderDistance",
                24L,
                renderOffsets.get(version)
            );
            assertDistanceControlStep(
                steps,
                "client-simulation-distance-64-ceiling",
                "options.simulationDistance",
                36L,
                simulationOffsets.get(version)
            );
            String metadata = Files.readString(Path.of("patches", "client", version, "runtime.properties"));
            assertTrue(metadata.contains("client.distance.extended-64-controls"));
        }
    }

    @Test
    void allClientsUseSourceSelectedPrivateIconsAndExactWindowCallOffsets() throws Exception {
        JSONValue.JSONArray commonSteps = template().requiredArray("steps");
        for (String size : List.of("16", "32", "48", "128", "256")) {
            String id = "brand-client-window-icon-" + size;
            JSONValue.JSONObject icon = step(commonSteps, id);
            String fileName = "icon_" + size + "x" + size + ".png";
            assertEquals("{{clientIconAssetDirectory}}/icons/" + fileName, icon.requiredString("asset"));
            assertEquals("META-INF/sculk/client-icons/" + fileName, icon.requiredString("target"));
            var release = io.sculk.patcher.assets.AssetsPackage.resource(Path.of("."),
                "icons/minecraft-client/icons/" + fileName, false);
            var preview = io.sculk.patcher.assets.AssetsPackage.resource(Path.of("."),
                "icons/minecraft-client-preview/icons/" + fileName, false);
            assertFalse(java.util.Arrays.equals(release.bytes(), preview.bytes()));
        }

        step(commonSteps, "inject-client-window-icon-class");
        step(commonSteps, "inject-client-window-icon-pack-class");
        JSONValue.JSONObject application = step(commonSteps, "client-window-icon-apply");
        assertTrue(application.optional("expectedInvokeOffset").isEmpty());
        assertEquals("bytecodeReplaceExactInvoke", application.requiredString("type"));
        assertEquals("com/mojang/blaze3d/platform/Window", application.requiredString("expectedInvokeOwner"));
        assertEquals("setIcon", application.requiredString("expectedInvokeName"));
        assertEquals(
            "io/sculk/overlay/client/branding/SculkClientWindowIcon",
            application.requiredString("replacementStaticOwner")
        );
        assertEquals("setIcon", application.requiredString("replacementStaticName"));

        Map<String, Long> exactOffsets = Map.of(
            "26.1", 1118L,
            "26.1.1", 1118L,
            "26.1.2", 1118L,
            "26.2", 1454L,
            "26.3", 1408L
        );
        for (String version : VERSIONS) {
            JSONValue.JSONObject versionPatch = patch(version);
            JSONValue.JSONObject override = step(versionPatch.requiredArray("stepOverrides"), "client-window-icon-apply");
            assertEquals(exactOffsets.get(version).longValue(), override.requiredLong("expectedInvokeOffset"));
            if ("26.3".equals(version)) {
                assertEquals(
                    "io/sculk/overlay/client/branding/SculkClientWindowIconPreview",
                    override.requiredString("replacementStaticOwner")
                );
                assertEquals(
                    "(Lnet/minecraft/server/packs/PackMetadataResources;"
                        + "Lcom/mojang/blaze3d/platform/IconSet;)V",
                    override.requiredString("expectedInvokeDescriptor")
                );
            }
            String manifest = Files.readString(Path.of("patches", "client", version, "patch-set.json"));
            assertFalse(manifest.contains("client-window-icon-set"));
            assertFalse(manifest.contains("client-preview-window-icon-set"));
            assertFalse(manifest.contains("SculkClientIconSet"));
            assertFalse(manifest.contains("SculkClientPreviewIconSet"));
        }

        String adapterSource = Files.readString(Path.of(
            "overlays", "adapters", "client", "window-icon", "pack-resources", "src", "main", "java",
            "io", "sculk", "overlay", "client",
            "branding", "SculkClientWindowIcon.java"
        ));
        assertTrue(adapterSource.contains("new IconPackResources(vanillaResources)"));
        assertTrue(adapterSource.contains("IconSet.RELEASE"));
        assertTrue(adapterSource.contains("ICON_RESOURCE_ROOT = \"/META-INF/sculk/client-icons/\""));
        assertTrue(adapterSource.contains("getRootResource"));
        assertFalse(adapterSource.contains("IconSet.SNAPSHOT"));
        String previewAdapterSource = Files.readString(Path.of(
            "overlays", "adapters", "client", "window-icon", "pack-metadata-resources", "src", "main", "java",
            "io", "sculk", "overlay", "client",
            "branding", "SculkClientWindowIconPreview.java"
        ));
        assertTrue(previewAdapterSource.contains(
            "ICON_RESOURCE_ROOT = \"/META-INF/sculk/client-icons/\""
        ));
        assertFalse(previewAdapterSource.contains("/META-INF/sculk/client-icons-preview/"));
        assertFalse(Files.exists(Path.of(
            "overlays", "shared-client", "src", "main", "java", "io", "sculk", "overlay", "client",
            "branding", "SculkClientIconSet.java"
        )));
        assertFalse(Files.exists(Path.of(
            "overlays", "client", "26.3", "src", "main", "java", "io", "sculk", "overlay", "client",
            "branding", "SculkClientPreviewIconSet.java"
        )));
        assertFalse(Files.exists(Path.of("patches", "client", "26.3", "client-icons")));
    }

    @Test
    void twentySixTwoUsesStructuralGammaContext() throws Exception {
        JSONValue.JSONArray steps = patch("26.2").requiredArray("steps");
        JSONValue.JSONObject valueSet = step(steps, "client-brightness-full-bright-value-set");
        assertEquals(4551L, valueSet.requiredLong("expectedFieldOffset"));
        assertEquals("options.gamma", valueSet.requiredString("requiredContextStringConstant"));
        JSONValue.JSONObject formatter = step(steps, "client-brightness-full-bright-label");
        assertEquals("*", formatter.requiredString("methodName"));
        assertEquals("(Lnet/minecraft/network/chat/Component;Ljava/lang/Double;)Lnet/minecraft/network/chat/Component;", formatter.requiredString("methodDescriptor"));
        assertEquals("options.gamma.max", formatter.requiredString("requiredMethodStringConstant"));
        assertEquals(61L, formatter.requiredLong("expectedInvokeOffset"));
        assertEquals(278L, step(steps, "client-brightness-full-bright-effective-lightmap").requiredLong("expectedInvokeOffset"));
    }

    @Test
    void userFacingLabelIsExactlyMaximumAndAudioUsesTwoDecimalRounding() throws Exception {
        String helper = Files.readString(Path.of(
            "overlays", "shared-client", "src", "main", "java", "net", "minecraft", "client", "SculkOptionValueSets.java"
        ));
        assertTrue(helper.contains("Component.literal(\"Maximum\")"));
        assertFalse(helper.contains("Maximum Brightness"));
        assertTrue(helper.contains("FULL_BRIGHT_VALUE = 1.01D"));
        assertTrue(helper.contains("Math.round(value * 100.0D) / 100.0D"));
        assertTrue(helper.contains("RoundedSoundValueSet"));
    }

    @Test
    void allClientsUseVanillaLoadingLifecycleWithSourceSelectedSculkResourcesAndColours() throws Exception {
        JSONValue.JSONArray commonSteps = template().requiredArray("steps");
        JSONValue.JSONObject atlas = step(commonSteps, "inject-client-startup-branding-atlas");
        assertEquals("brand/sculk-atlas.png", atlas.requiredString("asset"));
        assertTrue(atlas.optionalBoolean("invertRgbForPreview", false));
        assertEquals("assets/minecraft/{{clientBrandTexturePath}}", atlas.requiredString("target"));
        assertFalse(atlas.requiredString("target").endsWith("/mojangstudios.png"));

        JSONValue.JSONObject location = step(commonSteps, "client-startup-branding-atlas-location");
        assertEquals("replaceExactStringConstant", location.requiredString("type"));
        assertEquals("net/minecraft/client/gui/screens/LoadingOverlay.class", location.requiredString("targetClass"));
        assertEquals("<clinit>", location.requiredString("methodName"));
        assertEquals("()V", location.requiredString("methodDescriptor"));
        assertEquals("textures/gui/title/mojangstudios.png", location.requiredString("expectedValue"));
        assertEquals("{{clientBrandTexturePath}}", location.requiredString("replacementValue"));

        JSONValue.JSONObject pipelineInjection = step(commonSteps, "inject-client-startup-logo-pipeline-class");
        assertEquals("copyOwnedClass", pipelineInjection.requiredString("type"));
        assertEquals(
            "io/sculk/overlay/client/branding/SculkRenderPipelines.class",
            pipelineInjection.requiredString("source")
        );
        for (String id : List.of("client-startup-logo-pipeline-left", "client-startup-logo-pipeline-right")) {
            JSONValue.JSONObject pipeline = step(commonSteps, id);
            assertEquals("bytecodeReplaceExactFieldAccess", pipeline.requiredString("type"));
            assertEquals("net/minecraft/client/gui/screens/LoadingOverlay.class", pipeline.requiredString("targetClass"));
            assertEquals("extractRenderState", pipeline.requiredString("methodName"));
            assertEquals("getstatic", pipeline.requiredString("expectedFieldOpcode"));
            assertEquals("net/minecraft/client/renderer/RenderPipelines", pipeline.requiredString("expectedFieldOwner"));
            assertEquals("MOJANG_LOGO", pipeline.requiredString("expectedFieldName"));
            assertEquals(
                "io/sculk/overlay/client/branding/SculkRenderPipelines",
                pipeline.requiredString("replacementStaticOwner")
            );
            assertEquals("sculkLogo", pipeline.requiredString("replacementStaticName"));
            assertTrue(pipeline.optional("expectedFieldOffset").isEmpty());
            assertTrue(pipeline.optional("expectedFieldDescriptor").isEmpty());
            assertTrue(pipeline.optional("replacementStaticDescriptor").isEmpty());
        }

        Path releaseBrand = Path.of("patches", "templates", "client-brand");
        Path previewBrand = Path.of("patches", "templates", "client-brand-preview");
        BufferedImage releaseAtlas = ImageIO.read(new java.io.ByteArrayInputStream(io.sculk.patcher.assets.AssetsPackage.resource(Path.of("."), "brand/sculk-atlas.png", false).bytes()));
        BufferedImage previewAtlas = ImageIO.read(new java.io.ByteArrayInputStream(io.sculk.patcher.assets.AssetsPackage.resource(Path.of("."), "brand/sculk-atlas.png", true).bytes()));
        assertEquals(2048, releaseAtlas.getWidth());
        assertEquals(2048, releaseAtlas.getHeight());
        assertEquals(releaseAtlas.getWidth(), previewAtlas.getWidth());
        assertEquals(releaseAtlas.getHeight(), previewAtlas.getHeight());
        assertExactRgbInversion(releaseAtlas, previewAtlas);
        assertFalse(Files.exists(releaseBrand.resolve("startup-branding.properties")));
        assertFalse(Files.exists(previewBrand.resolve("startup-branding.properties")));

        for (String withdrawn : List.of(
            "inject-client-startup-branding-palette",
            "inject-client-startup-branding-class",
            "inject-client-startup-logo-texture-class",
            "inject-client-startup-branding-renderer-class",
            "client-startup-branding-register-textures",
            "client-startup-branding-minimum-duration",
            "client-startup-branding-progress-bar-colour"
        )) {
            assertFalse(hasStep(commonSteps, withdrawn), withdrawn);
        }

        assertFalse(Files.exists(Path.of(
            "overlays", "shared-client", "src", "main", "java", "io", "sculk", "overlay", "client",
            "branding", "SculkStartupBranding.java"
        )));
        assertFalse(Files.exists(Path.of(
            "overlays", "shared-client", "src", "main", "java", "io", "sculk", "overlay", "client",
            "branding", "SculkLogoTexture.java"
        )));

        for (String version : VERSIONS) {
            JSONValue.JSONObject versionPatch = patch(version);
            JSONValue.JSONArray steps = versionPatch.requiredArray("steps");
            JSONValue.JSONArray overrides = versionPatch.requiredArray("stepOverrides");
            boolean usesRenderPearl = version.equals("26.3");
            int backgroundRed = 8;
            int backgroundGreen = 24;
            int backgroundBlue = 32;
            int progressRed = 32;
            int progressGreen = 248;
            String pipelineDescriptor = usesRenderPearl
                ? "Lcom/mojang/renderpearl/api/pipeline/RenderPipeline;"
                : "Lcom/mojang/blaze3d/pipeline/RenderPipeline;";
            long leftPipelineOffset = version.startsWith("26.1") ? 424 : 446;
            long rightPipelineOffset = version.startsWith("26.1") ? 462 : 484;

            assertStartupPipelineOverride(
                overrides,
                "client-startup-logo-pipeline-left",
                pipelineDescriptor,
                leftPipelineOffset
            );
            assertStartupPipelineOverride(
                overrides,
                "client-startup-logo-pipeline-right",
                pipelineDescriptor,
                rightPipelineOffset
            );
            Path pipelineSource = Path.of(
                "overlays", "client", version, "src", "main", "java", "io", "sculk", "overlay", "client",
                "branding", "SculkRenderPipelines.java"
            );
            String pipelineCode = Files.readString(pipelineSource);
            assertTrue(pipelineCode.contains("SCULK_LOGO = RenderPipelines.GUI_TEXTURED"));
            assertTrue(pipelineCode.contains(usesRenderPearl ? "com.mojang.renderpearl" : "com.mojang.blaze3d"));
            assertFalse(pipelineCode.contains("MOJANG_LOGO"));
            assertFalse(pipelineCode.contains("BlendFunction"));

            assertExactIntStep(steps, "client-startup-background-dark-blue", "<clinit>", "()V", "iconst_0", 0, backgroundBlue, 30);
            assertExactIntStep(steps, "client-startup-background-dark-green", "<clinit>", "()V", "iconst_0", 0, backgroundGreen, 29);
            assertExactIntStep(steps, "client-startup-background-dark-red", "<clinit>", "()V", "iconst_0", 0, backgroundRed, 28);
            assertExactIntStep(steps, "client-startup-background-blue", "<clinit>", "()V", "bipush", 61, backgroundBlue, 17);
            assertExactIntStep(steps, "client-startup-background-green", "<clinit>", "()V", "bipush", 50, backgroundGreen, 15);
            assertExactIntStep(steps, "client-startup-background-red", "<clinit>", "()V", "sipush", 239, backgroundRed, 12);
            assertExactIntStep(
                steps,
                "client-startup-progress-green",
                "extractProgressBar",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIIIF)V",
                "sipush",
                255,
                progressGreen,
                32
            );
            assertExactIntStep(
                steps,
                "client-startup-progress-red",
                "extractProgressBar",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIIIF)V",
                "sipush",
                255,
                progressRed,
                29
            );
            assertFalse(hasStep(steps, "client-startup-progress-blue"));

            for (String withdrawn : List.of(
                "client-startup-branding-fade-background",
                "client-startup-branding-base-background",
                "client-startup-branding-left-logo",
                "client-startup-branding-right-logo",
                "client-startup-branding-clear-background"
            )) {
                assertFalse(hasStep(steps, withdrawn), version + ": " + withdrawn);
            }
            assertFalse(Files.exists(Path.of(
                "overlays", "client", version, "src", "main", "java", "io", "sculk", "overlay", "client",
                "branding", "SculkStartupBrandingRenderer.java"
            )));

            String manifest = Files.readString(Path.of("patches", "client", version, "patch-set.json"));
            assertFalse(manifest.contains("MINIMUM_LOADING_OVERLAY_MILLIS"));
            assertFalse(manifest.contains("2000"));
            assertFalse(manifest.contains("SculkStartupBranding"));
            String metadata = Files.readString(Path.of("patches", "client", version, "runtime.properties"));
            assertTrue(metadata.contains("client.startup.branding"));
        }
    }

    @Test
    void detachedSectionDecodeIsExactBoundedAndPresentForEveryClient() throws Exception {
        JSONValue.JSONArray commonSteps = template().requiredArray("steps");
        Map<String, Long> exactOffsets = Map.of(
            "client-chunk-decode-packet-boundary", 9L,
            "client-chunk-decode-read-buffer-handoff", 10L,
            "client-chunk-decode-owner-apply-scope", 23L,
            "client-chunk-decode-install-prepared-sections", 1L,
            "client-chunk-decode-skip-completed-section-read", 35L
        );
        Map<String, Long> previewOffsets = Map.of(
            "client-chunk-decode-packet-boundary", 9L,
            "client-chunk-decode-read-buffer-handoff", 1L,
            "client-chunk-decode-owner-apply-scope", 35L,
            "client-chunk-decode-install-prepared-sections", 13L,
            "client-chunk-decode-skip-completed-section-read", 48L
        );
        for (Map.Entry<String, Long> target : exactOffsets.entrySet()) {
            JSONValue.JSONObject common = step(commonSteps, target.getKey());
            assertEquals("bytecodeReplaceExactInvoke", common.requiredString("type"));
            assertEquals(target.getValue().longValue(), common.requiredLong("expectedInvokeOffset"));
            assertEquals(
                "io/sculk/overlay/client/chunk/SculkClientChunkDecodePipeline",
                common.requiredString("replacementStaticOwner")
            );
        }
        assertEquals(
            "ensureRunningOnSameThread",
            step(commonSteps, "client-chunk-decode-packet-boundary").requiredString("replacementStaticName")
        );
        assertEquals(
            "replaceWithPacketData",
            step(commonSteps, "client-chunk-decode-owner-apply-scope").requiredString("replacementStaticName")
        );
        assertEquals(
            "clearAndInstallPrepared",
            step(commonSteps, "client-chunk-decode-install-prepared-sections").requiredString("replacementStaticName")
        );
        assertEquals(
            "readOrUsePrepared",
            step(commonSteps, "client-chunk-decode-skip-completed-section-read").requiredString("replacementStaticName")
        );
        for (String lifecycleClassStep : List.of(
            "inject-client-diagnostics-class",
            "inject-client-chunk-session-manager-class",
            "inject-client-chunk-managed-session-contract-class",
            "inject-client-chunk-failure-circuit-class",
            "inject-client-chunk-failure-circuit-snapshot-class",
            "inject-client-chunk-decode-failure-state-class",
            "inject-client-chunk-decode-failure-state-enum-class"
        )) {
            assertEquals("copyOwnedClass", step(commonSteps, lifecycleClassStep).requiredString("type"));
        }

        for (String version : VERSIONS) {
            JSONValue.JSONArray overrides = patch(version).requiredArray("stepOverrides");
            Map<String, Long> versionOffsets = "26.3".equals(version) ? previewOffsets : exactOffsets;
            for (Map.Entry<String, Long> target : versionOffsets.entrySet()) {
                assertEquals(
                    target.getValue().longValue(),
                    step(overrides, target.getKey()).requiredLong("expectedInvokeOffset"),
                    version + ": " + target.getKey()
                );
            }
            String metadata = Files.readString(Path.of("patches", "client", version, "runtime.properties"));
            assertTrue(metadata.contains("client.chunk-loading.detached-section-decode"));

            String manifest = Files.readString(Path.of("patches", "client", version, "patch-set.json"));
            String lower = manifest.toLowerCase(java.util.Locale.ROOT);
            assertFalse(lower.contains("lod"));
            assertFalse(lower.contains("vulkan"));
            assertFalse(lower.contains("visual-asset-transform"));
            assertFalse(lower.contains("colour-mask"));
            assertFalse(lower.contains("panorama"));
        }
        assertFalse(Files.exists(Path.of("patcher", "src", "main", "java", "io", "sculk", "patcher", "assets", "SculkClientVisualAssetTransform.java")));
        assertFalse(Files.exists(Path.of("patcher", "src", "main", "java", "io", "sculk", "patcher", "assets", "SculkClientUIColourMask.java")));

        String policy = Files.readString(Path.of(
            "overlays", "shared-client-core", "src", "main", "java", "io", "sculk", "overlay", "client",
            "chunk", "SculkClientChunkDecodePolicy.java"
        ));
        assertTrue(policy.contains("maximumHeapBytes) / 128L"));
        assertTrue(policy.contains("MAXIMUM_BUDGET_BYTES = 64L * MEBIBYTE"));
        String pipeline = Files.readString(Path.of(
            "overlays", "shared-client", "src", "main", "java", "io", "sculk", "overlay", "client",
            "chunk", "SculkClientChunkDecodePipeline.java"
        ));
        assertTrue(pipeline.contains("PacketUtils.ensureRunningOnSameThread(packet, listener, processor)"));
        assertTrue(pipeline.contains("this.executor.shutdownNow()"));
        assertTrue(pipeline.contains("this.executor.awaitTermination("));
        assertTrue(pipeline.contains("Thread.currentThread().isInterrupted()"));
        assertFalse(pipeline.contains("Thread.sleep("));
    }

    private static JSONValue.JSONObject patch(final String version) throws Exception {
        return JSONParser.parse(Files.readString(Path.of("patches", "client", version, "patch-set.json"))).asObject();
    }

    private static JSONValue.JSONObject template() throws Exception {
        return JSONParser.parse(Files.readString(Path.of("patches", "templates", "client-bootstrap.json"))).asObject();
    }

    private static JSONValue.JSONObject step(final JSONValue.JSONArray steps, final String id) {
        return steps.values().stream()
            .map(JSONValue::asObject)
            .filter(step -> id.equals(step.requiredString("id")))
            .findFirst()
            .orElseThrow(() -> new AssertionError("Missing patch step " + id));
    }

    private static boolean hasStep(final JSONValue.JSONArray steps, final String id) {
        return steps.values().stream()
            .map(JSONValue::asObject)
            .anyMatch(candidate -> id.equals(candidate.requiredString("id")));
    }

    private static void assertExactIntStep(
        final JSONValue.JSONArray steps,
        final String id,
        final String methodName,
        final String methodDescriptor,
        final String expectedOpcode,
        final long expectedValue,
        final long replacementValue,
        final long expectedOffset
    ) {
        JSONValue.JSONObject value = step(steps, id);
        assertEquals("bytecodeReplaceExactIntConstant", value.requiredString("type"));
        assertEquals("net/minecraft/client/gui/screens/LoadingOverlay.class", value.requiredString("targetClass"));
        assertEquals(methodName, value.requiredString("methodName"));
        assertEquals(methodDescriptor, value.requiredString("methodDescriptor"));
        assertEquals(expectedOpcode, value.requiredString("expectedOpcode"));
        assertEquals(expectedValue, value.requiredLong("expectedValue"));
        assertEquals(replacementValue, value.requiredLong("replacementValue"));
        assertEquals(expectedOffset, value.requiredLong("expectedOffset"));
    }

    private static void assertStartupPipelineOverride(
        final JSONValue.JSONArray overrides,
        final String id,
        final String descriptor,
        final long offset
    ) {
        JSONValue.JSONObject value = step(overrides, id);
        assertEquals(descriptor, value.requiredString("expectedFieldDescriptor"));
        assertEquals("()" + descriptor, value.requiredString("replacementStaticDescriptor"));
        assertEquals(offset, value.requiredLong("expectedFieldOffset"));
    }

    private static void assertDistanceControlStep(
        final JSONValue.JSONArray steps,
        final String id,
        final String context,
        final long contextBefore,
        final long expectedOffset
    ) {
        JSONValue.JSONObject value = step(steps, id);
        assertEquals("bytecodeReplaceExactIntConstant", value.requiredString("type"));
        assertEquals("net/minecraft/client/Options.class", value.requiredString("targetClass"));
        assertEquals("<init>", value.requiredString("methodName"));
        assertEquals("(Lnet/minecraft/client/Minecraft;Ljava/io/File;)V", value.requiredString("methodDescriptor"));
        assertEquals("bipush", value.requiredString("expectedOpcode"));
        assertEquals(32L, value.requiredLong("expectedValue"));
        assertEquals(64L, value.requiredLong("replacementValue"));
        assertEquals(expectedOffset, value.requiredLong("expectedOffset"));
        assertEquals(context, value.requiredString("requiredContextStringConstant"));
        assertEquals(contextBefore, value.requiredLong("contextBefore"));
        assertEquals(0L, value.requiredLong("contextAfter"));
    }

    private static void assertExactRgbInversion(final BufferedImage release, final BufferedImage preview) {
        for (int y = 0; y < release.getHeight(); y++) {
            for (int x = 0; x < release.getWidth(); x++) {
                int sourcePixel = release.getRGB(x, y);
                int expectedPixel = (sourcePixel & 0xFF000000) | (~sourcePixel & 0x00FFFFFF);
                assertEquals(expectedPixel, preview.getRGB(x, y), "Preview atlas pixel " + x + "," + y);
            }
        }
    }
}
