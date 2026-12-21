package io.sculk.patcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.capability.TargetCapabilityCatalogLoader;
import io.sculk.patcher.capability.TargetParityResult;
import io.sculk.patcher.capability.TargetParityVerifier;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.json.JSONParser;
import io.sculk.patcher.json.JSONValue;
import io.sculk.patcher.manifest.SupportedVersionsLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

final class TargetParityJUnitTest {
    private static final Set<String> LOGICAL_SERVER_DISTANCE_STEP_IDS = Set.of(
        "logical-server-view-distance-64-ceiling",
        "logical-server-player-ticket-radius-64",
        "logical-server-chunk-level-generation-base-65",
        "logical-server-chunk-level-status-base-65",
        "logical-server-full-status-entity-threshold-63",
        "logical-server-full-status-block-threshold-64",
        "logical-server-full-status-border-threshold-65",
        "logical-server-full-status-inaccessible-level-65",
        "logical-server-full-status-block-level-64",
        "logical-server-full-status-entity-level-63",
        "logical-server-entity-ticking-level-63",
        "logical-server-block-ticking-level-64",
        "logical-server-chunk-level-max-base-65"
    );

    @Test
    void repositoryStableTargetsHaveExactFeatureParity() throws Exception {
        Path workspace = Path.of(".").toAbsolutePath().normalize();
        TargetParityResult result = new TargetParityVerifier(new WorkspacePathValidator()).verify(
            workspace,
            new SupportedVersionsLoader().load(workspace.resolve(Path.of("manifests", "supported-versions.json"))),
            new TargetCapabilityCatalogLoader().load(workspace.resolve(Path.of("manifests", "target-capabilities.json")))
        );
        assertEquals(List.of("26.1", "26.1.1", "26.1.2", "26.2", "26.3", "26.4"), result.stableVersions());
        assertTrue(result.previewVersions().isEmpty());
        assertEquals(20, result.capabilityCount());
        assertEquals(18, result.adapterCount());
        assertEquals(
            workspace.resolve(Path.of("build", "reports", "sculk", "minecraft-compatibility-matrix.json")),
            result.compatibilityMatrix()
        );
        assertTrue(Files.isRegularFile(result.compatibilityMatrix()));
        String matrix = Files.readString(result.compatibilityMatrix());
        assertTrue(matrix.contains("\"minecraftVersion\": \"26.3\""));
        assertTrue(matrix.contains("\"world-supersampling\": \"experimental\""));
        String stableRows = matrix.substring(0, matrix.indexOf("\"minecraftVersion\": \"26.3\""));
        assertTrue(stableRows.contains("\"world-supersampling\": \"experimental\""));
        assertTrue(result.patchStepCounts().get("client") > result.patchStepCounts().get("server"));
    }

    @Test
    void stableClientTemplateOwnsTheExactMeshSchedulerContract() throws Exception {
        List<JSONValue.JSONObject> steps = templateSteps(
            Path.of("patches", "templates", "client-bootstrap.json")
        );
        Set<String> ownedClasses = steps.stream()
            .filter(step -> "copyOwnedClass".equals(step.requiredString("type")))
            .map(step -> step.requiredString("target"))
            .filter(target -> target.contains("MeshTaskQueue")
                || target.contains("SculkSectionTaskDynamicQueue"))
            .collect(Collectors.toUnmodifiableSet());
        assertEquals(Set.of(
            "io/sculk/overlay/client/mesh/SculkStableMeshTaskQueue.class",
            "io/sculk/overlay/client/mesh/SculkStableMeshTaskQueue$TaskAdapter.class",
            "io/sculk/overlay/client/mesh/SculkStableMeshTaskQueue$TaskHeap.class",
            "net/minecraft/client/renderer/chunk/SculkSectionTaskDynamicQueue.class",
            "net/minecraft/client/renderer/chunk/SculkSectionTaskDynamicQueue$MinecraftTaskAdapter.class"
        ), ownedClasses);

        JSONValue.JSONObject replacement = steps.stream()
            .filter(step -> "client-mesh-task-stable-priority-queue".equals(step.requiredString("id")))
            .findFirst()
            .orElseThrow();
        assertEquals("bytecodeReplaceExactInstantiation", replacement.requiredString("type"));
        assertEquals(5L, replacement.requiredLong("expectedNewOffset"));
        assertEquals(9L, replacement.requiredLong("expectedConstructorOffset"));
        assertEquals(
            "net/minecraft/client/renderer/chunk/SectionTaskDynamicQueue",
            replacement.requiredString("expectedType")
        );
        assertEquals(
            "net/minecraft/client/renderer/chunk/SculkSectionTaskDynamicQueue",
            replacement.requiredString("replacementType")
        );
    }

    @Test
    void compatibilityNormalizationRequiresEveryExactDeclaredStep() throws Exception {
        Path root = Path.of(".").toAbsolutePath().normalize();
        var catalog = new TargetCapabilityCatalogLoader().load(root.resolve("manifests/target-capabilities.json"));
        var versions = new SupportedVersionsLoader().load(root.resolve("manifests/supported-versions.json"));
        var declarations = new java.util.LinkedHashMap<>(catalog.compatibilitySteps());
        String feature = "client.ui.sculk-menu-theme";
        var group = declarations.get("26.3").get(feature);
        var steps = new java.util.LinkedHashMap<>(group.steps());
        steps.put("client-frontend:missing-hook", "bytecodeHook");
        declarations.put("26.3", Map.of(feature,
            new io.sculk.patcher.capability.TargetCapabilityCatalog.CompatibilitySteps(group.reason(), steps)));
        var invalid = new io.sculk.patcher.capability.TargetCapabilityCatalog(
            catalog.componentCapabilities(), catalog.semantics(), catalog.previewDeltas(), declarations);
        var failure = org.junit.jupiter.api.Assertions.assertThrows(PatcherException.class,
            () -> new TargetParityVerifier(new WorkspacePathValidator()).verify(root, versions, invalid));
        assertTrue(failure.getMessage().contains("Exact compatibility step missing or changed"));
    }

    @Test
    void compatibilityNormalizationDoesNotHideUndeclaredSteps() throws Exception {
        Path root = Path.of(".").toAbsolutePath().normalize();
        var catalog = new TargetCapabilityCatalogLoader().load(root.resolve("manifests/target-capabilities.json"));
        var versions = new SupportedVersionsLoader().load(root.resolve("manifests/supported-versions.json"));
        var declarations = new java.util.LinkedHashMap<>(catalog.compatibilitySteps());
        declarations.remove("26.3");
        var invalid = new io.sculk.patcher.capability.TargetCapabilityCatalog(
            catalog.componentCapabilities(), catalog.semantics(), catalog.previewDeltas(), declarations);
        var failure = org.junit.jupiter.api.Assertions.assertThrows(PatcherException.class,
            () -> new TargetParityVerifier(new WorkspacePathValidator()).verify(root, versions, invalid));
        assertTrue(failure.getMessage().contains("Stable feature parity mismatch"));
    }

    @Test
    void stableClientMeshSchedulerUsesTheExactVersionAbi() throws Exception {
        String legacyConstructor = "(Lnet/minecraft/client/multiplayer/ClientLevel;"
            + "Lnet/minecraft/client/renderer/LevelRenderer;Lnet/minecraft/TracingExecutor;"
            + "Lnet/minecraft/client/renderer/RenderBuffers;"
            + "Lnet/minecraft/client/renderer/chunk/SectionCompiler;)V";
        for (String version : List.of("26.1", "26.1.1", "26.1.2")) {
            List<JSONValue.JSONObject> overrides = patchOverrides(version);
            JSONValue.JSONObject replacement = step(overrides, "client-mesh-task-stable-priority-queue");
            assertEquals(legacyConstructor, replacement.requiredString("methodDescriptor"));
            assertEquals(
                "net/minecraft/client/renderer/chunk/CompileTaskDynamicQueue",
                replacement.requiredString("expectedType")
            );
            assertEquals(
                "net/minecraft/client/renderer/chunk/SculkCompileTaskDynamicQueue",
                replacement.requiredString("replacementType")
            );
            assertEquals(
                "net/minecraft/client/renderer/chunk/SculkCompileTaskDynamicQueue.class",
                step(overrides, "inject-client-minecraft-mesh-queue-class").requiredString("source")
            );
            assertEquals(
                "net/minecraft/client/renderer/chunk/SculkCompileTaskDynamicQueue$MinecraftTaskAdapter.class",
                step(overrides, "inject-client-minecraft-mesh-adapter-class").requiredString("source")
            );
        }

        for (String version : List.of("26.2", "26.3")) {
            List<JSONValue.JSONObject> overrides = patchOverrides(version);
            assertTrue(overrides.stream().noneMatch(step ->
                "client-mesh-task-stable-priority-queue".equals(step.requiredString("id"))
                    || "inject-client-minecraft-mesh-queue-class".equals(step.requiredString("id"))
                    || "inject-client-minecraft-mesh-adapter-class".equals(step.requiredString("id"))
            ));
        }
    }

    @Test
    void integratedAndDedicatedComponentsInjectTheSameParallelRuntimeContract() throws Exception {
        Set<String> requiredClasses = Set.of(
            "io/sculk/overlay/logicalserver/runtime/SculkChunkPacketEncodingPipeline.class",
            "io/sculk/overlay/logicalserver/runtime/SculkAdaptiveParallelPolicy.class",
            "io/sculk/overlay/logicalserver/runtime/SculkAdaptiveParallelPolicy$PreferredMode.class",
            "io/sculk/overlay/logicalserver/runtime/SculkAdaptiveParallelPolicy$MetricsSnapshot.class",
            "io/sculk/overlay/logicalserver/runtime/SculkLogicalServerChunkPriority.class",
            "io/sculk/overlay/logicalserver/runtime/SculkLogicalServerDiagnostics.class",
            "io/sculk/overlay/logicalserver/runtime/SculkServerTickMetrics.class",
            "io/sculk/overlay/logicalserver/runtime/SculkLogicalServerParallelRuntime$AdmissionManagedTask.class",
            "io/sculk/overlay/logicalserver/runtime/SculkLogicalServerParallelRuntime.class",
            "io/sculk/overlay/logicalserver/runtime/SculkLogicalServerParallelRuntime$AdmissionFutureTask.class",
            "io/sculk/overlay/logicalserver/runtime/SculkLogicalServerParallelRuntimeManager.class",
            "io/sculk/overlay/logicalserver/runtime/SculkLogicalServerRuntimeState.class",
            "io/sculk/overlay/logicalserver/runtime/SculkLogicalServerWorkDisposition.class",
            "io/sculk/overlay/logicalserver/runtime/SculkPlayerChunkSendPipeline.class"
        );
        Path integratedTemplate = Path.of("patches", "templates", "integrated-logical-server-foundation.json");
        Path serverTemplate = Path.of("patches", "templates", "server-bootstrap.json");
        assertEquals(requiredClasses, copiedLogicalServerClasses(integratedTemplate));
        assertEquals(requiredClasses, copiedLogicalServerClasses(serverTemplate));
        assertTickHooks(integratedTemplate, "net/minecraft/client/server/IntegratedServer.class", 254, 96);
        assertTickHooks(serverTemplate, "net/minecraft/server/MinecraftServer.class", 274, 100);
        assertEquals(chunkSelectionContract(integratedTemplate), chunkSelectionContract(serverTemplate));
        assertEquals(
            chunkPacketEncodingContract(integratedTemplate),
            chunkPacketEncodingContract(serverTemplate)
        );
        assertEquals(
            logicalServerDistanceContracts(integratedTemplate),
            logicalServerDistanceContracts(serverTemplate)
        );
        for (JSONValue.JSONObject step : templateSteps(integratedTemplate)) {
            if (LOGICAL_SERVER_DISTANCE_STEP_IDS.contains(step.requiredString("id"))) {
                assertTrue(step.optional("containerJar").isEmpty());
            }
        }
        for (JSONValue.JSONObject step : templateSteps(serverTemplate)) {
            if (LOGICAL_SERVER_DISTANCE_STEP_IDS.contains(step.requiredString("id"))) {
                assertEquals(
                    "META-INF/versions/{{officialSourceVersion}}/server-{{officialSourceVersion}}.jar",
                    step.requiredString("containerJar")
                );
            }
        }
        assertEquals(Set.of("drainParallelRuntime", "stopParallelRuntime"), parallelHookMethods(integratedTemplate));
        assertEquals(
            Set.of("startParallelRuntime", "drainParallelRuntime", "stopParallelRuntime"),
            parallelHookMethods(serverTemplate)
        );
        for (String version : List.of("26.1", "26.1.1", "26.1.2", "26.2", "26.3")) {
            String marker = Files.readString(Path.of(
                "overlays", "components", "integrated-logical-server", version,
                "src", "main", "java", "io", "sculk", "overlay", "integrated",
                "SculkIntegratedServerMarker.java"
            ));
            assertTrue(marker.contains("SculkIntegratedServerRuntimeBootstrap.startParallelRuntime();"));
            assertEquals(
                chunkSelectionHash(Path.of("patches", "components", "integrated-logical-server", version, "patch-set.json")),
                chunkSelectionHash(Path.of("patches", "server", version, "patch-set.json"))
            );
        }
    }

    @Test
    void dedicatedServerPublishesTheSculkProtocolBrand() throws Exception {
        List<JSONValue.JSONObject> serverSteps = templateSteps(
            Path.of("patches", "templates", "server-bootstrap.json")
        );
        JSONValue.JSONObject brand = step(
            serverSteps,
            "brand-server-protocol"
        );
        assertEquals("replaceExactStringConstant", brand.requiredString("type"));
        assertEquals("net/minecraft/server/MinecraftServer.class", brand.requiredString("targetClass"));
        assertEquals("getServerModName", brand.requiredString("methodName"));
        assertEquals("()Ljava/lang/String;", brand.requiredString("methodDescriptor"));
        assertEquals("vanilla", brand.requiredString("expectedValue"));
        assertEquals("Sculk", brand.requiredString("replacementValue"));

        JSONValue.JSONObject startup = step(serverSteps, "brand-server-startup-version");
        assertEquals("replaceExactStringConstant", startup.requiredString("type"));
        assertEquals(
            "net/minecraft/server/dedicated/DedicatedServer.class",
            startup.requiredString("targetClass")
        );
        assertEquals("initServer", startup.requiredString("methodName"));
        assertEquals("()Z", startup.requiredString("methodDescriptor"));
        assertEquals(
            "Starting minecraft server version {}",
            startup.requiredString("expectedValue")
        );
        assertEquals("Sculk {{minecraftDisplayVersion}}", startup.requiredString("replacementValue"));
    }

    private static Set<String> copiedLogicalServerClasses(final Path template) throws Exception {
        return templateSteps(template).stream()
            .filter(step -> "copyOwnedClass".equals(step.requiredString("type")))
            .map(step -> step.requiredString("target"))
            .filter(target -> target.startsWith("io/sculk/overlay/logicalserver/runtime/"))
            .collect(Collectors.toUnmodifiableSet());
    }

    private static void assertTickHooks(
        final Path template, final String owner, final int finishOffset, final int pauseOffset
    ) throws Exception {
        List<JSONValue.JSONObject> hooks = templateSteps(template).stream()
            .filter(step -> step.optional("methodName").isPresent() && "tickServer".equals(step.requiredString("methodName")))
            .toList();
        assertEquals(
            List.of("finishServerTick", "pauseServerTick", "drainParallelRuntime"),
            hooks.stream().map(step -> step.requiredString("hookMethodName")).toList()
        );
        for (var hook : hooks) {
            assertEquals(owner, hook.requiredString("targetClass"));
            assertEquals("(Ljava/util/function/BooleanSupplier;)V", hook.requiredString("methodDescriptor"));
            assertEquals(hooks.getLast().requiredString("hookClass"), hook.requiredString("hookClass"));
            assertEquals("()V", hook.requiredString("hookMethodDescriptor"));
        }
        for (int i = 0; i < 2; i++) {
            assertEquals("bytecodeHookAtOffset", hooks.get(i).requiredString("type"));
            assertEquals("return", hooks.get(i).requiredString("expectedOpcode"));
            assertEquals(i == 0 ? finishOffset : pauseOffset, hooks.get(i).requiredLong("expectedOffset"));
        }
    }

    private static Set<String> parallelHookMethods(final Path template) throws Exception {
        return templateSteps(template).stream()
            .filter(step -> "bytecodeHook".equals(step.requiredString("type")))
            .map(step -> step.requiredString("hookMethodName"))
            .filter(name -> name.endsWith("ParallelRuntime"))
            .collect(Collectors.toUnmodifiableSet());
    }

    private static List<String> chunkSelectionContract(final Path template) throws Exception {
        JSONValue.JSONObject step = templateSteps(template).stream()
            .filter(candidate -> "logical-server-chunk-send-priority-selection".equals(candidate.requiredString("id")))
            .findFirst()
            .orElseThrow();
        return List.of(
            step.requiredString("type"),
            step.requiredString("targetClass"),
            step.requiredString("methodName"),
            step.requiredString("methodDescriptor"),
            step.requiredString("replacementStaticOwner"),
            step.requiredString("replacementStaticName"),
            step.requiredString("replacementStaticDescriptor")
        );
    }

    private static List<String> chunkPacketEncodingContract(final Path template) throws Exception {
        JSONValue.JSONObject step = templateSteps(template).stream()
            .filter(candidate -> "logical-server-chunk-packet-section-encoding".equals(
                candidate.requiredString("id")
            ))
            .findFirst()
            .orElseThrow();
        return List.of(
            step.requiredString("type"),
            step.requiredString("targetClass"),
            step.requiredString("methodName"),
            step.requiredString("methodDescriptor"),
            step.requiredString("expectedInvokeOpcode"),
            step.requiredString("expectedInvokeOwner"),
            step.requiredString("expectedInvokeName"),
            step.requiredString("expectedInvokeDescriptor"),
            Long.toString(step.requiredLong("expectedInvokeOffset")),
            step.requiredString("replacementStaticOwner"),
            step.requiredString("replacementStaticName"),
            step.requiredString("replacementStaticDescriptor")
        );
    }

    private static Map<String, List<String>> logicalServerDistanceContracts(final Path template) throws Exception {
        Map<String, List<String>> contracts = templateSteps(template).stream()
            .filter(step -> LOGICAL_SERVER_DISTANCE_STEP_IDS.contains(step.requiredString("id")))
            .collect(Collectors.toUnmodifiableMap(
                step -> step.requiredString("id"),
                step -> List.of(
                    step.requiredString("type"),
                    step.requiredString("targetClass"),
                    step.requiredString("methodName"),
                    step.requiredString("methodDescriptor"),
                    step.requiredString("expectedOpcode"),
                    Long.toString(step.requiredLong("expectedValue")),
                    Long.toString(step.requiredLong("replacementValue")),
                    Long.toString(step.requiredLong("expectedOffset"))
                )
            ));
        assertEquals(LOGICAL_SERVER_DISTANCE_STEP_IDS, contracts.keySet());
        return contracts;
    }

    private static String chunkSelectionHash(final Path patchSet) throws Exception {
        return JSONParser.parse(Files.readString(patchSet))
            .asObject()
            .requiredArray("stepOverrides")
            .values()
            .stream()
            .map(JSONValue::asObject)
            .filter(step -> "logical-server-chunk-send-priority-selection".equals(step.requiredString("id")))
            .map(step -> step.requiredString("expectedClassSha256"))
            .findFirst()
            .orElseThrow();
    }

    private static List<JSONValue.JSONObject> templateSteps(final Path template) throws Exception {
        return JSONParser.parse(Files.readString(template))
            .asObject()
            .requiredArray("steps")
            .values()
            .stream()
            .map(JSONValue::asObject)
            .toList();
    }

    private static List<JSONValue.JSONObject> patchOverrides(final String version) throws Exception {
        return JSONParser.parse(Files.readString(Path.of("patches", "client", version, "patch-set.json")))
            .asObject()
            .requiredArray("stepOverrides")
            .values()
            .stream()
            .map(JSONValue::asObject)
            .toList();
    }

    private static JSONValue.JSONObject step(final List<JSONValue.JSONObject> steps, final String id) {
        return steps.stream()
            .filter(step -> id.equals(step.requiredString("id")))
            .findFirst()
            .orElseThrow(() -> new AssertionError("Missing patch step " + id));
    }
}
