package io.sculk.patcher.patch;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.PatcherException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class PatchTransformationServiceJUnitTest {
    private static final long MAX_CLASS_BYTES = 32L * 1024L * 1024L;
    private static final String TARGET_CLASS = "TransformationFixture.class";

    @TempDir
    Path temporaryDirectory;

    @Test
    void appliesOrderedTransformationsToTheLatestScopeBytesAndFailsAtomically()
        throws Exception {
        byte[] original = compile(
            this.temporaryDirectory,
            "TransformationFixture",
            """
                public final class TransformationFixture {
                    public static String value() {
                        return "before";
                    }
                }
                """
        );
        LinkedHashMap<String, ArchiveEntryContent> entries = new LinkedHashMap<>();
        entries.put(
            TARGET_CLASS,
            ArchiveEntryContent.bytes(original, TARGET_CLASS)
        );

        PatchTransformationService service = new PatchTransformationService();

        PatchTransformationService.TransformationResult firstResult = service.apply(
            "",
            entries,
            Set.of(),
            replaceString("before", "middle")
        );
        assertEquals(TARGET_CLASS, firstResult.targetClass());
        entries.put(
            firstResult.targetClass(),
            ArchiveEntryContent.bytes(firstResult.classBytes(), firstResult.targetClass())
        );
        byte[] first = entries.get(TARGET_CLASS).readBytes(MAX_CLASS_BYTES);
        assertNotEquals(
            java.util.HexFormat.of().formatHex(original),
            java.util.HexFormat.of().formatHex(first)
        );

        PatchTransformationService.TransformationResult secondResult = service.apply(
            "",
            entries,
            Set.of(),
            replaceString("middle", "after")
        );
        entries.put(
            secondResult.targetClass(),
            ArchiveEntryContent.bytes(secondResult.classBytes(), secondResult.targetClass())
        );
        ArchiveEntryContent lastSuccessfulEntry = entries.get(TARGET_CLASS);
        byte[] second = lastSuccessfulEntry.readBytes(MAX_CLASS_BYTES);
        assertNotEquals(
            java.util.HexFormat.of().formatHex(first),
            java.util.HexFormat.of().formatHex(second)
        );

        PatcherException failure = assertThrows(
            PatcherException.class,
            () -> service.apply(
                "",
                entries,
                Set.of(),
                replaceString("before", "unreachable")
            )
        );
        assertTrue(failure.getMessage().contains(
            "Target method does not load exact string constant"
        ));
        assertSame(lastSuccessfulEntry, entries.get(TARGET_CLASS));
        assertArrayEquals(second, entries.get(TARGET_CLASS).readBytes(MAX_CLASS_BYTES));
    }

    @Test
    void rejectsUnownedHookBeforeReadingHookOrTargetClasses() throws Exception {
        LinkedHashMap<String, ArchiveEntryContent> entries = new LinkedHashMap<>();
        ArchiveEntryContent unrelated = ArchiveEntryContent.bytes(
            new byte[] {1, 2, 3},
            "unrelated.bin"
        );
        entries.put("unrelated.bin", unrelated);
        PatchStep.BytecodeHook hook = new PatchStep.BytecodeHook(
            "hook",
            "missing/Target.class",
            "run",
            "()V",
            "missing/OwnedHook",
            "run",
            "()V",
            "hook",
            Optional.empty(),
            "declared"
        );

        PatcherException failure = assertThrows(
            PatcherException.class,
            () -> new PatchTransformationService().apply(
                "",
                entries,
                Set.of(),
                hook
            )
        );

        assertEquals(
            "Missing injected Sculk-owned hook class: missing/OwnedHook.class",
            failure.getMessage()
        );
        assertEquals(Set.of("unrelated.bin"), entries.keySet());
        assertSame(unrelated, entries.get("unrelated.bin"));
    }

    private static PatchStep.ReplaceExactStringConstant replaceString(
        final String expected,
        final String replacement
    ) {
        return new PatchStep.ReplaceExactStringConstant(
            "replace-" + expected,
            TARGET_CLASS,
            "value",
            "()Ljava/lang/String;",
            expected,
            replacement,
            "exact replacement",
            Optional.empty(),
            "declared"
        );
    }

    private static byte[] compile(
        final Path workspace,
        final String className,
        final String source
    ) throws Exception {
        Path sourceRoot = workspace.resolve("source");
        Path classes = workspace.resolve("classes");
        Files.createDirectories(sourceRoot);
        Files.createDirectories(classes);
        Path sourceFile = sourceRoot.resolve(className + ".java");
        Files.writeString(sourceFile, source, StandardCharsets.UTF_8);

        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new AssertionError(
                "JDK compiler is required for transformation-service tests"
            );
        }
        List<String> arguments = new ArrayList<>();
        arguments.add("--release");
        arguments.add("26");
        arguments.add("-encoding");
        arguments.add("UTF-8");
        arguments.add("-d");
        arguments.add(classes.toString());
        arguments.add(sourceFile.toString());
        int result = compiler.run(
            null,
            null,
            null,
            arguments.toArray(String[]::new)
        );
        if (result != 0) {
            throw new AssertionError(
                "Transformation-service fixture compilation failed: " + className
            );
        }
        return Files.readAllBytes(classes.resolve(className + ".class"));
    }
}
