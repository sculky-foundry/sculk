package io.sculk.patcher.patch;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.bytecode.ClassFileHookInjector;
import io.sculk.patcher.io.ClassByteSource;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

final class PatchTransformationService {
    private static final long MAX_IN_MEMORY_ENTRY_BYTES = 32L * 1024L * 1024L;

    private final Map<String, ClassFileHookInjector> hookInjectorsByScope =
        new LinkedHashMap<>();

    TransformationResult apply(
        final String scope,
        final Map<String, ArchiveEntryContent> entries,
        final Set<String> ownedClassEntries,
        final PatchStep step
    ) throws IOException {
        ClassFileHookInjector hookInjector = this.hookInjectorsByScope.computeIfAbsent(
            scope,
            ignored -> new ClassFileHookInjector(classEntrySource(entries))
        );
        if (step instanceof PatchStep.BytecodeHook bytecodeHook) {
            return new TransformationResult(
                bytecodeHook.targetClass(),
                this.applyBytecodeHook(
                    entries,
                    ownedClassEntries,
                    hookInjector,
                    bytecodeHook
                )
            );
        }
        if (step instanceof PatchStep.BytecodeHookAtOffset bytecodeHookAtOffset) {
            return new TransformationResult(
                bytecodeHookAtOffset.targetClass(),
                this.applyBytecodeHookAtOffset(
                    entries,
                    ownedClassEntries,
                    hookInjector,
                    bytecodeHookAtOffset
                )
            );
        }
        if (step instanceof PatchStep.BytecodeHookBeforeMethodCall bytecodeHookBeforeMethodCall) {
            return new TransformationResult(
                bytecodeHookBeforeMethodCall.targetClass(),
                this.applyBytecodeHookBeforeMethodCall(
                    entries,
                    ownedClassEntries,
                    hookInjector,
                    bytecodeHookBeforeMethodCall
                )
            );
        }
        if (step instanceof PatchStep.BytecodeReplaceExactInvoke replaceInvoke) {
            return new TransformationResult(
                replaceInvoke.targetClass(),
                this.applyBytecodeReplaceExactInvoke(entries, hookInjector, replaceInvoke)
            );
        }
        if (step instanceof PatchStep.BytecodeReplaceExactInstantiation replaceInstantiation) {
            return new TransformationResult(
                replaceInstantiation.targetClass(),
                this.applyBytecodeReplaceExactInstantiation(
                    entries,
                    hookInjector,
                    replaceInstantiation
                )
            );
        }
        if (step instanceof PatchStep.BytecodeReplaceExactFieldAccess replaceFieldAccess) {
            return new TransformationResult(
                replaceFieldAccess.targetClass(),
                this.applyBytecodeReplaceExactFieldAccess(
                    entries,
                    hookInjector,
                    replaceFieldAccess
                )
            );
        }
        if (step instanceof PatchStep.BytecodeReplaceExactIntConstant replaceIntConstant) {
            return new TransformationResult(
                replaceIntConstant.targetClass(),
                this.applyBytecodeReplaceExactIntConstant(
                    entries,
                    hookInjector,
                    replaceIntConstant
                )
            );
        }
        if (step instanceof PatchStep.BytecodeReplaceExactPlayerChunkSelection replaceSelection) {
            return new TransformationResult(
                replaceSelection.targetClass(),
                this.applyBytecodeReplaceExactPlayerChunkSelection(
                    entries,
                    hookInjector,
                    replaceSelection
                )
            );
        }
        if (step instanceof PatchStep.ReplaceExactStringConstant replaceString) {
            return new TransformationResult(
                replaceString.targetClass(),
                this.applyReplaceExactStringConstant(entries, hookInjector, replaceString)
            );
        }
        if (step instanceof PatchStep.ReplaceExactStringConcatRecipe replaceRecipe) {
            return new TransformationResult(
                replaceRecipe.targetClass(),
                this.applyReplaceExactStringConcatRecipe(entries, hookInjector, replaceRecipe)
            );
        }
        if (
            step
                instanceof PatchStep.ReplaceExactEnumBooleanConstructorArgument replaceEnumBoolean
        ) {
            return new TransformationResult(
                replaceEnumBoolean.targetClass(),
                this.applyReplaceExactEnumBooleanConstructorArgument(
                    entries,
                    hookInjector,
                    replaceEnumBoolean
                )
            );
        }
        throw new PatcherException("Unsupported patch step: " + step.type().id());
    }

    private byte[] applyBytecodeHook(
        final Map<String, ArchiveEntryContent> entries,
        final Set<String> ownedClassEntries,
        final ClassFileHookInjector hookInjector,
        final PatchStep.BytecodeHook bytecodeHook
    ) throws IOException {
        if (!ownedClassEntries.contains(bytecodeHook.hookClassEntry())) {
            throw new PatcherException(
                "Missing injected Sculk-owned hook class: " + bytecodeHook.hookClassEntry()
            );
        }

        ArchiveEntryContent hookClass = entries.get(bytecodeHook.hookClassEntry());
        if (hookClass == null || hookClass.directory()) {
            throw new PatcherException(
                "Missing hook class entry: " + bytecodeHook.hookClassEntry()
            );
        }

        hookInjector.validateStaticNoArgHook(
            hookClass.readBytes(MAX_IN_MEMORY_ENTRY_BYTES),
            bytecodeHook.hookMethodName(),
            bytecodeHook.hookMethodDescriptor()
        );

        ArchiveEntryContent targetClass = entries.get(bytecodeHook.targetClass());
        if (targetClass == null || targetClass.directory()) {
            throw new PatcherException(
                "Missing target class entry: " + bytecodeHook.targetClass()
            );
        }

        return hookInjector.injectAtMethodEntry(
            targetClass.readBytes(MAX_IN_MEMORY_ENTRY_BYTES),
            new ClassFileHookInjector.HookRequest(
                bytecodeHook.methodName(),
                bytecodeHook.methodDescriptor(),
                bytecodeHook.hookClass(),
                bytecodeHook.hookMethodName(),
                bytecodeHook.hookMethodDescriptor()
            )
        );
    }

    private byte[] applyBytecodeHookAtOffset(
        final Map<String, ArchiveEntryContent> entries,
        final Set<String> ownedClassEntries,
        final ClassFileHookInjector hookInjector,
        final PatchStep.BytecodeHookAtOffset bytecodeHook
    ) throws IOException {
        if (!ownedClassEntries.contains(bytecodeHook.hookClassEntry())) {
            throw new PatcherException(
                "Missing injected Sculk-owned hook class: " + bytecodeHook.hookClassEntry()
            );
        }

        ArchiveEntryContent hookClass = entries.get(bytecodeHook.hookClassEntry());
        if (hookClass == null || hookClass.directory()) {
            throw new PatcherException(
                "Missing hook class entry: " + bytecodeHook.hookClassEntry()
            );
        }

        hookInjector.validateStaticNoArgHook(
            hookClass.readBytes(MAX_IN_MEMORY_ENTRY_BYTES),
            bytecodeHook.hookMethodName(),
            bytecodeHook.hookMethodDescriptor()
        );

        ArchiveEntryContent targetClass = entries.get(bytecodeHook.targetClass());
        if (targetClass == null || targetClass.directory()) {
            throw new PatcherException(
                "Missing target class entry: " + bytecodeHook.targetClass()
            );
        }

        return hookInjector.injectAtExactOffset(
            targetClass.readBytes(MAX_IN_MEMORY_ENTRY_BYTES),
            new ClassFileHookInjector.ExactOffsetHookRequest(
                bytecodeHook.methodName(),
                bytecodeHook.methodDescriptor(),
                bytecodeHook.expectedOpcode(),
                bytecodeHook.expectedOffset(),
                bytecodeHook.hookClass(),
                bytecodeHook.hookMethodName(),
                bytecodeHook.hookMethodDescriptor()
            )
        );
    }

    private byte[] applyBytecodeHookBeforeMethodCall(
        final Map<String, ArchiveEntryContent> entries,
        final Set<String> ownedClassEntries,
        final ClassFileHookInjector hookInjector,
        final PatchStep.BytecodeHookBeforeMethodCall bytecodeHook
    ) throws IOException {
        if (!ownedClassEntries.contains(bytecodeHook.hookClassEntry())) {
            throw new PatcherException(
                "Missing injected Sculk-owned hook class: " + bytecodeHook.hookClassEntry()
            );
        }

        ArchiveEntryContent hookClass = entries.get(bytecodeHook.hookClassEntry());
        if (hookClass == null || hookClass.directory()) {
            throw new PatcherException(
                "Missing hook class entry: " + bytecodeHook.hookClassEntry()
            );
        }

        hookInjector.validateStaticNoArgHook(
            hookClass.readBytes(MAX_IN_MEMORY_ENTRY_BYTES),
            bytecodeHook.hookMethodName(),
            bytecodeHook.hookMethodDescriptor()
        );

        ArchiveEntryContent targetClass = entries.get(bytecodeHook.targetClass());
        if (targetClass == null || targetClass.directory()) {
            throw new PatcherException(
                "Missing target class entry: " + bytecodeHook.targetClass()
            );
        }

        return hookInjector.injectBeforeMethodCall(
            targetClass.readBytes(MAX_IN_MEMORY_ENTRY_BYTES),
            new ClassFileHookInjector.MethodCallHookRequest(
                bytecodeHook.methodName(),
                bytecodeHook.methodDescriptor(),
                bytecodeHook.expectedInvokeOpcode(),
                bytecodeHook.expectedInvokeOwner(),
                bytecodeHook.expectedInvokeName(),
                bytecodeHook.expectedInvokeDescriptor(),
                bytecodeHook.expectedInvokeOffset(),
                bytecodeHook.hookClass(),
                bytecodeHook.hookMethodName(),
                bytecodeHook.hookMethodDescriptor()
            )
        );
    }

    private byte[] applyBytecodeReplaceExactInvoke(
        final Map<String, ArchiveEntryContent> entries,
        final ClassFileHookInjector hookInjector,
        final PatchStep.BytecodeReplaceExactInvoke replaceInvoke
    ) throws IOException {
        ArchiveEntryContent targetClass = entries.get(replaceInvoke.targetClass());
        if (targetClass == null || targetClass.directory()) {
            throw new PatcherException(
                "Missing target class entry: " + replaceInvoke.targetClass()
            );
        }

        return hookInjector.replaceExactInvocation(
            targetClass.readBytes(MAX_IN_MEMORY_ENTRY_BYTES),
            new ClassFileHookInjector.InvocationReplacementRequest(
                replaceInvoke.methodName(),
                replaceInvoke.methodDescriptor(),
                replaceInvoke.expectedClassSha256(),
                replaceInvoke.expectedInvokeOpcode(),
                replaceInvoke.expectedInvokeOwner(),
                replaceInvoke.expectedInvokeName(),
                replaceInvoke.expectedInvokeDescriptor(),
                replaceInvoke.expectedInvokeOffset(),
                replaceInvoke.replacementStaticOwner(),
                replaceInvoke.replacementStaticName(),
                replaceInvoke.replacementStaticDescriptor(),
                replaceInvoke.allowRepeatedTarget(),
                replaceInvoke.requiredMethodStringConstant()
            )
        );
    }

    private byte[] applyBytecodeReplaceExactInstantiation(
        final Map<String, ArchiveEntryContent> entries,
        final ClassFileHookInjector hookInjector,
        final PatchStep.BytecodeReplaceExactInstantiation replaceInstantiation
    ) throws IOException {
        ArchiveEntryContent targetClass = entries.get(replaceInstantiation.targetClass());
        if (targetClass == null || targetClass.directory()) {
            throw new PatcherException(
                "Missing target class entry: " + replaceInstantiation.targetClass()
            );
        }

        return hookInjector.replaceExactInstantiation(
            targetClass.readBytes(MAX_IN_MEMORY_ENTRY_BYTES),
            new ClassFileHookInjector.InstantiationReplacementRequest(
                replaceInstantiation.methodName(),
                replaceInstantiation.methodDescriptor(),
                replaceInstantiation.expectedType(),
                replaceInstantiation.expectedNewOffset(),
                replaceInstantiation.expectedConstructorDescriptor(),
                replaceInstantiation.expectedConstructorOffset(),
                replaceInstantiation.replacementType(),
                replaceInstantiation.allowRepeatedTarget()
            )
        );
    }

    private byte[] applyBytecodeReplaceExactFieldAccess(
        final Map<String, ArchiveEntryContent> entries,
        final ClassFileHookInjector hookInjector,
        final PatchStep.BytecodeReplaceExactFieldAccess replaceFieldAccess
    ) throws IOException {
        ArchiveEntryContent targetClass = entries.get(replaceFieldAccess.targetClass());
        if (targetClass == null || targetClass.directory()) {
            throw new PatcherException(
                "Missing target class entry: " + replaceFieldAccess.targetClass()
            );
        }

        return hookInjector.replaceExactFieldAccess(
            targetClass.readBytes(MAX_IN_MEMORY_ENTRY_BYTES),
            new ClassFileHookInjector.FieldAccessReplacementRequest(
                replaceFieldAccess.methodName(),
                replaceFieldAccess.methodDescriptor(),
                replaceFieldAccess.expectedFieldOpcode(),
                replaceFieldAccess.expectedFieldOwner(),
                replaceFieldAccess.expectedFieldName(),
                replaceFieldAccess.expectedFieldDescriptor(),
                replaceFieldAccess.expectedFieldOffset(),
                replaceFieldAccess.replacementStaticOwner(),
                replaceFieldAccess.replacementStaticName(),
                replaceFieldAccess.replacementStaticDescriptor(),
                replaceFieldAccess.requiredContextStringConstant(),
                replaceFieldAccess.contextBefore(),
                replaceFieldAccess.contextAfter()
            )
        );
    }

    private byte[] applyBytecodeReplaceExactIntConstant(
        final Map<String, ArchiveEntryContent> entries,
        final ClassFileHookInjector hookInjector,
        final PatchStep.BytecodeReplaceExactIntConstant replaceIntConstant
    ) throws IOException {
        ArchiveEntryContent targetClass = entries.get(replaceIntConstant.targetClass());
        if (targetClass == null || targetClass.directory()) {
            throw new PatcherException(
                "Missing target class entry: " + replaceIntConstant.targetClass()
            );
        }

        return hookInjector.replaceExactIntConstant(
            targetClass.readBytes(MAX_IN_MEMORY_ENTRY_BYTES),
            new ClassFileHookInjector.IntConstantReplacementRequest(
                replaceIntConstant.methodName(),
                replaceIntConstant.methodDescriptor(),
                replaceIntConstant.expectedOpcode(),
                replaceIntConstant.expectedValue(),
                replaceIntConstant.replacementValue(),
                replaceIntConstant.expectedOffset(),
                replaceIntConstant.requiredContextStringConstant(),
                replaceIntConstant.contextBefore(),
                replaceIntConstant.contextAfter()
            )
        );
    }

    private byte[] applyBytecodeReplaceExactPlayerChunkSelection(
        final Map<String, ArchiveEntryContent> entries,
        final ClassFileHookInjector hookInjector,
        final PatchStep.BytecodeReplaceExactPlayerChunkSelection replaceSelection
    ) throws IOException {
        ArchiveEntryContent targetClass = entries.get(replaceSelection.targetClass());
        if (targetClass == null || targetClass.directory()) {
            throw new PatcherException(
                "Missing target class entry: " + replaceSelection.targetClass()
            );
        }

        return hookInjector.replaceExactPlayerChunkSelection(
            targetClass.readBytes(MAX_IN_MEMORY_ENTRY_BYTES),
            new ClassFileHookInjector.PlayerChunkSelectionReplacementRequest(
                replaceSelection.methodName(),
                replaceSelection.methodDescriptor(),
                replaceSelection.expectedClassSha256(),
                replaceSelection.pendingChunksFieldName(),
                replaceSelection.pendingChunksFieldDescriptor(),
                replaceSelection.memoryConnectionFieldName(),
                replaceSelection.memoryConnectionFieldDescriptor(),
                replaceSelection.batchQuotaFieldName(),
                replaceSelection.batchQuotaFieldDescriptor(),
                replaceSelection.replacementStaticOwner(),
                replaceSelection.replacementStaticName(),
                replaceSelection.replacementStaticDescriptor()
            )
        );
    }

    private byte[] applyReplaceExactStringConstant(
        final Map<String, ArchiveEntryContent> entries,
        final ClassFileHookInjector hookInjector,
        final PatchStep.ReplaceExactStringConstant replaceString
    ) throws IOException {
        ArchiveEntryContent targetClass = entries.get(replaceString.targetClass());
        if (targetClass == null || targetClass.directory()) {
            throw new PatcherException(
                "Missing target class entry: " + replaceString.targetClass()
            );
        }

        return hookInjector.replaceExactStringConstant(
            targetClass.readBytes(MAX_IN_MEMORY_ENTRY_BYTES),
            replaceString.methodName(),
            replaceString.methodDescriptor(),
            replaceString.expectedValue(),
            replaceString.replacementValue()
        );
    }

    private byte[] applyReplaceExactStringConcatRecipe(
        final Map<String, ArchiveEntryContent> entries,
        final ClassFileHookInjector hookInjector,
        final PatchStep.ReplaceExactStringConcatRecipe replaceRecipe
    ) throws IOException {
        ArchiveEntryContent targetClass = entries.get(replaceRecipe.targetClass());
        if (targetClass == null || targetClass.directory()) {
            throw new PatcherException(
                "Missing target class entry: " + replaceRecipe.targetClass()
            );
        }

        return hookInjector.replaceExactStringConcatRecipe(
            targetClass.readBytes(MAX_IN_MEMORY_ENTRY_BYTES),
            replaceRecipe.methodName(),
            replaceRecipe.methodDescriptor(),
            replaceRecipe.expectedValue(),
            replaceRecipe.replacementValue()
        );
    }

    private byte[] applyReplaceExactEnumBooleanConstructorArgument(
        final Map<String, ArchiveEntryContent> entries,
        final ClassFileHookInjector hookInjector,
        final PatchStep.ReplaceExactEnumBooleanConstructorArgument replaceEnumBoolean
    ) throws IOException {
        ArchiveEntryContent targetClass = entries.get(replaceEnumBoolean.targetClass());
        if (targetClass == null || targetClass.directory()) {
            throw new PatcherException(
                "Missing target class entry: " + replaceEnumBoolean.targetClass()
            );
        }

        return hookInjector.replaceExactEnumBooleanConstructorArgument(
            targetClass.readBytes(MAX_IN_MEMORY_ENTRY_BYTES),
            replaceEnumBoolean.enumConstantName(),
            replaceEnumBoolean.constructorDescriptor(),
            replaceEnumBoolean.expectedValue(),
            replaceEnumBoolean.replacementValue()
        );
    }

    private static ClassByteSource classEntrySource(
        final Map<String, ArchiveEntryContent> entries
    ) {
        return classEntry -> {
            ArchiveEntryContent content = entries.get(classEntry);
            if (content == null || content.directory() || !classEntry.endsWith(".class")) {
                return null;
            }
            return content.readBytes(MAX_IN_MEMORY_ENTRY_BYTES);
        };
    }

    record TransformationResult(String targetClass, byte[] classBytes) {
        TransformationResult {
            if (targetClass == null || targetClass.isBlank()) {
                throw new IllegalArgumentException("Transformed class target is required");
            }
            classBytes = classBytes.clone();
        }

        @Override
        public byte[] classBytes() {
            return this.classBytes.clone();
        }
    }
}
