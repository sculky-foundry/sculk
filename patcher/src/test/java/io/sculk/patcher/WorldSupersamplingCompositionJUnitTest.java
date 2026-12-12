package io.sculk.patcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

final class WorldSupersamplingCompositionJUnitTest {
    private static final String RUNTIME_SOURCE =
        "overlays/client/26.3/src/main/java/io/sculk/overlay/client/render/SculkWorldSupersamplingRuntime.java";
    private static final String FACADE_SOURCE =
        "overlays/client/26.3/src/main/java/io/sculk/overlay/client/render/SculkDistantEdgeAntialiasing.java";
    private static final String OPTION_SOURCE =
        "overlays/shared-client/src/main/java/io/sculk/overlay/client/render/SculkWorldSupersamplingOption.java";
    private static final String BLOCK_OUTLINE_RENDERER_SOURCE =
        "overlays/client/26.3/src/main/java/io/sculk/overlay/client/render/SculkBlockOutlineSupersamplingRenderer.java";
    private static final String PREVIEW_FILTER_SOURCE =
        "overlays/client/26.3/src/main/java/io/sculk/overlay/client/render/SculkDistantEdgePreviewFilterRuntime.java";
    private static final String PATCH_SET = "patches/client/26.3/patch-set.json";

    @Test
    void configuredScaleSelectsScaledWorldAndPreservesResolveColor() throws Exception {
        Path root = locateRepositoryRoot();
        String runtime = Files.readString(root.resolve(RUNTIME_SOURCE));
        String outlineRenderer = Files.readString(root.resolve(BLOCK_OUTLINE_RENDERER_SOURCE));
        String facade = Files.readString(root.resolve(FACADE_SOURCE));
        String previewFilter = Files.readString(root.resolve(PREVIEW_FILTER_SOURCE));
        String option = Files.readString(root.resolve(OPTION_SOURCE));
        String resolve = Files.readString(root.resolve(
            "patches/templates/render/shaders/core/world_supersample_resolve.fsh"
        ));
        String distantEdgeShader = Files.readString(root.resolve(
            "patches/templates/render/shaders/core/distant_edge_antialias.fsh"
        ));
        String patchSet = Files.readString(root.resolve(PATCH_SET));

        assertOrdered(runtime, List.of(
            "if (SculkWorldSupersamplingOption.enabled())",
            "int scalePercent = SculkWorldSupersamplingOption.scalePercent()",
            "ensureSupersampleTarget(nativeTarget, scalePercent)",
            "clearSupersampleTarget(clearColor)",
            "resizeWorldRenderer(renderer, supersampleTarget.width, supersampleTarget.height)",
            "supersamplingActive = true",
            "renderer.render(",
            "supersamplingActive = false",
            "resolveSupersampleTarget(nativeTarget)",
            "return true;"
        ));
        assertTrue(runtime.contains("scaledDimension(nativeTarget.width, scalePercent)")
                && runtime.contains("scaledDimension(nativeTarget.height, scalePercent)")
                && runtime.contains("(long) nativeDimension * scalePercent + 99L"),
            "Configured fractional dimensions must use the established ceiling calculation");
        assertTrue(runtime.contains("getClampToEdge(FilterMode.LINEAR)"),
            "The existing resolve sampler contract must remain linear");
        assertTrue(runtime.contains(".withBindGroupLayout(BindGroupLayouts.IN_SAMPLER)")
                && !runtime.contains("BindGroupLayout.builder()")
                && !runtime.contains(".withSampler("),
            "Snapshot 7 must use its owned IN_SAMPLER layout instead of the removed builder ABI");
        assertTrue(resolve.contains("vec4 cubicWeights(float phase)")
                && resolve.contains("weightsX = cubicWeights(fract(sourcePosition.x))")
                && resolve.contains("weightsY = cubicWeights(fract(sourcePosition.y))")
                && resolve.contains("resolved += sampleColor * weightsX[x] * weightsY[y]"),
            "Every configured scale must use the existing phase-correct bounded reconstruction filter");
        assertTrue(resolve.contains("fragColor = clamp(resolved, neighborhoodMin, neighborhoodMax);")
                && !resolve.contains("1.0);"),
            "The resolve must preserve sky alpha instead of forcing a different composition contract");
        assertTrue(resolve.startsWith(
                    "#version 330\n#extension GL_ARB_separate_shader_objects : require"
                )
                && resolve.contains("layout(location = 0) in vec2 texCoord;")
                && resolve.contains("layout(location = 0) out vec4 fragColor;")
                && distantEdgeShader.startsWith(
                    "#version 330\n#extension GL_ARB_separate_shader_objects : require"
                )
                && distantEdgeShader.contains("layout(location = 0) in vec2 texCoord;")
                && distantEdgeShader.contains("layout(location = 0) out vec4 fragColor;"),
            "Owned fullscreen shaders must match the exact 26.3 screen-quad GLSL/SPIR-V interface contract");
        assertTrue(runtime.contains("encoder.clearColorAndDepthTextures(")
                && runtime.contains("supersampleTarget.getColorTexture()")
                && runtime.contains("supersampleTarget.getDepthTexture()")
                && runtime.replace("\r\n", "\n").contains(
                    "supersampleTarget.getDepthTexture(),\n            0.0"
                )
                && !runtime.contains("seedSupersampleTarget"),
            "Each frame must start from the current colour and reverse-depth clear contract");
        String clearMethod = methodBody(runtime, "clearSupersampleTarget");
        assertOrdered(clearMethod, List.of(
            "CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder()",
            "encoder.clearColorAndDepthTextures(",
            "encoder.submit()"
        ));
        assertEquals(1, occurrences(clearMethod, "encoder.submit()"),
            "The supersample clear encoder must be submitted exactly once by the affected method");
        assertOrdered(runtime, List.of(
            "clearSupersampleTarget(clearColor)",
            "renderer.render("
        ));
        assertTrue(runtime.contains("return supersamplingActive ? supersampleTarget : renderer.mainRenderTarget();"),
            "Disabled mode must retain the native target while enabled drawing selects the owned target");

        assertTrue(option.contains("private static final int[] PERCENTAGES = {0, 125, 150, 200, 300, 400};")
                && option.contains("new OptionInstance.IntRange(0, PERCENTAGES.length - 1)")
                && option.contains("worldSupersamplingPercent")
                && option.contains("worldSupersampling2x")
                && option.contains("save("),
            "The persisted option scales and migration contract must remain unchanged");
        assertTrue(option.contains("\"Supersampling\"")
                && option.contains("Options.genericValueLabel(")
                && option.contains("index == 0 ? \"Disabled\" : PERCENTAGES[index] + \"%\"")
                && !option.contains("\"2X\""),
            "The option label must remain unambiguous");
        assertTrue(option.contains("Arrays.copyOf(vanillaOptions, vanillaOptions.length + 1)")
                && option.contains("qualityOptions[vanillaOptions.length] = OPTION;")
                && option.contains("optionsList.addSmall(qualityOptions);"),
            "The option must retain the final quality-grid slot");
        assertTrue(!option.contains("disableAfterFailure()")
                && runtime.contains("private static int failedScalePercent = -1;")
                && runtime.contains("if (scalePercent == failedScalePercent)")
                && runtime.contains("failedScalePercent = scalePercent;")
                && runtime.contains("failedScalePercent = -1;"),
            "A render failure must preserve the selected value and suppress only bounded retries");

        String sharedTemplate = Files.readString(root.resolve("patches/templates/client-bootstrap.json"));
        assertTrue(sharedTemplate.contains("\"id\": \"inject-client-world-supersampling-runtime-class\"")
                && sharedTemplate.contains(
                    "\"target\": \"io/sculk/overlay/client/render/SculkWorldSupersamplingRuntime.class\""
                ),
            "The isolated runtime must be packaged with the exact target");
        for (int offset : List.of(163, 176, 188)) {
            assertTrue(patchSet.contains("\"expectedInvokeOffset\": " + offset)
                    && patchSet.contains("\"replacementStaticName\": \"mainRenderTarget\""),
                "LevelRenderer main-target selection must remain exact at offset " + offset);
        }
        assertTrue(patchSet.contains("\"expectedInvokeOffset\": 191")
                && patchSet.contains("\"replacementStaticName\": \"addQualityWithSupersampling\""),
            "The option must remain at the exact final video-quality call");
        assertEquals(4, occurrences(patchSet, "\"replacementStaticName\": \"mainRenderTarget\""),
            "The three frame-graph imports and deferred clear must use the same target");
        assertTrue(runtime.contains("public static void submitBlockOutline(")
                && runtime.contains("outlineCaptureActive && SculkBlockOutlineSupersamplingRenderer.capture(")
                && runtime.contains("collector.submitShapeOutline(")
                && runtime.replace("\r\n", "\n").contains(
                    "color,\n            lineWidth,\n            translucent"
                ),
            "Disabled mode must delegate the exact vanilla outline width and submission");
        assertTrue(runtime.contains("if (!SculkWorldSupersamplingOption.enabled())")
                && runtime.contains("static boolean beginNativeBlockOutline(")
                && runtime.contains("static void finishNativeBlockOutline(")
                && runtime.contains("static void cancelNativeBlockOutline()"),
            "An enabled value must retain the analytic outline when the full supersample target falls back");
        assertOrdered(facade, List.of(
            "beginNativeBlockOutline(",
            "renderer.render(",
            "finishNativeBlockOutline(nativeTarget)"
        ));
        assertOrdered(previewFilter, List.of(
            "Matrix4f originalProjection = new Matrix4f(camera.projectionMatrix)",
            "Matrix4f jitteredProjection =",
            "beginNativeBlockOutline(",
            "renderer.render(",
            "apply(minecraft.gameRenderer.mainRenderTarget(), renderer, camera, jitteredProjection)",
            "finishNativeBlockOutline(nativeTarget)"
        ));
        assertTrue(previewFilter.replace("\r\n", "\n").contains(
                "beginNativeBlockOutline(\n            originalProjection,\n            jitteredProjection,\n            camera.viewRotationMatrix,"
            )
                && outlineRenderer.contains("projectionUvOffset(")
                && outlineRenderer.contains(
                    "(screenProjection.m20() - depthProjection.m20()) * 0.5F"
                )
                && outlineRenderer.contains(
                    "(screenProjection.m21() - depthProjection.m21()) * 0.5F"
                )
                && outlineRenderer.contains("depthUvOffsetX = depthUvOffset[0];")
                && outlineRenderer.contains("depthUvOffsetY = depthUvOffset[1];"),
            "The outline depth lookup must follow the temporal projection jitter without moving the vector");
        assertTrue(runtime.contains("captureFinalWorldProjection(")
                && runtime.contains("finalProjectionFor(")
                && runtime.contains("new Matrix4f(finalWorldProjection)")
                && facade.contains("camera.viewRotationMatrix,")
                && previewFilter.contains("camera.viewRotationMatrix,")
                && outlineRenderer.contains("viewProjection = screenProjection.mul(viewRotation);")
                && outlineRenderer.contains(
                    "new Matrix4f(viewProjection).mul(blockPose)"
                ),
            "The analytic outline must use the final bob-adjusted projection and camera rotation before the block pose");
        assertTrue(previewFilter.contains("cancelNativeBlockOutline()"),
            "A failed fallback render must discard captured outline state");
        assertTrue(outlineRenderer.contains("private static final float MINIMUM_LINE_WIDTH = 2.0F;")
                && outlineRenderer.contains("Math.max(lineWidth, MINIMUM_LINE_WIDTH)")
                && outlineRenderer.contains("private static boolean disabled;")
                && outlineRenderer.contains("RenderSystem.getCompiledPipeline(pipeline());")
                && outlineRenderer.contains("disableAfterFailure(exception);")
                && outlineRenderer.contains("vanilla outline rendering remains available")
                && outlineRenderer.contains("segments[offset + 6] = effectiveLineWidth;")
                && outlineRenderer.contains("shape.forAllEdges(")
                && outlineRenderer.contains("isCameraFacingEdge(edge, bounds, camera)")
                && !outlineRenderer.contains("FULL_BLOCK_EDGES")
                && outlineRenderer.contains("depthTarget.getDepthTextureView()")
                && outlineRenderer.contains("getClampToEdge(FilterMode.NEAREST)"),
            "Enabled mode must use a visible-shape, depth-aware analytic renderer with a two-pixel minimum width");
        assertOrdered(runtime, List.of(
            "RenderSystem.getCompiledPipeline(pipeline());",
            "ensureSupersampleTarget(nativeTarget, scalePercent);",
            "SculkBlockOutlineSupersamplingRenderer.beginFrame(",
            "renderer.render(",
            "supersamplingActive = false",
            "resolveSupersampleTarget(nativeTarget)",
            "SculkBlockOutlineSupersamplingRenderer.render(nativeTarget, supersampleTarget)",
            "return true;",
            "SculkBlockOutlineSupersamplingRenderer.endFrame()"
        ));
        String outlinePatch = patchStep(
            patchSet,
            "client-world-supersampling-block-outline-width"
        );
        assertTrue(outlinePatch.contains("\"methodName\": \"submitHitOutline\"")
                && outlinePatch.contains("\"expectedInvokeName\": \"submitShapeOutline\"")
                && outlinePatch.contains("\"expectedInvokeOffset\": 143")
                && outlinePatch.contains("\"replacementStaticName\": \"submitBlockOutline\"")
                && outlinePatch.contains("\"allowRepeatedTarget\": true"),
            "The outline-width adapter must replace only the exact normal block-outline submission");
        String alphaPatch = patchStep(patchSet, "client-block-outline-alpha-128");
        assertTrue(alphaPatch.contains("\"methodName\": \"submitBlockOutline\"")
                && alphaPatch.contains("\"expectedOpcode\": \"bipush\"")
                && alphaPatch.contains("\"expectedValue\": 102")
                && alphaPatch.contains("\"replacementValue\": 128")
                && alphaPatch.contains("\"expectedOffset\": 116"),
            "The normal selected-block outline must use the requested 128/255 alpha");
        String projectionPatch = patchStep(
            patchSet,
            "client-block-outline-final-world-projection"
        );
        assertTrue(projectionPatch.contains("\"expectedInvokeOffset\": 262")
                && projectionPatch.contains("\"replacementStaticName\": \"captureFinalWorldProjection\""),
            "The block outline must capture the exact final world projection before level rendering");

        String vectorShader = Files.readString(root.resolve(
            "patches/templates/render/shaders/core/block_outline_vector.fsh"
        ));
        assertTrue(vectorShader.startsWith(
                    "#version 330\n#extension GL_ARB_separate_shader_objects : require"
                )
                && vectorShader.contains("layout(location = 0) in vec2 texCoord;")
                && vectorShader.contains("layout(location = 0) out vec4 fragColor;")
                && vectorShader.contains("vec4 DepthInfo;")
                && vectorShader.contains("texture(DepthSampler, texCoord + DepthInfo.xy)")
                && vectorShader.contains("MINIMUM_DEPTH_TOLERANCE = 0.00002")
                && vectorShader.contains("max(abs(sceneDepth), abs(lineDepth)) * 0.000004")
                && vectorShader.contains("max(fwidth(distanceToLine) * 1.25, MINIMUM_FILTER_WIDTH)")
                && vectorShader.contains("0.5 - (distanceToLine - halfLineWidth) / filterWidth")
                && vectorShader.contains("float depthCoverage = 1.0 - smoothstep(")
                && vectorShader.contains("bestColor * bestAlpha")
                && !vectorShader.contains("VECTOR_SAMPLES_PER_AXIS")
                && !vectorShader.contains("sampleX")
                && !vectorShader.contains("sampleY")
                && runtime.indexOf("resolveSupersampleTarget(nativeTarget)")
                    < runtime.indexOf("SculkBlockOutlineSupersamplingRenderer.render(nativeTarget, supersampleTarget)")
                && outlineRenderer.contains("BlendFunction.TRANSLUCENT_PREMULTIPLIED_ALPHA"),
            "The outline must use continuous analytic coverage after the world has resolved");
        assertTrue(sharedTemplate.contains("inject-client-block-outline-supersampling-renderer-class")
                && sharedTemplate.contains("inject-client-block-outline-vector-shader")
                && !sharedTemplate.contains("block-outline-supersample-composite"),
            "The exact preview patch set must package only the analytic vector renderer and shader");
    }

    @Test
    void resizeFormatFailureAndCloseLifecycleRemainOwnedByTheSupersamplingRuntime() throws Exception {
        Path root = locateRepositoryRoot();
        String runtime = Files.readString(root.resolve(RUNTIME_SOURCE));
        String facade = Files.readString(root.resolve(FACADE_SOURCE));
        String patchSet = Files.readString(root.resolve(PATCH_SET));

        assertTrue(runtime.contains("supersampleTarget.width == width")
                && runtime.contains("supersampleTarget.height == height")
                && runtime.contains("supersampleTarget.getColorTexture().getFormat()")
                && runtime.contains("nativeTarget.getColorTexture().getFormat()")
                && runtime.contains("supersampleTarget.getDepthTexture().getFormat()")
                && runtime.contains("nativeTarget.getDepthTexture().getFormat()"),
            "Resize reuse must require matching dimensions, colour format, and depth format");
        assertOrdered(runtime, List.of(
            "failedScalePercent = scalePercent",
            "destroySupersampleTarget()",
            "SculkBlockOutlineSupersamplingRenderer.close()",
            "resizeWorldRenderer(renderer, nativeTarget.width, nativeTarget.height)",
            "WORLD_SUPERSAMPLING_RENDER_FAILED"
        ));
        assertTrue(occurrences(runtime, "SculkBlockOutlineSupersamplingRenderer.close()") == 3,
            "Failure, Disabled, and GameRenderer close must all release local outline GPU state");
        assertOrdered(runtime, List.of(
            "public static void close()",
            "supersamplingActive = false",
            "destroySupersampleTarget()",
            "pipeline = null"
        ));
        assertTrue(facade.contains("SculkWorldSupersamplingRuntime.renderAndResolve(")
                && facade.contains("return SculkWorldSupersamplingRuntime.mainRenderTarget(renderer);")
                && facade.contains("SculkWorldSupersamplingRuntime.close();"),
            "The exact-hook facade must delegate rendering, target selection, and resource close");
        assertTrue(patchSet.contains("\"id\": \"hook-client-distant-edge-antialiasing-close\"")
                && patchSet.contains("\"hookMethodName\": \"close\""),
            "GameRenderer close must continue releasing both owned render lifecycles");
    }

    @Test
    void stableBackportsKeepExactTargetClearsAndDepthConventions() throws Exception {
        Path root = locateRepositoryRoot();
        for (String version : List.of("26.1", "26.1.1", "26.1.2", "26.2", "26.3")) {
            String patchSet = Files.readString(root.resolve("patches/client/" + version + "/patch-set.json"));
            String clearPatch = patchStep(patchSet, "client-world-supersampling-clear-target");
            assertTrue(clearPatch.contains("\"expectedInvokeOffset\": 4")
                    && clearPatch.contains("\"replacementStaticName\": \"mainRenderTarget\""),
                version + " must clear the same target that its frame graph imports");
            int expectedRoutes = "26.3".equals(version) ? 4 : 8;
            assertEquals(expectedRoutes, occurrences(patchSet, "\"replacementStaticName\": \"mainRenderTarget\""), version);
        }
        for (String abi : List.of("26.1", "26.2", "26.3")) {
            String directory = abi.equals("26.3")
                ? "overlays/client/26.3/src/main/java/io/sculk/overlay/client/render/"
                : "overlays/adapters/client/render/blaze3d-" + abi
                    + "/src/main/java/io/sculk/overlay/client/render/";
            String runtime = Files.readString(root.resolve(directory + "SculkWorldSupersamplingRuntime.java"));
            String outline = Files.readString(root.resolve(directory + "SculkBlockOutlineSupersamplingRenderer.java"));
            String filter = Files.readString(root.resolve(directory + "SculkDistantEdgePreviewFilterRuntime.java"));
            boolean forwardDepth = abi.equals("26.1");
            assertEquals(!forwardDepth, outline.contains(".withShaderDefine(\"SCULK_REVERSE_DEPTH\")"), abi);
            assertEquals(forwardDepth, filter.contains(".withShaderDefine(\"SCULK_FORWARD_DEPTH\")"), abi);
            String clear = methodBody(runtime, "clearSupersampleTarget").replace("\r\n", "\n");
            assertTrue(clear.contains("supersampleTarget.getDepthTexture(),\n            "
                + (forwardDepth ? "1.0" : "0.0")), abi);
            assertEquals(!forwardDepth, clear.contains("encoder.submit()"), abi);
        }
        String outlineShader = Files.readString(root.resolve("patches/templates/render/shaders/core/block_outline_vector.fsh"));
        assertOrdered(outlineShader, List.of("#ifdef SCULK_REVERSE_DEPTH",
            "float occlusion = sceneDepth - lineDepth;", "#else",
            "float occlusion = lineDepth - sceneDepth;", "#endif"));
        String filterShader = Files.readString(root.resolve("patches/templates/render/shaders/core/distant_edge_antialias.fsh"));
        assertOrdered(filterShader, List.of("bool hasGeometry(float depth)", "#ifdef SCULK_FORWARD_DEPTH",
            "return depth < 1.0 - DEPTH_CLEAR_EPSILON;", "#else", "return depth > DEPTH_CLEAR_EPSILON;"));
    }

    private static void assertOrdered(final String source, final List<String> tokens) {
        int previous = -1;
        for (String token : tokens) {
            int current = source.indexOf(token, previous + 1);
            assertTrue(current > previous, "Missing or out-of-order production step: " + token);
            previous = current;
        }
    }

    private static int occurrences(final String text, final String token) {
        int count = 0;
        int offset = 0;
        while ((offset = text.indexOf(token, offset)) >= 0) {
            count++;
            offset += token.length();
        }
        return count;
    }

    private static String patchStep(final String patchSet, final String id) {
        int idOffset = patchSet.indexOf("\"id\": \"" + id + "\"");
        assertTrue(idOffset >= 0, "Missing patch step " + id);
        int openingBrace = patchSet.lastIndexOf('{', idOffset);
        int closingBrace = patchSet.indexOf('}', idOffset);
        assertTrue(openingBrace >= 0 && closingBrace > openingBrace, "Malformed patch step " + id);
        return patchSet.substring(openingBrace, closingBrace + 1);
    }

    private static String methodBody(final String source, final String methodName) {
        int declaration = source.indexOf("private static void " + methodName + "(");
        assertTrue(declaration >= 0, "Missing production method " + methodName);
        int openingBrace = source.indexOf('{', declaration);
        assertTrue(openingBrace >= 0, "Missing method body for " + methodName);
        int depth = 0;
        for (int index = openingBrace; index < source.length(); index++) {
            char character = source.charAt(index);
            if (character == '{') {
                depth++;
            } else if (character == '}' && --depth == 0) {
                return source.substring(openingBrace, index + 1);
            }
        }
        throw new AssertionError("Unterminated method body for " + methodName);
    }

    private static Path locateRepositoryRoot() {
        Path current = Path.of("").toAbsolutePath().normalize();
        while (current != null && !Files.isRegularFile(current.resolve("settings.gradle.kts"))) {
            current = current.getParent();
        }
        if (current == null) {
            throw new IllegalStateException("Cannot locate the Sculk repository root");
        }
        return current;
    }
}
