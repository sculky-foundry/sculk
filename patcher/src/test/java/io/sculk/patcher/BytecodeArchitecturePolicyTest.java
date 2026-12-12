package io.sculk.patcher;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Tag("unit")
@Timeout(value = 10, unit = TimeUnit.SECONDS)
final class BytecodeArchitecturePolicyTest {
    private static final Path BYTECODE_ROOT = Path.of(
        "patcher", "src", "main", "java", "io", "sculk", "patcher", "bytecode"
    );
    private static final Path INSPECTOR = Path.of(
        "patcher", "src", "main", "java", "io", "sculk", "patcher", "inspect", "ClassInspector.java"
    );

    static void run(final Path tempRoot) throws Exception {
        productionTransformerSurfaceIsClosed();
        productionClassInspectionUsesTheClassFileAPI();
        noProductionManualClassBinaryInfrastructureRemains();
    }

    @Test
    void productionTransformerSurfaceIsClosedJUnit() throws Exception {
        productionTransformerSurfaceIsClosed();
    }

    @Test
    void productionClassInspectionUsesTheClassFileAPIJUnit() throws Exception {
        productionClassInspectionUsesTheClassFileAPI();
    }

    @Test
    void noProductionManualClassBinaryInfrastructureRemainsJUnit() throws Exception {
        noProductionManualClassBinaryInfrastructureRemains();
    }

    private static void productionTransformerSurfaceIsClosed() throws Exception {
        List<String> files;
        try (Stream<Path> paths = Files.list(BYTECODE_ROOT)) {
            files = paths
                .filter(Files::isRegularFile)
                .map(path -> path.getFileName().toString())
                .sorted()
                .toList();
        }
        TestSupport.assertEquals(
            List.of("ClassFileHookInjector.java", "JDKClassFileTransformer.java"),
            files,
            "production bytecode package must contain only the exact facade and Java Class-File API implementation"
        );

        String facade = Files.readString(BYTECODE_ROOT.resolve("ClassFileHookInjector.java"));
        String transformer = Files.readString(BYTECODE_ROOT.resolve("JDKClassFileTransformer.java"));
        TestSupport.assertTrue(facade.contains("private final JDKClassFileTransformer jdkTransformer"),
            "compatibility facade must own only the Java Class-File API transformer");
        TestSupport.assertTrue(transformer.contains("import java.lang.classfile.ClassFile;"),
            "authoritative transformer must use the Java Class-File API");
        TestSupport.assertTrue(transformer.contains("this.classFile.transformClass("),
            "authoritative transformer must delegate rewriting and control-flow relocation to ClassFile.transformClass");
        TestSupport.assertTrue(!facade.contains("class ConstantPool"),
            "exact facade must not retain a handwritten constant-pool implementation");
        TestSupport.assertTrue(!transformer.contains("class ConstantPool"),
            "authoritative transformer must not retain a handwritten constant-pool implementation");
    }

    private static void productionClassInspectionUsesTheClassFileAPI() throws Exception {
        String inspector = Files.readString(INSPECTOR);
        TestSupport.assertTrue(inspector.contains("import java.lang.classfile.ClassFile;"),
            "read-only class inspection must use the Java Class-File API");
        TestSupport.assertTrue(inspector.contains("this.classFile.parse(classBytes)"),
            "read-only inspection must delegate class parsing to the JDK");
        TestSupport.assertTrue(!inspector.contains("StandardCharsets.UTF_8"),
            "production inspection must not decode modified JVM UTF-8 as ordinary UTF-8");
        TestSupport.assertTrue(!inspector.contains("0xCAFEBABE"),
            "production inspection must not retain a handwritten class-file reader");
    }

    private static void noProductionManualClassBinaryInfrastructureRemains() throws Exception {
        Path productionRoot = Path.of("patcher", "src", "main", "java");
        List<String> violations = new ArrayList<>();
        try (Stream<Path> paths = Files.walk(productionRoot)) {
            for (Path path : paths.filter(Files::isRegularFile).filter(BytecodeArchitecturePolicyTest::isJava).toList()) {
                String source = Files.readString(path);
                if (source.contains("DataInputStream")
                        || source.contains("DataOutputStream")
                        || source.contains("ModifiedUTF8")
                        || source.contains("ModifiedUtf8")
                        || source.contains("LegacyClassFileTransformer")) {
                    violations.add(path.toString());
                }
            }
        }
        TestSupport.assertEquals(List.of(), violations,
            "production source must not reference forbidden legacy class-binary infrastructure");
    }

    private static boolean isJava(final Path path) {
        return path.toString().endsWith(".java");
    }
}
