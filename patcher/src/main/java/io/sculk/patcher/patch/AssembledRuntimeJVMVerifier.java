package io.sculk.patcher.patch;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.io.ClassByteSource;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassModel;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.PoolEntry;
import java.lang.constant.ClassDesc;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class AssembledRuntimeJVMVerifier {
    private static final String DIAGNOSTIC_CODE = "SCULK-JVM-001";

    public AssembledRuntimeJVMVerificationResult verify(
        final Map<String, byte[]> resolutionClassEntries,
        final Set<String> exactClassEntries,
        final String scope
    ) {
        return this.verify(resolutionClassEntries, exactClassEntries, scope, List.of());
    }

    public AssembledRuntimeJVMVerificationResult verify(
        final Map<String, byte[]> resolutionClassEntries,
        final Set<String> exactClassEntries,
        final String scope,
        final List<Path> externalClasspath
    ) {
        if (resolutionClassEntries == null) {
            throw new IllegalArgumentException("Assembled runtime JVM verification requires class entries");
        }
        return this.verify(
            ClassByteSource.fromMap(resolutionClassEntries),
            exactClassEntries,
            scope,
            externalClasspath
        );
    }

    public AssembledRuntimeJVMVerificationResult verify(
        final ClassByteSource classSource,
        final Set<String> exactClassEntries,
        final String scope,
        final List<Path> externalClasspath
    ) {
        if (classSource == null || exactClassEntries == null || scope == null || scope.isBlank()) {
            throw new IllegalArgumentException("Assembled runtime JVM verification requires classes, exact targets, and a scope");
        }
        if (externalClasspath == null) {
            throw new IllegalArgumentException("Assembled runtime JVM verification requires an external classpath list");
        }
        List<String> targets = exactClassEntries.stream().sorted().toList();
        if (targets.isEmpty()) {
            return new AssembledRuntimeJVMVerificationResult(scope, List.of());
        }

        URL[] externalURLs = externalClasspathURLs(externalClasspath, scope);
        try (URLClassLoader externalLoader = new URLClassLoader(externalURLs, ClassLoader.getPlatformClassLoader())) {
            ClassHierarchyResolver hierarchyResolver = ClassHierarchyResolver.ofResourceParsing(
                descriptor -> classStream(classSource, descriptor)
            ).orElse(ClassHierarchyResolver.ofResourceParsing(externalLoader))
                .orElse(ClassHierarchyResolver.defaultResolver());
            ClassFile classFile = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(hierarchyResolver));
            for (String target : targets) {
                byte[] bytes = classSource.findClassBytes(target);
                if (bytes == null) {
                    throw failure(scope, target, "exact class entry is missing from the assembled runtime", null);
                }
                final ClassModel model;
                try {
                    model = classFile.parse(bytes);
                } catch (IllegalArgumentException exception) {
                    throw failure(scope, target, "Class-File API parsing failed", exception);
                }
                requireOwnedNestedClassClosure(model, exactClassEntries, target, scope);
                List<VerifyError> structuralErrors = classFile.verify(model);
                if (!structuralErrors.isEmpty()) {
                    throw failure(scope, target, structuralFailureMessage(structuralErrors), structuralErrors.getFirst());
                }
            }

            try (VerificationClassLoader loader = new VerificationClassLoader(classSource, externalLoader)) {
                for (String target : targets) {
                    String binaryName = binaryName(target, scope);
                    try {
                        loader.loadAndResolve(binaryName);
                    } catch (LinkageError error) {
                        throw error;
                    } catch (ClassNotFoundException | SecurityException exception) {
                        throw failure(scope, target, "JVM loading or verification failed", exception);
                    }
                }
            }
        } catch (java.io.IOException exception) {
            throw new PatcherException(DIAGNOSTIC_CODE + " Failed to close assembled runtime classpath for " + scope, exception);
        }
        return new AssembledRuntimeJVMVerificationResult(scope, targets);
    }

    private static URL[] externalClasspathURLs(final List<Path> classpath, final String scope) {
        List<URL> urls = new ArrayList<>();
        for (Path entry : classpath) {
            if (entry == null || (!Files.isRegularFile(entry) && !Files.isDirectory(entry))) {
                throw new PatcherException(DIAGNOSTIC_CODE + " Missing external classpath entry in " + scope + ": " + entry);
            }
            try {
                urls.add(entry.toUri().toURL());
            } catch (java.net.MalformedURLException exception) {
                throw new PatcherException(DIAGNOSTIC_CODE + " Invalid external classpath entry in " + scope + ": " + entry, exception);
            }
        }
        return urls.toArray(URL[]::new);
    }

    private static InputStream classStream(final ClassByteSource classSource, final ClassDesc descriptor) {
        String value = descriptor.descriptorString();
        if (value.length() >= 3 && value.charAt(0) == 'L' && value.charAt(value.length() - 1) == ';') {
            String entry = value.substring(1, value.length() - 1) + ".class";
            InputStream input = classSource.openClass(entry);
            if (input != null) {
                return input;
            }
            return ClassLoader.getPlatformClassLoader().getResourceAsStream(entry);
        }
        return null;
    }

    private static String binaryName(final String classEntry, final String scope) {
        if (!classEntry.endsWith(".class") || classEntry.length() <= ".class".length()) {
            throw failure(scope, classEntry, "exact verification target is not a class entry", null);
        }
        return classEntry.substring(0, classEntry.length() - ".class".length()).replace('/', '.');
    }

    private static void requireOwnedNestedClassClosure(
        final ClassModel model,
        final Set<String> exactClassEntries,
        final String target,
        final String scope
    ) {
        if (!target.startsWith("io/sculk/") || !target.endsWith(".class")) {
            return;
        }
        String internalName = target.substring(0, target.length() - ".class".length());
        String nestedPrefix = internalName + "$";
        for (PoolEntry entry : model.constantPool()) {
            if (!(entry instanceof ClassEntry classEntry)) {
                continue;
            }
            String dependency = classEntry.asInternalName();
            if (dependency.startsWith(nestedPrefix)
                    && !exactClassEntries.contains(dependency + ".class")) {
                throw failure(
                    scope,
                    target,
                    "Sculk-owned nested dependency is missing from the exact patch scope: " + dependency + ".class",
                    null
                );
            }
        }
    }

    private static String structuralFailureMessage(final List<VerifyError> errors) {
        List<String> messages = new ArrayList<>();
        int limit = Math.min(3, errors.size());
        for (int index = 0; index < limit; index++) {
            String message = errors.get(index).getMessage();
            messages.add(message == null || message.isBlank() ? errors.get(index).getClass().getName() : message);
        }
        return "Class-File API structural verification failed: " + String.join("; ", messages);
    }

    private static PatcherException failure(
        final String scope,
        final String classEntry,
        final String detail,
        final Throwable cause
    ) {
        String message = DIAGNOSTIC_CODE + " " + detail + " in " + scope + ": " + classEntry;
        return cause == null ? new PatcherException(message) : new PatcherException(message, cause);
    }

    private static final class VerificationClassLoader extends ClassLoader implements AutoCloseable {
        private final ClassByteSource classSource;

        private VerificationClassLoader(final ClassByteSource classSource, final ClassLoader parent) {
            super(parent);
            this.classSource = classSource;
        }

        private Class<?> loadAndResolve(final String binaryName) throws ClassNotFoundException {
            Class<?> type = this.loadClass(binaryName, false);
            this.resolveClass(type);
            return type;
        }

        @Override
        protected Class<?> loadClass(final String binaryName, final boolean resolve) throws ClassNotFoundException {
            String entry = binaryName.replace('.', '/') + ".class";
            byte[] bytes = this.classSource.findClassBytes(entry);
            if (bytes == null) {
                return super.loadClass(binaryName, resolve);
            }
            synchronized (this.getClassLoadingLock(binaryName)) {
                Class<?> type = this.findLoadedClass(binaryName);
                if (type == null) {
                    type = this.defineClass(binaryName, bytes, 0, bytes.length);
                }
                if (resolve) {
                    this.resolveClass(type);
                }
                return type;
            }
        }

        @Override
        protected Class<?> findClass(final String binaryName) throws ClassNotFoundException {
            String entry = binaryName.replace('.', '/') + ".class";
            byte[] bytes = this.classSource.findClassBytes(entry);
            if (bytes == null) {
                throw new ClassNotFoundException(binaryName);
            }
            return this.defineClass(binaryName, bytes, 0, bytes.length);
        }

        @Override
        public void close() {
        }
    }
}
