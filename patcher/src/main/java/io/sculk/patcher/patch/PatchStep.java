package io.sculk.patcher.patch;

import java.nio.file.Path;
import java.util.Optional;

public sealed interface PatchStep permits PatchStep.CopyOwnedFile, PatchStep.CopyOwnedClass, PatchStep.StripSignatures, PatchStep.BytecodeHook, PatchStep.BytecodeHookAtOffset, PatchStep.BytecodeHookBeforeMethodCall, PatchStep.BytecodeReplaceExactInvoke, PatchStep.BytecodeReplaceExactInstantiation, PatchStep.BytecodeReplaceExactFieldAccess, PatchStep.BytecodeReplaceExactIntConstant, PatchStep.BytecodeReplaceExactPlayerChunkSelection, PatchStep.ReplaceExactStringConstant, PatchStep.ReplaceExactStringConcatRecipe, PatchStep.ReplaceExactEnumBooleanConstructorArgument {
    String id();

    PatchStepType type();

    String description();

    String origin();

    default Optional<String> containerJar() {
        return Optional.empty();
    }

    record CopyOwnedFile(
        String id,
        Path source,
        String target,
        String description,
        Optional<String> containerJar,
        String origin,
        Optional<String> expectedTargetSha256,
        boolean optionalSource,
        Optional<io.sculk.patcher.assets.AssetResource> packagedSource
    ) implements PatchStep {
        public CopyOwnedFile(
            final String id,
            final Path source,
            final String target,
            final String description,
            final Optional<String> containerJar,
            final String origin
        ) {
            this(id, source, target, description, containerJar, origin, Optional.empty(), false);
        }

        public CopyOwnedFile(
            final String id,
            final Path source,
            final String target,
            final String description,
            final Optional<String> containerJar,
            final String origin,
            final Optional<String> expectedTargetSha256
        ) {
            this(
                id,
                source,
                target,
                description,
                containerJar,
                origin,
                expectedTargetSha256,
                false
            );
        }

        public CopyOwnedFile(String id, Path source, String target, String description,
                             Optional<String> containerJar, String origin,
                             Optional<String> expectedTargetSha256, boolean optionalSource) {
            this(id, source, target, description, containerJar, origin, expectedTargetSha256,
                optionalSource, Optional.empty());
        }

        public String sourceDescription() {
            return packagedSource.map(Object::toString).orElseGet(source::toString);
        }

        public CopyOwnedFile {
            containerJar = containerJar.map(value -> value.replace('\\', '/'));
            expectedTargetSha256 = expectedTargetSha256.map(value -> {
                String normalized = value.toLowerCase(java.util.Locale.ROOT);
                if (!normalized.matches("[0-9a-f]{64}")) {
                    throw new io.sculk.patcher.PatcherException(
                        "copyOwnedFile expectedTargetSha256 must be exactly 64 hexadecimal characters"
                    );
                }
                return normalized;
            });
        }

        @Override
        public PatchStepType type() {
            return PatchStepType.COPY_OWNED_FILE;
        }
    }

    record CopyOwnedClass(
        String id,
        Path source,
        String target,
        String description,
        Optional<String> containerJar,
        String origin
    ) implements PatchStep {
        public CopyOwnedClass {
            containerJar = containerJar.map(value -> value.replace('\\', '/'));
        }

        @Override
        public PatchStepType type() {
            return PatchStepType.COPY_OWNED_CLASS;
        }
    }

    record StripSignatures(
        String id,
        String description,
        Optional<String> containerJar,
        String origin
    ) implements PatchStep {
        public StripSignatures {
            containerJar = containerJar.map(value -> value.replace('\\', '/'));
        }

        @Override
        public PatchStepType type() {
            return PatchStepType.STRIP_SIGNATURES;
        }
    }

    record BytecodeHook(
        String id,
        String targetClass,
        String methodName,
        String methodDescriptor,
        String hookClass,
        String hookMethodName,
        String hookMethodDescriptor,
        String description,
        Optional<String> containerJar,
        String origin
    ) implements PatchStep {
        public BytecodeHook {
            containerJar = containerJar.map(value -> value.replace('\\', '/'));
        }

        @Override
        public PatchStepType type() {
            return PatchStepType.BYTECODE_HOOK;
        }

        public String hookClassEntry() {
            return this.hookClass + ".class";
        }
    }

    record BytecodeHookAtOffset(
        String id,
        String targetClass,
        String methodName,
        String methodDescriptor,
        int expectedOpcode,
        int expectedOffset,
        String hookClass,
        String hookMethodName,
        String hookMethodDescriptor,
        String description,
        Optional<String> containerJar,
        String origin
    ) implements PatchStep {
        public BytecodeHookAtOffset {
            containerJar = containerJar.map(value -> value.replace('\\', '/'));
        }

        @Override
        public PatchStepType type() {
            return PatchStepType.BYTECODE_HOOK_AT_OFFSET;
        }

        public String hookClassEntry() {
            return this.hookClass + ".class";
        }
    }

    record BytecodeHookBeforeMethodCall(
        String id,
        String targetClass,
        String methodName,
        String methodDescriptor,
        int expectedInvokeOpcode,
        String expectedInvokeOwner,
        String expectedInvokeName,
        String expectedInvokeDescriptor,
        int expectedInvokeOffset,
        String hookClass,
        String hookMethodName,
        String hookMethodDescriptor,
        String description,
        Optional<String> containerJar,
        String origin
    ) implements PatchStep {
        public BytecodeHookBeforeMethodCall {
            containerJar = containerJar.map(value -> value.replace('\\', '/'));
        }

        @Override
        public PatchStepType type() {
            return PatchStepType.BYTECODE_HOOK_BEFORE_METHOD_CALL;
        }

        public String hookClassEntry() {
            return this.hookClass + ".class";
        }
    }

    record BytecodeReplaceExactInvoke(
        String id,
        String targetClass,
        String methodName,
        String methodDescriptor,
        Optional<String> expectedClassSha256,
        int expectedInvokeOpcode,
        String expectedInvokeOwner,
        String expectedInvokeName,
        String expectedInvokeDescriptor,
        int expectedInvokeOffset,
        String replacementStaticOwner,
        String replacementStaticName,
        String replacementStaticDescriptor,
        boolean allowRepeatedTarget,
        Optional<String> requiredMethodStringConstant,
        String description,
        Optional<String> containerJar,
        String origin
    ) implements PatchStep {
        public BytecodeReplaceExactInvoke(
            final String id,
            final String targetClass,
            final String methodName,
            final String methodDescriptor,
            final int expectedInvokeOpcode,
            final String expectedInvokeOwner,
            final String expectedInvokeName,
            final String expectedInvokeDescriptor,
            final int expectedInvokeOffset,
            final String replacementStaticOwner,
            final String replacementStaticName,
            final String replacementStaticDescriptor,
            final boolean allowRepeatedTarget,
            final Optional<String> requiredMethodStringConstant,
            final String description,
            final Optional<String> containerJar,
            final String origin
        ) {
            this(
                id,
                targetClass,
                methodName,
                methodDescriptor,
                Optional.empty(),
                expectedInvokeOpcode,
                expectedInvokeOwner,
                expectedInvokeName,
                expectedInvokeDescriptor,
                expectedInvokeOffset,
                replacementStaticOwner,
                replacementStaticName,
                replacementStaticDescriptor,
                allowRepeatedTarget,
                requiredMethodStringConstant,
                description,
                containerJar,
                origin
            );
        }

        public BytecodeReplaceExactInvoke {
            containerJar = containerJar.map(value -> value.replace('\\', '/'));
            expectedClassSha256 = expectedClassSha256.map(value -> value.toLowerCase(java.util.Locale.ROOT));
        }

        @Override
        public PatchStepType type() {
            return PatchStepType.BYTECODE_REPLACE_EXACT_INVOKE;
        }
    }

    record BytecodeReplaceExactInstantiation(
        String id,
        String targetClass,
        String methodName,
        String methodDescriptor,
        String expectedType,
        int expectedNewOffset,
        String expectedConstructorDescriptor,
        int expectedConstructorOffset,
        String replacementType,
        boolean allowRepeatedTarget,
        String description,
        Optional<String> containerJar,
        String origin
    ) implements PatchStep {
        public BytecodeReplaceExactInstantiation {
            containerJar = containerJar.map(value -> value.replace('\\', '/'));
        }

        @Override
        public PatchStepType type() {
            return PatchStepType.BYTECODE_REPLACE_EXACT_INSTANTIATION;
        }
    }

    record BytecodeReplaceExactFieldAccess(
        String id,
        String targetClass,
        String methodName,
        String methodDescriptor,
        int expectedFieldOpcode,
        String expectedFieldOwner,
        String expectedFieldName,
        String expectedFieldDescriptor,
        int expectedFieldOffset,
        String replacementStaticOwner,
        String replacementStaticName,
        String replacementStaticDescriptor,
        Optional<String> requiredContextStringConstant,
        int contextBefore,
        int contextAfter,
        String description,
        Optional<String> containerJar,
        String origin
    ) implements PatchStep {
        public BytecodeReplaceExactFieldAccess {
            containerJar = containerJar.map(value -> value.replace('\\', '/'));
        }

        @Override
        public PatchStepType type() {
            return PatchStepType.BYTECODE_REPLACE_EXACT_FIELD_ACCESS;
        }
    }

    record BytecodeReplaceExactIntConstant(
        String id,
        String targetClass,
        String methodName,
        String methodDescriptor,
        int expectedOpcode,
        int expectedValue,
        int replacementValue,
        int expectedOffset,
        Optional<String> requiredContextStringConstant,
        int contextBefore,
        int contextAfter,
        String description,
        Optional<String> containerJar,
        String origin
    ) implements PatchStep {
        public BytecodeReplaceExactIntConstant {
            containerJar = containerJar.map(value -> value.replace('\\', '/'));
        }

        @Override
        public PatchStepType type() {
            return PatchStepType.BYTECODE_REPLACE_EXACT_INT_CONSTANT;
        }
    }

    record BytecodeReplaceExactPlayerChunkSelection(
        String id,
        String targetClass,
        String methodName,
        String methodDescriptor,
        String expectedClassSha256,
        String pendingChunksFieldName,
        String pendingChunksFieldDescriptor,
        String memoryConnectionFieldName,
        String memoryConnectionFieldDescriptor,
        String batchQuotaFieldName,
        String batchQuotaFieldDescriptor,
        String replacementStaticOwner,
        String replacementStaticName,
        String replacementStaticDescriptor,
        String description,
        Optional<String> containerJar,
        String origin
    ) implements PatchStep {
        public BytecodeReplaceExactPlayerChunkSelection {
            containerJar = containerJar.map(value -> value.replace('\\', '/'));
        }

        @Override
        public PatchStepType type() {
            return PatchStepType.BYTECODE_REPLACE_EXACT_PLAYER_CHUNK_SELECTION;
        }
    }

    record ReplaceExactStringConstant(
        String id,
        String targetClass,
        String methodName,
        String methodDescriptor,
        String expectedValue,
        String replacementValue,
        String description,
        Optional<String> containerJar,
        String origin
    ) implements PatchStep {
        public ReplaceExactStringConstant {
            containerJar = containerJar.map(value -> value.replace('\\', '/'));
        }

        @Override
        public PatchStepType type() {
            return PatchStepType.REPLACE_EXACT_STRING_CONSTANT;
        }
    }

    record ReplaceExactStringConcatRecipe(
        String id,
        String targetClass,
        String methodName,
        String methodDescriptor,
        String expectedValue,
        String replacementValue,
        String description,
        Optional<String> containerJar,
        String origin
    ) implements PatchStep {
        public ReplaceExactStringConcatRecipe {
            containerJar = containerJar.map(value -> value.replace('\\', '/'));
        }

        @Override
        public PatchStepType type() {
            return PatchStepType.REPLACE_EXACT_STRING_CONCAT_RECIPE;
        }
    }

    record ReplaceExactEnumBooleanConstructorArgument(
        String id,
        String targetClass,
        String enumConstantName,
        String constructorDescriptor,
        boolean expectedValue,
        boolean replacementValue,
        String description,
        Optional<String> containerJar,
        String origin
    ) implements PatchStep {
        public ReplaceExactEnumBooleanConstructorArgument {
            containerJar = containerJar.map(value -> value.replace('\\', '/'));
        }

        @Override
        public PatchStepType type() {
            return PatchStepType.REPLACE_EXACT_ENUM_BOOLEAN_CONSTRUCTOR_ARGUMENT;
        }
    }
}
