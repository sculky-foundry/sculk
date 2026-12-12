package io.sculk.patcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

final class PublicAPIBoundaryJUnitTest {
    private static final Set<String> SUPPORTED_API_PACKAGES = Set.of();
    private static final Set<String> RESERVED_ROOTS = Set.of(
        "io.sculk.api",
        "io.sculk.kotlin",
        "io.sculk.script"
    );
    private static final List<Path> PRODUCTION_ROOTS = List.of(
        Path.of("patcher", "src", "main"),
        Path.of("installer", "src", "main"),
        Path.of("launcher", "src", "main"),
        Path.of("overlays")
    );
    private static final Set<String> SKIPPED_DIRECTORIES = Set.of(
        ".cache",
        ".generated",
        ".gradle",
        "_",
        "build",
        "node_modules"
    );
    private static final Pattern PACKAGE_DECLARATION = Pattern.compile(
        "(?m)^\\s*package\\s+([a-zA-Z_$][a-zA-Z0-9_$.]*)\\s*;?\\s*$"
    );
    private static final Pattern MODULE_EXPORT = Pattern.compile(
        "(?m)^\\s*exports\\s+([a-zA-Z_$][a-zA-Z0-9_$.]*)\\s*(?:to\\s+[^;]+)?;"
    );
    private static final List<String> FORBIDDEN_API_REFERENCES = List.of(
        "net.minecraft.",
        "com.mojang.blaze3d.",
        "io.sculk.installer.",
        "io.sculk.overlay.",
        "io.sculk.patcher."
    );

    @Test
    void oneZeroZeroShipsNoSupportedOrReservedExtensionSources() throws Exception {
        List<String> reservedSources = new ArrayList<>();
        for (Path source : productionSources()) {
            if (isModuleDescriptor(source)) {
                continue;
            }
            String packageName = packageName(Files.readString(source));
            if (RESERVED_ROOTS.stream().anyMatch(root -> inPackageRoot(packageName, root))) {
                reservedSources.add(source + " -> " + packageName);
            }
        }

        assertEquals(Set.of(), SUPPORTED_API_PACKAGES);
        assertEquals(List.of(), reservedSources);
    }

    @Test
    void anyFutureSupportedAPIRequiresAnExactAllowlistedPackageAndKeepsTheMinecraftFirewall() throws Exception {
        List<String> violations = new ArrayList<>();
        for (Path source : productionSources()) {
            if (isModuleDescriptor(source)) {
                continue;
            }
            String text = Files.readString(source);
            String packageName = packageName(text);
            if (!inPackageRoot(packageName, "io.sculk.api")) {
                continue;
            }
            if (!SUPPORTED_API_PACKAGES.contains(packageName)) {
                violations.add(source + " declares unapproved supported API package " + packageName);
            }
            for (String forbidden : FORBIDDEN_API_REFERENCES) {
                if (text.contains(forbidden)) {
                    violations.add(source + " crosses supported API firewall through " + forbidden);
                }
            }
        }

        assertEquals(List.of(), violations);
    }

    @Test
    void moduleDescriptorsCannotExportInternalOrUnapprovedPackages() throws Exception {
        List<String> violations = new ArrayList<>();
        for (Path source : productionSources()) {
            if (!isModuleDescriptor(source)) {
                continue;
            }
            Matcher exports = MODULE_EXPORT.matcher(Files.readString(source));
            while (exports.find()) {
                String packageName = exports.group(1);
                if (!SUPPORTED_API_PACKAGES.contains(packageName)) {
                    violations.add(source + " exports unapproved package " + packageName);
                }
            }
        }

        assertEquals(List.of(), violations);
    }

    private static List<Path> productionSources() throws IOException {
        List<Path> sources = new ArrayList<>();
        for (Path root : PRODUCTION_ROOTS) {
            if (!Files.isDirectory(root)) {
                continue;
            }
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(
                    final Path directory,
                    final BasicFileAttributes attributes
                ) {
                    if (!directory.equals(root)
                        && SKIPPED_DIRECTORIES.contains(directory.getFileName().toString())) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(
                    final Path file,
                    final BasicFileAttributes attributes
                ) {
                    String normalized = file.toString().replace('\\', '/');
                    if (attributes.isRegularFile()
                        && (normalized.endsWith(".java") || normalized.endsWith(".kt"))
                        && normalized.contains("/src/main/")) {
                        sources.add(file);
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        }
        return sources.stream().sorted().toList();
    }

    private static String packageName(final String source) {
        Matcher matcher = PACKAGE_DECLARATION.matcher(source);
        assertTrue(matcher.find(), "Production Java source must declare a package");
        return matcher.group(1);
    }

    private static boolean inPackageRoot(final String packageName, final String root) {
        return packageName.equals(root) || packageName.startsWith(root + ".");
    }

    private static boolean isModuleDescriptor(final Path source) {
        return source.getFileName().toString().equals("module-info.java");
    }
}
