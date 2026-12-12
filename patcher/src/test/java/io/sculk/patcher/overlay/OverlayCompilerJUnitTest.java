package io.sculk.patcher.overlay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.io.WorkspacePathValidator;
import java.lang.classfile.ClassFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class OverlayCompilerJUnitTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void clientOverlayClassesTargetMojangsJava25Runtime() throws Exception {
        Path workspace = this.temporaryDirectory.resolve("workspace");
        writeClientRuntimeSources(workspace, "26.2");

        List<Path> outputs = OverlayCompilerTestSupport.create(workspace).compile(
            workspace,
            "26.2",
            Set.of(RuntimeTarget.CLIENT),
            workspace.resolve(Path.of("_", "sessions", "test-session"))
        );

        for (Path output : outputs) {
            try (Stream<Path> paths = Files.walk(output)) {
                List<Path> classes = paths.filter(path -> path.toString().endsWith(".class")).toList();
                assertFalse(classes.isEmpty());
                for (Path classFile : classes) {
                    assertEquals(ClassFile.JAVA_25_VERSION, ClassFile.of().parse(classFile).majorVersion());
                }
            }
        }
    }

    @Test
    void replacesStubRootBeforeGeneratingTheExactVersionCatalog() throws Exception {
        Path workspace = this.temporaryDirectory.resolve("stale-stub-workspace");
        writeClientRuntimeSources(workspace, "26.2");
        Path sessionRoot = workspace.resolve(Path.of("_", "sessions", "stale-stub-session"));
        Path staleStub = sessionRoot.resolve(Path.of(
            "overlay-stubs",
            "26.2",
            "client-frontend",
            "obsolete",
            "RemovedMinecraftStub.java"
        ));
        writeSource(
            staleStub,
            "package obsolete; public final class RemovedMinecraftStub { }"
        );

        OverlayCompilerTestSupport.create(workspace).compile(
            workspace,
            "26.2",
            Set.of(RuntimeTarget.CLIENT),
            sessionRoot
        );

        assertFalse(Files.exists(staleStub));
    }

    private static void writeClientRuntimeSources(
        final Path workspace,
        final String version
    ) throws Exception {
        writeSource(
            workspace.resolve("overlays/shared-client-core/src/main/java/example/SharedClientCoreOverlay.java"),
            "package example; public final class SharedClientCoreOverlay { }"
        );
        writeSource(
            workspace.resolve("overlays/shared-client/src/main/java/example/SharedClientOverlay.java"),
            "package example; public final class SharedClientOverlay { }"
        );
        writeSource(
            workspace.resolve("overlays/client/" + version + "/src/main/java/example/VersionClientOverlay.java"),
            "package example; public final class VersionClientOverlay { }"
        );
        writeSource(
            workspace.resolve(
                "overlays/adapters/client/chunk/legacy-buffer/src/main/java/example/ChunkAdapterOverlay.java"
            ),
            "package example; public final class ChunkAdapterOverlay { }"
        );
        writeSource(
            workspace.resolve("overlays/shared-logical-server/src/main/java/example/SharedLogicalServerOverlay.java"),
            "package example; public final class SharedLogicalServerOverlay { }"
        );
        writeSource(
            workspace.resolve("overlays/shared-logical-server-minecraft/src/main/java/example/SharedMinecraftLogicalServerOverlay.java"),
            "package example; public final class SharedMinecraftLogicalServerOverlay { }"
        );
        writeSource(
            workspace.resolve("overlays/shared-integrated-server/src/main/java/example/SharedIntegratedOverlay.java"),
            "package example; public final class SharedIntegratedOverlay { }"
        );
        writeSource(
            workspace.resolve(
                "overlays/components/integrated-logical-server/" + version
                    + "/src/main/java/example/VersionIntegratedOverlay.java"
            ),
            "package example; public final class VersionIntegratedOverlay { }"
        );
    }

    private static void writeSource(final Path path, final String source) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, source);
    }
}
