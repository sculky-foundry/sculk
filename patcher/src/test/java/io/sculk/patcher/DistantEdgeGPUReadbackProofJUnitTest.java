package io.sculk.patcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.sun.source.tree.IfTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreeScanner;
import io.sculk.patcher.json.JSONParser;
import io.sculk.patcher.json.JSONValue;
import java.lang.reflect.Method;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Tag("unit")
@Timeout(value = 30, unit = TimeUnit.SECONDS)
final class DistantEdgeGPUReadbackProofJUnitTest {
    private static final int EXPECTED_PIXEL_ARGB = 0xFF00FF00;
    private static final Path BRIDGE_SOURCE = Path.of(
        "overlays", "client", "26.3", "src", "main", "java", "io", "sculk", "overlay", "client",
        "render", "SculkDistantEdgePreviewFilterRuntime.java"
    );
    private static final Path GATE_SOURCE = Path.of("overlays/shared-client/src/main/java/io/sculk/overlay/client/render/SculkDistantEdgeGPUProofGate.java");
    private static final Path PATCH_SET = Path.of("patches", "templates", "client-bootstrap.json");
    private static final Path OVERLAY_STUB_CATALOG_SOURCE = Path.of(
        "patcher", "src", "main", "java", "io", "sculk", "patcher", "overlay",
        "MinecraftOverlayStubCatalog.java"
    );
    private static final String COMMAND_ENCODER_STUB_PATH =
        "com/mojang/renderpearl/api/commands/CommandEncoder.java";
    private static final String GATE_CLASS_PATH =
        "io/sculk/overlay/client/render/SculkDistantEdgeGPUProofGate.class";

    @Test
    void activeRequiresPassedCompletedReadbackOfExpectedPixel(@TempDir final Path tempDirectory) throws Exception {
        BridgeProofAnalysis bridgeProof = analyseBridge();
        List<String> violations = new ArrayList<>();
        if (!Files.isRegularFile(GATE_SOURCE)) {
            violations.add("missing SculkDistantEdgeGPUProofGate");
        }
        if (!patchSetCopiesGateClass()) {
            violations.add("patch-set.json does not install SculkDistantEdgeGPUProofGate.class");
        }
        if (!bridgeProof.screenshotReadback()) {
            violations.add("missing Screenshot.takeScreenshot GPU readback");
        }
        if (!bridgeProof.pixelFlowsIntoGate()) {
            violations.add("missing NativeImage.getPixel(0, 0) -> proof gate linkage");
        }
        if (!bridgeProof.activeAnnouncementGuarded()) {
            violations.add("active announcement is not guarded by a PASSED proof");
        }
        if (bridgeProof.effectApplicationGuardedByProof()) {
            violations.add("GPU proof changes the existing render-distance activation path");
        }

        if (!violations.isEmpty()) {
            fail(
                "Exact-26.3 distant-edge active announcement lacks positive GPU readback proof:\n- "
                    + String.join("\n- ", violations)
                    + "\nRequired: status=PASSED, readbackCompleted=true, "
                    + "expectedArgb=actualArgb=0xFF00FF00."
            );
        }

        GateResult pending = invokeGate(tempDirectory, "pending");
        assertEquals("PENDING", pending.status());
        assertFalse(pending.readbackCompleted());
        assertFalse(pending.permitsActive());

        GateResult wrongPixel = invokeGate(tempDirectory, "fromReadback", 0xFFFF00FF);
        assertEquals("FAILED", wrongPixel.status());
        assertTrue(wrongPixel.readbackCompleted());
        assertEquals(EXPECTED_PIXEL_ARGB, wrongPixel.expectedPixelArgb());
        assertEquals(0xFFFF00FF, wrongPixel.actualPixelArgb());
        assertFalse(wrongPixel.permitsActive());

        GateResult expectedPixel = invokeGate(tempDirectory, "fromReadback", EXPECTED_PIXEL_ARGB);
        assertEquals("PASSED", expectedPixel.status());
        assertTrue(expectedPixel.readbackCompleted());
        assertEquals(EXPECTED_PIXEL_ARGB, expectedPixel.expectedPixelArgb());
        assertEquals(EXPECTED_PIXEL_ARGB, expectedPixel.actualPixelArgb());
        assertTrue(expectedPixel.permitsActive());
    }

    @Test
    void proofCommandsAreSubmittedBeforeReadback() throws Exception {
        assertEquals(
            List.of("clear", "clear", "draw", "copy", "submit", "readback"),
            analyseGPUProofSubmission(),
            "The proof method must submit its own recorded commands before starting dependent readback"
        );
    }

    @Test
    void realSceneCompositionCompilesAgainstStubAndSubmitsBeforeVanilla(
        @TempDir final Path tempDirectory
    ) throws Exception {
        assertCommandEncoderStubAcceptsSubmit(tempDirectory);
        assertEquals(
            List.of(
                "target=scratch.color",
                "source=main.color",
                "source=main.depth",
                "draw",
                "copy=scratch.color->main.color",
                "submit"
            ),
            analyseRealSceneComposition(),
            "Real-scene composition must draw main colour/depth into scratch, copy to main, and submit before vanilla"
        );
    }

    private static boolean patchSetCopiesGateClass() throws Exception {
        return JSONParser.parse(Files.readString(PATCH_SET))
            .asObject()
            .requiredArray("steps")
            .values()
            .stream()
            .map(JSONValue::asObject)
            .anyMatch(step -> "inject-client-distant-edge-gpu-proof-gate-class".equals(step.requiredString("id"))
                && "copyOwnedClass".equals(step.requiredString("type"))
                && GATE_CLASS_PATH.equals(step.requiredString("source"))
                && GATE_CLASS_PATH.equals(step.requiredString("target")));
    }

    private static BridgeProofAnalysis analyseBridge() throws Exception {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertTrue(compiler != null, "Distant-edge GPU proof test requires a full JDK");
        BridgeProofScanner scanner = new BridgeProofScanner();
        try (StandardJavaFileManager fileManager = compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8)) {
            JavacTask task = (JavacTask) compiler.getTask(
                null,
                fileManager,
                null,
                List.of("-proc:none"),
                null,
                fileManager.getJavaFileObjectsFromPaths(List.of(BRIDGE_SOURCE))
            );
            task.parse().forEach(unit -> scanner.scan(unit, false));
        }
        return scanner.result();
    }

    private static void assertCommandEncoderStubAcceptsSubmit(final Path tempDirectory) throws Exception {
        Path sources = tempDirectory.resolve("sources");
        Map<String, String> sourceFiles = Map.of(
            COMMAND_ENCODER_STUB_PATH, commandEncoderStub(),
            "com/mojang/renderpearl/api/commands/RenderPass.java",
                "package com.mojang.renderpearl.api.commands; public final class RenderPass {}",
            "com/mojang/renderpearl/api/textures/GpuTexture.java",
                "package com.mojang.renderpearl.api.textures; public final class GpuTexture {}",
            "com/mojang/renderpearl/api/textures/GpuTextureView.java",
                "package com.mojang.renderpearl.api.textures; public final class GpuTextureView {}",
            "org/joml/Vector4fc.java", "package org.joml; public interface Vector4fc {}",
            "SceneEncoderContract.java", """
                import com.mojang.renderpearl.api.commands.CommandEncoder;
                final class SceneEncoderContract {
                    static void publish(final CommandEncoder encoder) {
                        encoder.submit();
                    }
                }
                """
        );
        List<Path> compilationUnits = new ArrayList<>();
        for (Map.Entry<String, String> sourceFile : sourceFiles.entrySet()) {
            Path target = sources.resolve(sourceFile.getKey());
            Files.createDirectories(target.getParent());
            Files.writeString(target, sourceFile.getValue(), StandardCharsets.UTF_8);
            compilationUnits.add(target);
        }

        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertTrue(compiler != null, "Distant-edge composition test requires a full JDK");
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        Path classes = tempDirectory.resolve("classes");
        Files.createDirectories(classes);
        try (StandardJavaFileManager fileManager = compiler.getStandardFileManager(
            diagnostics,
            null,
            StandardCharsets.UTF_8
        )) {
            boolean compiled = compiler.getTask(
                null,
                fileManager,
                diagnostics,
                List.of("-proc:none", "--release", "25", "-d", classes.toString()),
                null,
                fileManager.getJavaFileObjectsFromPaths(compilationUnits)
            ).call();
            assertTrue(
                compiled,
                () -> "Exact-26.3 CommandEncoder compiler stub rejects scene submission: "
                    + diagnostics.getDiagnostics()
            );
        }
    }

    private static String commandEncoderStub() throws Exception {
        String compilerSource = Files.readString(
            OVERLAY_STUB_CATALOG_SOURCE,
            StandardCharsets.UTF_8
        );
        Pattern declaration = Pattern.compile(
            "write\\(root,\\s*\"" + Pattern.quote(COMMAND_ENCODER_STUB_PATH)
                + "\",\\s*\"\"\"\\R(.*?)\\R\\s*\"\"\"\\);",
            Pattern.DOTALL
        );
        Matcher match = declaration.matcher(compilerSource);
        assertTrue(match.find(), "Missing production CommandEncoder overlay compiler stub");
        return match.group(1).stripIndent();
    }

    private static List<String> analyseRealSceneComposition() throws Exception {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertTrue(compiler != null, "Distant-edge composition test requires a full JDK");
        RealSceneCompositionScanner scanner = new RealSceneCompositionScanner();
        try (StandardJavaFileManager fileManager = compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8)) {
            JavacTask task = (JavacTask) compiler.getTask(
                null,
                fileManager,
                null,
                List.of("-proc:none"),
                null,
                fileManager.getJavaFileObjectsFromPaths(List.of(BRIDGE_SOURCE))
            );
            task.parse().forEach(unit -> scanner.scan(unit, false));
        }
        return List.copyOf(scanner.events);
    }

    private static List<String> analyseGPUProofSubmission() throws Exception {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertTrue(compiler != null, "Distant-edge GPU proof test requires a full JDK");
        GPUProofSubmissionScanner scanner = new GPUProofSubmissionScanner();
        try (StandardJavaFileManager fileManager = compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8)) {
            JavacTask task = (JavacTask) compiler.getTask(
                null,
                fileManager,
                null,
                List.of("-proc:none"),
                null,
                fileManager.getJavaFileObjectsFromPaths(List.of(BRIDGE_SOURCE))
            );
            task.parse().forEach(unit -> scanner.scan(unit, false));
        }
        return List.copyOf(scanner.events);
    }

    private static GateResult invokeGate(
        final Path tempDirectory,
        final String methodName,
        final Object... arguments
    ) throws Exception {
        Path classes = tempDirectory.resolve("classes");
        if (!Files.isDirectory(classes)) {
            Files.createDirectories(classes);
            compileGate(classes);
        }
        try (URLClassLoader loader = new URLClassLoader(new java.net.URL[] {classes.toUri().toURL()})) {
            Class<?> gate = Class.forName(
                "io.sculk.overlay.client.render.SculkDistantEdgeGPUProofGate",
                true,
                loader
            );
            Method factory = arguments.length == 0
                ? gate.getDeclaredMethod(methodName)
                : gate.getDeclaredMethod(methodName, int.class);
            factory.setAccessible(true);
            Object result = factory.invoke(null, arguments);
            return new GateResult(
                invoke(result, "status").toString(),
                (boolean) invoke(result, "readbackCompleted"),
                (int) invoke(result, "expectedPixelArgb"),
                (int) invoke(result, "actualPixelArgb"),
                (boolean) invoke(result, "permitsActive")
            );
        }
    }

    private static void compileGate(final Path classes) throws Exception {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertTrue(compiler != null, "Distant-edge GPU proof test requires a full JDK");
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        try (StandardJavaFileManager fileManager = compiler.getStandardFileManager(
            diagnostics,
            null,
            StandardCharsets.UTF_8
        )) {
            boolean compiled = compiler.getTask(
                null,
                fileManager,
                diagnostics,
                List.of("-proc:none", "-d", classes.toString()),
                null,
                fileManager.getJavaFileObjectsFromPaths(List.of(GATE_SOURCE))
            ).call();
            assertTrue(compiled, () -> "Failed to compile distant-edge GPU proof gate: " + diagnostics.getDiagnostics());
        }
    }

    private static Object invoke(final Object target, final String methodName) throws Exception {
        Method method = target.getClass().getDeclaredMethod(methodName);
        method.setAccessible(true);
        return method.invoke(target);
    }

    private static boolean isCall(final MethodInvocationTree invocation, final String ownerAndMethod) {
        return invocation.getMethodSelect().toString().equals(ownerAndMethod);
    }

    private static boolean isZero(final Tree argument) {
        return argument instanceof LiteralTree literal && Integer.valueOf(0).equals(literal.getValue());
    }

    private static final class BridgeProofScanner extends TreeScanner<Void, Boolean> {
        private boolean screenshotReadback;
        private boolean pixelFlowsIntoGate;
        private boolean activeAnnouncementFound;
        private boolean unguardedActiveAnnouncement;
        private boolean effectApplicationGuardedByProof;

        @Override
        public Void visitIf(final IfTree conditional, final Boolean guarded) {
            boolean permitsActive = conditional.getCondition().toString().contains("permitsActive()");
            scan(conditional.getCondition(), guarded);
            scan(conditional.getThenStatement(), guarded || permitsActive);
            scan(conditional.getElseStatement(), guarded);
            return null;
        }

        @Override
        public Void visitMethodInvocation(final MethodInvocationTree invocation, final Boolean guarded) {
            if (isCall(invocation, "Screenshot.takeScreenshot")) {
                this.screenshotReadback = true;
            }
            if (isCall(invocation, "apply") && Boolean.TRUE.equals(guarded)) {
                this.effectApplicationGuardedByProof = true;
            }
            if (invocation.getMethodSelect().toString().endsWith(".fromReadback")
                && invocation.getArguments().size() == 1
                && invocation.getArguments().getFirst() instanceof MethodInvocationTree pixelRead
                && pixelRead.getMethodSelect().toString().endsWith(".getPixel")
                && pixelRead.getArguments().size() == 2
                && isZero(pixelRead.getArguments().get(0))
                && isZero(pixelRead.getArguments().get(1))) {
                this.pixelFlowsIntoGate = true;
            }
            return super.visitMethodInvocation(invocation, guarded);
        }

        @Override
        public Void visitLiteral(final LiteralTree literal, final Boolean guarded) {
            if (literal.getValue() instanceof String text && text.toLowerCase().contains("active")) {
                this.activeAnnouncementFound = true;
                if (!guarded) {
                    this.unguardedActiveAnnouncement = true;
                }
            }
            return super.visitLiteral(literal, guarded);
        }

        private BridgeProofAnalysis result() {
            return new BridgeProofAnalysis(
                this.screenshotReadback,
                this.pixelFlowsIntoGate,
                this.activeAnnouncementFound && !this.unguardedActiveAnnouncement,
                this.effectApplicationGuardedByProof
            );
        }
    }

    private static final class RealSceneCompositionScanner extends TreeScanner<Void, Boolean> {
        private final List<String> events = new ArrayList<>();

        @Override
        public Void visitMethod(final MethodTree method, final Boolean ignored) {
            if (method.getName().contentEquals("apply")) {
                scan(method.getBody(), true);
            }
            return null;
        }

        @Override
        public Void visitMethodInvocation(final MethodInvocationTree invocation, final Boolean insideApply) {
            if (Boolean.TRUE.equals(insideApply)) {
                String call = invocation.getMethodSelect().toString();
                if (call.equals("encoder.createRenderPass")
                    && invocation.getArguments().size() >= 2
                    && invocation.getArguments().get(1).toString().equals("scratchTarget.getColorTextureView()")) {
                    this.events.add("target=scratch.color");
                } else if (call.equals("pass.setUniform")
                    && invocation.getArguments().size() == 3
                    && invocation.getArguments().get(0) instanceof LiteralTree sampler) {
                    if ("InSampler".equals(sampler.getValue())
                        && invocation.getArguments().get(1).toString().equals("mainTarget.getColorTextureView()")) {
                        this.events.add("source=main.color");
                    } else if ("DepthSampler".equals(sampler.getValue())
                        && invocation.getArguments().get(1).toString().equals("mainTarget.getDepthTextureView()")) {
                        this.events.add("source=main.depth");
                    }
                } else if (call.equals("pass.draw")) {
                    this.events.add("draw");
                } else if (call.equals("encoder.copyTextureToTexture")
                    && invocation.getArguments().size() >= 2
                    && invocation.getArguments().get(0).toString().equals("scratchTarget.getColorTexture()")
                    && invocation.getArguments().get(1).toString().equals("mainTarget.getColorTexture()")) {
                    this.events.add("copy=scratch.color->main.color");
                } else if (call.equals("encoder.submit")) {
                    this.events.add("submit");
                }
            }
            return super.visitMethodInvocation(invocation, insideApply);
        }
    }

    private static final class GPUProofSubmissionScanner extends TreeScanner<Void, Boolean> {
        private final List<String> events = new ArrayList<>();

        @Override
        public Void visitMethod(final MethodTree method, final Boolean ignored) {
            if (method.getName().contentEquals("startGPUProof")) {
                scan(method.getBody(), true);
            }
            return null;
        }

        @Override
        public Void visitMethodInvocation(final MethodInvocationTree invocation, final Boolean insideProof) {
            if (Boolean.TRUE.equals(insideProof)) {
                String call = invocation.getMethodSelect().toString();
                if (call.equals("clear")) {
                    this.events.add("clear");
                } else if (call.equals("pass.draw")) {
                    this.events.add("draw");
                } else if (call.equals("encoder.copyTextureToTexture")) {
                    this.events.add("copy");
                } else if (call.equals("encoder.submit")) {
                    this.events.add("submit");
                } else if (call.equals("Screenshot.takeScreenshot")) {
                    this.events.add("readback");
                }
            }
            return super.visitMethodInvocation(invocation, insideProof);
        }
    }

    private record BridgeProofAnalysis(
        boolean screenshotReadback,
        boolean pixelFlowsIntoGate,
        boolean activeAnnouncementGuarded,
        boolean effectApplicationGuardedByProof
    ) {
    }

    private record GateResult(
        String status,
        boolean readbackCompleted,
        int expectedPixelArgb,
        int actualPixelArgb,
        boolean permitsActive
    ) {
    }
}
