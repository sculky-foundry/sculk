package io.sculk.patcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.patch.RuntimeClassFileVersionVerificationResult;
import io.sculk.patcher.patch.RuntimeClassFileVersionVerifier;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.tools.JavaCompiler;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class RuntimeClassFileVersionVerifierJUnitTest {
    @TempDir
    Path tempRoot;

    @Test
    void acceptsJava25ClassesInTheRootAndNestedRuntimeJars() throws Exception {
        Path rootClass = compileFixture(this.tempRoot.resolve("java25-root"), 25, "RootRuntimeClass");
        Path nestedClass = compileFixture(this.tempRoot.resolve("java25-nested"), 25, "NestedRuntimeClass");
        Path nestedJar = this.tempRoot.resolve("nested-java25.jar");
        writeClassJar(nestedJar, "fixture/NestedRuntimeClass.class", nestedClass);
        Path runtimeJar = this.tempRoot.resolve("runtime-java25.jar");
        writeRuntimeJar(runtimeJar, "fixture/RootRuntimeClass.class", rootClass, nestedJar);

        RuntimeClassFileVersionVerificationResult result =
            new RuntimeClassFileVersionVerifier().verify(runtimeJar);

        assertEquals(2, result.archiveCount());
        assertEquals(2L, result.classCount());
        assertEquals(RuntimeClassFileVersionVerifier.MAXIMUM_CLASS_FILE_MAJOR_VERSION, result.maximumClassFileMajorVersion());
    }

    @Test
    void rejectsAnIntentionallyInjectedJava26ClassInANestedJarAndCleansTemporaryFiles() throws Exception {
        Path java26Class = compileFixture(this.tempRoot.resolve("java26-nested"), 26, "InjectedJava26Class");
        Path nestedJar = this.tempRoot.resolve("nested-java26.jar");
        writeClassJar(nestedJar, "fixture/InjectedJava26Class.class", java26Class);
        Path runtimeJar = this.tempRoot.resolve("runtime-with-java26-nested.jar");
        writeNestedOnlyRuntimeJar(runtimeJar, nestedJar);

        PatcherException failure = assertThrows(
            PatcherException.class,
            () -> new RuntimeClassFileVersionVerifier().verify(runtimeJar)
        );

        assertTrue(failure.getMessage().contains("SCULK-CLASSFILE-001"));
        assertTrue(failure.getMessage().contains("libraries/nested-java26.jar!/fixture/InjectedJava26Class.class"));
        assertTrue(failure.getMessage().contains("major=70"));
        assertTrue(failure.getMessage().contains("maximum=69"));
        try (var paths = Files.list(this.tempRoot)) {
            assertFalse(paths.anyMatch(path -> path.getFileName().toString().startsWith(".sculk-classfile-gate-")));
        }
    }

    @Test
    void rejectsAnIntentionallyInjectedJava26ClassInTheRootJar() throws Exception {
        Path java26Class = compileFixture(this.tempRoot.resolve("java26-root"), 26, "RootJava26Class");
        Path runtimeJar = this.tempRoot.resolve("runtime-with-java26-root.jar");
        writeClassJar(runtimeJar, "fixture/RootJava26Class.class", java26Class);

        PatcherException failure = assertThrows(
            PatcherException.class,
            () -> new RuntimeClassFileVersionVerifier().verify(runtimeJar)
        );

        assertTrue(failure.getMessage().contains("runtime-with-java26-root.jar!/fixture/RootJava26Class.class"));
        assertTrue(failure.getMessage().contains("major=70"));
    }

    private static Path compileFixture(
        final Path workspace,
        final int release,
        final String simpleName
    ) throws IOException {
        Path sourceRoot = workspace.resolve("src");
        Path classesRoot = workspace.resolve("classes");
        Files.createDirectories(sourceRoot.resolve("fixture"));
        Files.createDirectories(classesRoot);
        Path source = sourceRoot.resolve("fixture").resolve(simpleName + ".java");
        Files.writeString(
            source,
            "package fixture; public final class " + simpleName + " { public int value() { return 25; } }",
            StandardCharsets.UTF_8
        );

        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new AssertionError("JDK compiler is required for class-file version tests");
        }
        ByteArrayOutputStream diagnostics = new ByteArrayOutputStream();
        try (StandardJavaFileManager fileManager = compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8)) {
            boolean compiled = compiler.getTask(
                new PrintWriter(diagnostics, true, StandardCharsets.UTF_8),
                fileManager,
                null,
                List.of("--release", Integer.toString(release), "-d", classesRoot.toString()),
                null,
                fileManager.getJavaFileObjects(source)
            ).call();
            assertTrue(
                compiled,
                () -> "Failed to compile Java " + release + " class-file fixture:\n" + diagnostics
            );
        }
        return classesRoot.resolve("fixture").resolve(simpleName + ".class");
    }

    private static void writeRuntimeJar(
        final Path target,
        final String classEntry,
        final Path classFile,
        final Path nestedJar
    ) throws IOException {
        try (ZipOutputStream output = new ZipOutputStream(Files.newOutputStream(target))) {
            putFile(output, classEntry, classFile);
            putFile(output, "libraries/nested-java25.jar", nestedJar);
        }
    }

    private static void writeNestedOnlyRuntimeJar(final Path target, final Path nestedJar) throws IOException {
        try (ZipOutputStream output = new ZipOutputStream(Files.newOutputStream(target))) {
            putFile(output, "libraries/nested-java26.jar", nestedJar);
        }
    }

    private static void writeClassJar(
        final Path target,
        final String classEntry,
        final Path classFile
    ) throws IOException {
        try (ZipOutputStream output = new ZipOutputStream(Files.newOutputStream(target))) {
            putFile(output, classEntry, classFile);
        }
    }

    private static void putFile(
        final ZipOutputStream output,
        final String entryName,
        final Path source
    ) throws IOException {
        ZipEntry entry = new ZipEntry(entryName);
        entry.setTime(0L);
        output.putNextEntry(entry);
        Files.copy(source, output);
        output.closeEntry();
    }
}
