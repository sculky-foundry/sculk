package io.sculk.patcher;

import io.sculk.patcher.patch.AssembledRuntimeJVMVerificationResult;
import io.sculk.patcher.patch.AssembledRuntimeJVMVerifier;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.tools.JavaCompiler;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Tag("unit")
@Timeout(30L)
final class AssembledRuntimeJVMVerifierJUnitTest {
    private static final String INITIALIZATION_PROPERTY = "sculk.test.jvmVerifier.initialized";

    @TempDir
    Path tempRoot;

    @AfterEach
    void clearInitializationMarker() {
        System.clearProperty(INITIALIZATION_PROPERTY);
    }

    @Test
    void verifiesExactClassesWithoutInitialization() throws Exception {
        Map<String, byte[]> classes = compileFixture(this.tempRoot.resolve("valid"));
        AssembledRuntimeJVMVerificationResult result = new AssembledRuntimeJVMVerifier().verify(
            classes,
            Set.of("fixture/Child.class", "fixture/Base.class"),
            "valid fixture"
        );

        Assertions.assertEquals(
            List.of("fixture/Base.class", "fixture/Child.class"),
            result.verifiedClassEntries(),
            "verification evidence should use deterministic class-entry order"
        );
        Assertions.assertNull(
            System.getProperty(INITIALIZATION_PROPERTY),
            "JVM verification must not execute target class initializers"
        );
    }

    @Test
    void preservesLinkageErrorsRaisedByJvmVerification() throws Exception {
        Map<String, byte[]> classes = compileFixture(this.tempRoot.resolve("linkage-error"));
        classes.put("fixture/Child.class", classes.get("fixture/Base.class"));

        Assertions.assertThrows(
            LinkageError.class,
            () -> new AssembledRuntimeJVMVerifier().verify(
                classes,
                Set.of("fixture/Child.class"),
                "linkage error fixture"
            )
        );
    }

    @Test
    void failsClosedWhenHierarchyClosureIsMissing() throws Exception {
        Map<String, byte[]> classes = compileFixture(this.tempRoot.resolve("missing-hierarchy"));
        classes.remove("fixture/Base.class");

        NoClassDefFoundError failure = Assertions.assertThrows(
            NoClassDefFoundError.class,
            () -> new AssembledRuntimeJVMVerifier().verify(classes, Set.of("fixture/Child.class"), "missing hierarchy fixture")
        );
        Assertions.assertTrue(failure.getMessage().contains("fixture/Base"));
    }

    @Test
    void resolvesHierarchyFromExplicitExternalClasspath() throws Exception {
        Path workspace = this.tempRoot.resolve("external-hierarchy");
        Map<String, byte[]> classes = compileFixture(workspace);
        classes.remove("fixture/Base.class");

        AssembledRuntimeJVMVerificationResult result = new AssembledRuntimeJVMVerifier().verify(
            classes,
            Set.of("fixture/Child.class"),
            "external hierarchy fixture",
            List.of(workspace.resolve("classes"))
        );
        Assertions.assertEquals(List.of("fixture/Child.class"), result.verifiedClassEntries());
        Assertions.assertNull(System.getProperty(INITIALIZATION_PROPERTY));
    }

    @Test
    void rejectsMalformedExactClassBytes() throws Exception {
        Map<String, byte[]> classes = compileFixture(this.tempRoot.resolve("malformed"));
        byte[] valid = classes.get("fixture/Child.class");
        classes.put("fixture/Child.class", Arrays.copyOf(valid, valid.length - 7));

        PatcherException failure = Assertions.assertThrows(
            PatcherException.class,
            () -> new AssembledRuntimeJVMVerifier().verify(classes, Set.of("fixture/Child.class"), "malformed fixture")
        );
        Assertions.assertTrue(failure.getMessage().contains("SCULK-JVM-001"));
        Assertions.assertTrue(failure.getMessage().contains("Class-File API"));
    }

    @Test
    void failsClosedWhenOwnedNestedClassIsMissingFromThePatchScope() throws Exception {
        Map<String, byte[]> classes = compileOwnedNestedFixture(this.tempRoot.resolve("missing-owned-nested"));
        classes.remove("io/sculk/fixture/Startup$MemorySettings.class");

        PatcherException failure = Assertions.assertThrows(
            PatcherException.class,
            () -> new AssembledRuntimeJVMVerifier().verify(
                classes,
                Set.of("io/sculk/fixture/Startup.class"),
                "missing owned nested fixture"
            )
        );
        Assertions.assertTrue(failure.getMessage().contains("SCULK-JVM-001"));
        Assertions.assertTrue(failure.getMessage().contains("Startup$MemorySettings.class"));
        Assertions.assertTrue(failure.getMessage().contains("exact patch scope"));
    }

    private static Map<String, byte[]> compileFixture(final Path workspace) throws IOException {
        Path sourceRoot = workspace.resolve("src");
        Path classesRoot = workspace.resolve("classes");
        Files.createDirectories(sourceRoot.resolve("fixture"));
        Files.createDirectories(classesRoot);
        Files.writeString(sourceRoot.resolve("fixture/Base.java"), """
            package fixture;

            public class Base {
                static {
                    System.setProperty("sculk.test.jvmVerifier.initialized", "true");
                }
            }
            """, StandardCharsets.UTF_8);
        Files.writeString(sourceRoot.resolve("fixture/Child.java"), """
            package fixture;

            public final class Child extends Base {
                public int value() {
                    return 42;
                }
            }
            """, StandardCharsets.UTF_8);

        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        Assertions.assertNotNull(compiler, "JDK compiler is required for assembled runtime JVM verifier tests");
        List<Path> sources = List.of(
            sourceRoot.resolve("fixture/Base.java"),
            sourceRoot.resolve("fixture/Child.java")
        );
        ByteArrayOutputStream diagnostics = new ByteArrayOutputStream();
        try (StandardJavaFileManager fileManager = compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8)) {
            boolean compiled = compiler.getTask(
                new PrintWriter(diagnostics, true, StandardCharsets.UTF_8),
                fileManager,
                null,
                List.of("--release", "26", "-d", classesRoot.toString()),
                null,
                fileManager.getJavaFileObjectsFromPaths(sources)
            ).call();
            Assertions.assertTrue(compiled, () -> "Failed to compile JVM verification fixture:\n" + diagnostics);
        }

        Map<String, byte[]> classes = new LinkedHashMap<>();
        classes.put("fixture/Base.class", Files.readAllBytes(classesRoot.resolve("fixture/Base.class")));
        classes.put("fixture/Child.class", Files.readAllBytes(classesRoot.resolve("fixture/Child.class")));
        return classes;
    }

    private static Map<String, byte[]> compileOwnedNestedFixture(final Path workspace) throws IOException {
        Path sourceRoot = workspace.resolve("src");
        Path classesRoot = workspace.resolve("classes");
        Path packageRoot = sourceRoot.resolve(Path.of("io", "sculk", "fixture"));
        Files.createDirectories(packageRoot);
        Files.createDirectories(classesRoot);
        Path source = packageRoot.resolve("Startup.java");
        Files.writeString(source, """
            package io.sculk.fixture;

            public final class Startup {
                private static final MemorySettings SETTINGS = MemorySettings.create();

                public static int maximumMemory() {
                    return SETTINGS.maximumMemory();
                }

                public record MemorySettings(int maximumMemory) {
                    private static MemorySettings create() {
                        return new MemorySettings(2048);
                    }
                }
            }
            """, StandardCharsets.UTF_8);

        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        Assertions.assertNotNull(compiler, "JDK compiler is required for assembled runtime JVM verifier tests");
        ByteArrayOutputStream diagnostics = new ByteArrayOutputStream();
        try (StandardJavaFileManager fileManager = compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8)) {
            boolean compiled = compiler.getTask(
                new PrintWriter(diagnostics, true, StandardCharsets.UTF_8),
                fileManager,
                null,
                List.of("--release", "26", "-d", classesRoot.toString()),
                null,
                fileManager.getJavaFileObjectsFromPaths(List.of(source))
            ).call();
            Assertions.assertTrue(compiled, () -> "Failed to compile nested JVM verification fixture:\n" + diagnostics);
        }

        Path classRoot = classesRoot.resolve(Path.of("io", "sculk", "fixture"));
        Map<String, byte[]> classes = new LinkedHashMap<>();
        classes.put(
            "io/sculk/fixture/Startup.class",
            Files.readAllBytes(classRoot.resolve("Startup.class"))
        );
        classes.put(
            "io/sculk/fixture/Startup$MemorySettings.class",
            Files.readAllBytes(classRoot.resolve("Startup$MemorySettings.class"))
        );
        return classes;
    }
}
