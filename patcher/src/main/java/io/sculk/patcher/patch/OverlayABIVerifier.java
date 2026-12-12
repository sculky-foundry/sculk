package io.sculk.patcher.patch;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.io.ClassByteSource;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.constantpool.FieldRefEntry;
import java.lang.classfile.constantpool.InterfaceMethodRefEntry;
import java.lang.classfile.constantpool.MemberRefEntry;
import java.lang.classfile.constantpool.PoolEntry;
import java.lang.reflect.AccessFlag;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class OverlayABIVerifier {
    private static final String DIAGNOSTIC_CODE = "SCULK-ABI-001";
    private static final List<String> VERIFIED_RUNTIME_NAMESPACES = List.of(
        "net/minecraft/",
        "com/mojang/blaze3d/",
        "com/mojang/renderpearl/"
    );
    private static final ClassFile CLASS_FILE = ClassFile.of();

    public OverlayABIVerificationResult verify(
        final Map<String, byte[]> classEntries,
        final Set<String> ownedClassEntries,
        final String scope
    ) {
        if (classEntries == null) {
            throw new IllegalArgumentException("Sculk overlay ABI verification requires class entries");
        }
        return this.verify(ClassByteSource.fromMap(classEntries), ownedClassEntries, scope);
    }

    public OverlayABIVerificationResult verify(
        final ClassByteSource classSource,
        final Set<String> ownedClassEntries,
        final String scope
    ) {
        if (classSource == null || ownedClassEntries == null || scope == null || scope.isBlank()) {
            throw new IllegalArgumentException("Sculk overlay ABI verification requires entries, owned classes, and scope");
        }

        Map<String, ClassModel> models = new HashMap<>();
        List<String> ownedClasses = ownedClassEntries.stream().sorted().toList();
        int referencesVerified = 0;
        for (String ownedClassEntry : ownedClasses) {
            ClassModel ownedClass = requireClassModel(classSource, models, className(ownedClassEntry), scope);
            Set<MemberReference> references = new LinkedHashSet<>();
            for (PoolEntry entry : ownedClass.constantPool()) {
                if (entry instanceof MemberRefEntry memberRef
                        && isVerifiedRuntimeOwner(memberRef.owner().asInternalName())) {
                    references.add(MemberReference.from(memberRef));
                }
            }

            for (MemberReference reference : references.stream().sorted().toList()) {
                ClassModel ownerModel = requireClassModel(classSource, models, reference.owner(), scope);
                requireCompatibleOwnerKind(reference, ownerModel, ownedClassEntry, scope);
                boolean resolved = reference.field()
                    ? fieldExists(classSource, models, reference, new HashSet<>(), scope)
                    : methodExists(classSource, models, reference, new HashSet<>(), scope);
                if (!resolved) {
                    throw new PatcherException(
                        DIAGNOSTIC_CODE + " Missing exact Minecraft ABI member for " + ownedClassEntry
                            + " in " + scope + ": " + reference.describe()
                    );
                }
                referencesVerified++;
            }
        }

        return new OverlayABIVerificationResult(ownedClasses.size(), referencesVerified);
    }

    private static boolean isVerifiedRuntimeOwner(final String owner) {
        return VERIFIED_RUNTIME_NAMESPACES.stream().anyMatch(owner::startsWith);
    }

    private static void requireCompatibleOwnerKind(
        final MemberReference reference,
        final ClassModel ownerModel,
        final String ownedClassEntry,
        final String scope
    ) {
        if (reference.field()) {
            return;
        }
        boolean runtimeInterface = ownerModel.flags().has(AccessFlag.INTERFACE);
        if (reference.interfaceMethod() == runtimeInterface) {
            return;
        }
        String expectedKind = reference.interfaceMethod() ? "interface" : "class";
        String runtimeKind = runtimeInterface ? "interface" : "class";
        throw new PatcherException(
            DIAGNOSTIC_CODE + " Owned bytecode " + ownedClassEntry + " in " + scope
                + " expects " + expectedKind + " but exact runtime declares " + runtimeKind + ": "
                + reference.owner()
        );
    }

    private static boolean methodExists(
        final ClassByteSource classSource,
        final Map<String, ClassModel> models,
        final MemberReference reference,
        final Set<String> visited,
        final String scope
    ) {
        if (!visited.add(reference.owner())) {
            return false;
        }
        ClassModel model = optionalClassModel(classSource, models, reference.owner(), scope);
        if (model == null) {
            return false;
        }
        if (model.methods().stream().anyMatch(method ->
                method.methodName().equalsString(reference.name())
                    && method.methodType().equalsString(reference.descriptor()))) {
            return true;
        }
        if (reference.name().equals("<init>") || reference.name().equals("<clinit>")) {
            return false;
        }
        for (String parent : parentNames(model)) {
            if (methodExists(classSource, models, reference.withOwner(parent), visited, scope)) {
                return true;
            }
        }
        return false;
    }

    private static boolean fieldExists(
        final ClassByteSource classSource,
        final Map<String, ClassModel> models,
        final MemberReference reference,
        final Set<String> visited,
        final String scope
    ) {
        if (!visited.add(reference.owner())) {
            return false;
        }
        ClassModel model = optionalClassModel(classSource, models, reference.owner(), scope);
        if (model == null) {
            return false;
        }
        if (model.fields().stream().anyMatch(field ->
                field.fieldName().equalsString(reference.name())
                    && field.fieldType().equalsString(reference.descriptor()))) {
            return true;
        }
        for (String parent : parentNames(model)) {
            if (fieldExists(classSource, models, reference.withOwner(parent), visited, scope)) {
                return true;
            }
        }
        return false;
    }

    private static List<String> parentNames(final ClassModel model) {
        List<String> parents = new ArrayList<>();
        model.superclass().ifPresent(parent -> parents.add(parent.asInternalName()));
        model.interfaces().forEach(parent -> parents.add(parent.asInternalName()));
        return List.copyOf(parents);
    }

    private static ClassModel requireClassModel(
        final ClassByteSource classSource,
        final Map<String, ClassModel> models,
        final String className,
        final String scope
    ) {
        ClassModel model = optionalClassModel(classSource, models, className, scope);
        if (model == null) {
            throw new PatcherException(
                DIAGNOSTIC_CODE + " Missing exact Minecraft ABI class in " + scope + ": " + className
            );
        }
        return model;
    }

    private static ClassModel optionalClassModel(
        final ClassByteSource classSource,
        final Map<String, ClassModel> models,
        final String className,
        final String scope
    ) {
        ClassModel cached = models.get(className);
        if (cached != null) {
            return cached;
        }
        byte[] bytes = classSource.findClassBytes(className + ".class");
        if (bytes == null) {
            return null;
        }
        try {
            ClassModel parsed = CLASS_FILE.parse(bytes);
            models.put(className, parsed);
            return parsed;
        } catch (IllegalArgumentException exception) {
            throw new PatcherException(
                DIAGNOSTIC_CODE + " Malformed class while verifying exact ABI in " + scope + ": " + className,
                exception
            );
        }
    }

    private static String className(final String classEntry) {
        if (!classEntry.endsWith(".class")) {
            throw new PatcherException(DIAGNOSTIC_CODE + " Owned ABI entry is not a class: " + classEntry);
        }
        return classEntry.substring(0, classEntry.length() - ".class".length());
    }

    private record MemberReference(
        String owner,
        String name,
        String descriptor,
        boolean field,
        boolean interfaceMethod
    )
        implements Comparable<MemberReference> {
        private static MemberReference from(final MemberRefEntry entry) {
            return new MemberReference(
                entry.owner().asInternalName(),
                entry.name().stringValue(),
                entry.type().stringValue(),
                entry instanceof FieldRefEntry,
                entry instanceof InterfaceMethodRefEntry
            );
        }

        private MemberReference withOwner(final String newOwner) {
            return new MemberReference(
                newOwner,
                this.name,
                this.descriptor,
                this.field,
                this.interfaceMethod
            );
        }

        private String describe() {
            return this.owner + "." + this.name + this.descriptor;
        }

        @Override
        public int compareTo(final MemberReference other) {
            return this.describe().compareTo(other.describe());
        }
    }
}
