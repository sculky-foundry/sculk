package io.sculk.patcher;

import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreeScanner;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.concurrent.TimeUnit;
import javax.tools.Diagnostic;
import javax.tools.JavaCompiler;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Tag("unit")
@Timeout(value = 30, unit = TimeUnit.SECONDS)
final class SourceNamingPolicyTest {
    private static final Pattern MISCASED_INITIALISM = Pattern.compile(
        "(?:Abi|Api|Cli|Cpu|Gpu|Http|Https|Ico|Id|Io|Jdk|Json|Jvm|Lod|Mvp|Png|Sha|Tcp|Udp|Ui|Uri|Url|Uuid|Xml)(?=$|[A-Z0-9])"
    );
    private static final List<Path> SOURCE_ROOTS = List.of(
        Path.of("patcher", "src"),
        Path.of("installer", "src"),
        Path.of("launcher", "src"),
        Path.of("overlays")
    );

    private SourceNamingPolicyTest() {
    }

    @Test
    void javaTypeDeclarationsPreserveEstablishedInitialisms() throws Exception {
        run(Path.of("."));
    }

    static void run(final Path tempRoot) throws Exception {
        List<Path> sourceFiles = sourceFiles();
        List<String> violations = new ArrayList<>();
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        TestSupport.assertTrue(compiler != null, "Source naming policy requires a full JDK");
        try (StandardJavaFileManager fileManager = compiler.getStandardFileManager(null, null, null)) {
            JavacTask task = (JavacTask) compiler.getTask(
                null,
                fileManager,
                diagnostic -> {
                    if (diagnostic.getKind() == Diagnostic.Kind.ERROR) {
                        violations.add("parse:" + diagnostic);
                    }
                },
                List.of("-proc:none"),
                null,
                fileManager.getJavaFileObjectsFromPaths(sourceFiles)
            );
            for (CompilationUnitTree unit : task.parse()) {
                Path sourcePath = Path.of(unit.getSourceFile().toUri());
                new TreeScanner<Void, Path>() {
                    @Override
                    public Void visitClass(final ClassTree declaration, final Path path) {
                        String typeName = declaration.getSimpleName().toString();
                        if (!typeName.isEmpty() && MISCASED_INITIALISM.matcher(typeName).find()) {
                            violations.add(path + ":" + typeName);
                        }
                        return super.visitClass(declaration, path);
                    }
                }.scan(unit, sourcePath);
            }
        }

        TestSupport.assertEquals(
            List.of(),
            violations,
            "Sculk-owned type names must preserve established initialisms; see docs/development/NAMING.md"
        );
    }

    private static List<Path> sourceFiles() throws IOException {
        ArrayList<Path> files = new ArrayList<>();
        for (Path sourceRoot : SOURCE_ROOTS) {
            if (!Files.isDirectory(sourceRoot)) {
                continue;
            }
            try (Stream<Path> paths = Files.walk(sourceRoot)) {
                files.addAll(paths
                    .filter(Files::isRegularFile)
                    .filter(file -> file.toString().endsWith(".java"))
                    .map(Path::toAbsolutePath)
                    .sorted()
                    .toList());
            }
        }
        return List.copyOf(files);
    }
}
