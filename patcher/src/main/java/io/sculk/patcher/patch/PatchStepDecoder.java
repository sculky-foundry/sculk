package io.sculk.patcher.patch;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.json.JSONValue;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

final class PatchStepDecoder {
    private static final Set<String> COMMON_STEP_FIELDS = Set.of(
        "id",
        "type",
        "description",
        "containerJar"
    );
    private static final Set<String> ALL_STEP_FIELDS = Set.of(
        "id",
        "type",
        "description",
        "containerJar",
        "source",
        "target",
        "expectedTargetSha256",
        "optionalSource",
        "asset",
        "invertRgbForPreview",
        "targetClass",
        "methodName",
        "methodDescriptor",
        "hookClass",
        "hookMethodName",
        "hookMethodDescriptor",
        "expectedOpcode",
        "expectedOffset",
        "expectedInvokeOpcode",
        "expectedInvokeOwner",
        "expectedInvokeName",
        "expectedInvokeDescriptor",
        "expectedInvokeOffset",
        "replacementStaticOwner",
        "replacementStaticName",
        "replacementStaticDescriptor",
        "allowRepeatedTarget",
        "requiredMethodStringConstant",
        "expectedType",
        "expectedNewOffset",
        "expectedConstructorDescriptor",
        "expectedConstructorOffset",
        "replacementType",
        "expectedFieldOpcode",
        "expectedFieldOwner",
        "expectedFieldName",
        "expectedFieldDescriptor",
        "expectedFieldOffset",
        "requiredContextStringConstant",
        "contextBefore",
        "contextAfter",
        "expectedValue",
        "replacementValue",
        "expectedClassSha256",
        "pendingChunksFieldName",
        "pendingChunksFieldDescriptor",
        "memoryConnectionFieldName",
        "memoryConnectionFieldDescriptor",
        "batchQuotaFieldName",
        "batchQuotaFieldDescriptor",
        "enumConstantName",
        "constructorDescriptor"
    );

    private final WorkspacePathValidator pathValidator;
    private final PatchContractVerifier contracts;

    PatchStepDecoder(
        final WorkspacePathValidator pathValidator,
        final PatchContractVerifier contracts
    ) {
        this.pathValidator = pathValidator;
        this.contracts = contracts;
    }

    static Set<String> allStepFields() {
        return ALL_STEP_FIELDS;
    }

    PatchStep decode(
        final Path workspace,
        final boolean preview,
        final Path patchSetRoot,
        final Path sourceRoot,
        final Path overlayClassesRoot,
        final JSONValue.JSONObject object,
        final String origin
    ) {
        String id = object.requiredString("id");
        if (id.isBlank()) {
            throw new PatcherException("Patch step id must not be blank");
        }

        PatchStepType type = PatchStepType.parse(object.requiredString("type"));
        object.requireOnlyFields(allowedStepFields(type), "$.steps[" + id + "]");
        String description = object.optional("description").map(JSONValue::asString).orElse("");

        return switch (type) {
            case COPY_OWNED_FILE -> this.readCopyOwnedFileStep(
                workspace, preview, patchSetRoot, sourceRoot, object, id, description, origin
            );
            case COPY_OWNED_CLASS -> this.readCopyOwnedClassStep(
                overlayClassesRoot, object, id, description, origin
            );
            case STRIP_SIGNATURES -> this.readStripSignaturesStep(object, id, description, origin);
            case BYTECODE_HOOK -> this.readBytecodeHookStep(object, id, description, origin);
            case BYTECODE_HOOK_AT_OFFSET -> this.readBytecodeHookAtOffsetStep(object, id, description, origin);
            case BYTECODE_HOOK_BEFORE_METHOD_CALL ->
                this.readBytecodeHookBeforeMethodCallStep(object, id, description, origin);
            case BYTECODE_REPLACE_EXACT_INVOKE ->
                this.readBytecodeReplaceExactInvokeStep(object, id, description, origin);
            case BYTECODE_REPLACE_EXACT_INSTANTIATION ->
                this.readBytecodeReplaceExactInstantiationStep(object, id, description, origin);
            case BYTECODE_REPLACE_EXACT_FIELD_ACCESS ->
                this.readBytecodeReplaceExactFieldAccessStep(object, id, description, origin);
            case BYTECODE_REPLACE_EXACT_INT_CONSTANT ->
                this.readBytecodeReplaceExactIntConstantStep(object, id, description, origin);
            case BYTECODE_REPLACE_EXACT_PLAYER_CHUNK_SELECTION ->
                this.readBytecodeReplaceExactPlayerChunkSelectionStep(object, id, description, origin);
            case REPLACE_EXACT_STRING_CONSTANT ->
                this.readReplaceExactStringConstantStep(object, id, description, origin);
            case REPLACE_EXACT_STRING_CONCAT_RECIPE ->
                this.readReplaceExactStringConcatRecipeStep(object, id, description, origin);
            case REPLACE_EXACT_ENUM_BOOLEAN_CONSTRUCTOR_ARGUMENT ->
                this.readReplaceExactEnumBooleanConstructorArgumentStep(object, id, description, origin);
        };
    }

    private static Set<String> allowedStepFields(final PatchStepType type) {
        Set<String> fields = new HashSet<>(COMMON_STEP_FIELDS);
        switch (type) {
            case COPY_OWNED_FILE -> fields.addAll(Set.of(
                "source", "target", "expectedTargetSha256", "optionalSource", "asset", "invertRgbForPreview"
            ));
            case COPY_OWNED_CLASS -> fields.addAll(Set.of("source", "target"));
            case STRIP_SIGNATURES -> { }
            case BYTECODE_HOOK -> fields.addAll(Set.of(
                "targetClass", "methodName", "methodDescriptor",
                "hookClass", "hookMethodName", "hookMethodDescriptor"
            ));
            case BYTECODE_HOOK_AT_OFFSET -> fields.addAll(Set.of(
                "targetClass", "methodName", "methodDescriptor", "expectedOpcode",
                "expectedOffset", "hookClass", "hookMethodName", "hookMethodDescriptor"
            ));
            case BYTECODE_HOOK_BEFORE_METHOD_CALL -> fields.addAll(Set.of(
                "targetClass", "methodName", "methodDescriptor", "expectedInvokeOpcode",
                "expectedInvokeOwner", "expectedInvokeName", "expectedInvokeDescriptor",
                "expectedInvokeOffset", "hookClass", "hookMethodName", "hookMethodDescriptor"
            ));
            case BYTECODE_REPLACE_EXACT_INVOKE -> fields.addAll(Set.of(
                "targetClass", "methodName", "methodDescriptor", "expectedInvokeOpcode",
                "expectedInvokeOwner", "expectedInvokeName", "expectedInvokeDescriptor",
                "expectedInvokeOffset", "replacementStaticOwner", "replacementStaticName",
                "replacementStaticDescriptor", "allowRepeatedTarget",
                "requiredMethodStringConstant", "expectedClassSha256"
            ));
            case BYTECODE_REPLACE_EXACT_INSTANTIATION -> fields.addAll(Set.of(
                "targetClass", "methodName", "methodDescriptor", "expectedType",
                "expectedNewOffset", "expectedConstructorDescriptor",
                "expectedConstructorOffset", "replacementType", "allowRepeatedTarget"
            ));
            case BYTECODE_REPLACE_EXACT_FIELD_ACCESS -> fields.addAll(Set.of(
                "targetClass", "methodName", "methodDescriptor", "expectedFieldOpcode",
                "expectedFieldOwner", "expectedFieldName", "expectedFieldDescriptor",
                "expectedFieldOffset", "replacementStaticOwner", "replacementStaticName",
                "replacementStaticDescriptor", "requiredContextStringConstant",
                "contextBefore", "contextAfter"
            ));
            case BYTECODE_REPLACE_EXACT_INT_CONSTANT -> fields.addAll(Set.of(
                "targetClass", "methodName", "methodDescriptor", "expectedOpcode",
                "expectedValue", "replacementValue", "expectedOffset",
                "requiredContextStringConstant", "contextBefore", "contextAfter"
            ));
            case BYTECODE_REPLACE_EXACT_PLAYER_CHUNK_SELECTION -> fields.addAll(Set.of(
                "targetClass", "methodName", "methodDescriptor", "expectedClassSha256",
                "pendingChunksFieldName", "pendingChunksFieldDescriptor",
                "memoryConnectionFieldName", "memoryConnectionFieldDescriptor",
                "batchQuotaFieldName", "batchQuotaFieldDescriptor",
                "replacementStaticOwner", "replacementStaticName", "replacementStaticDescriptor"
            ));
            case REPLACE_EXACT_STRING_CONSTANT, REPLACE_EXACT_STRING_CONCAT_RECIPE ->
                fields.addAll(Set.of(
                    "targetClass", "methodName", "methodDescriptor",
                    "expectedValue", "replacementValue"
                ));
            case REPLACE_EXACT_ENUM_BOOLEAN_CONSTRUCTOR_ARGUMENT -> fields.addAll(Set.of(
                "targetClass", "enumConstantName", "constructorDescriptor",
                "expectedValue", "replacementValue"
            ));
        }
        return Set.copyOf(fields);
    }

    private PatchStep readCopyOwnedFileStep(
        final Path workspace,
        final boolean preview,
        final Path patchSetRoot,
        final Path sourceRoot,
        final JSONValue.JSONObject object,
        final String id,
        final String description,
        final String origin
    ) {
        if (object.optional("asset").isPresent()) {
            if (object.optional("source").isPresent() || object.optionalBoolean("optionalSource", false)) {
                throw new PatcherException("Packaged assets require an exclusive, mandatory asset source");
            }
            String target = object.requiredString("target");
            this.contracts.validateJarEntryTarget(target);
            boolean invertRgbForPreview = object.optionalBoolean("invertRgbForPreview", false);
            var asset = io.sculk.patcher.assets.AssetsPackage.resource(workspace,
                object.requiredString("asset"), preview && invertRgbForPreview);
            return new PatchStep.CopyOwnedFile(id, asset.archive(), target, description,
                this.readOptionalContainerJar(object), origin,
                object.optional("expectedTargetSha256").map(JSONValue::asString), false, Optional.of(asset));
        }
        if (object.optional("invertRgbForPreview").isPresent()) {
            throw new PatcherException("RGB inversion requires a packaged asset source");
        }
        Path relativePath = Path.of(object.requiredString("source"));
        if (relativePath.isAbsolute()) {
            throw new PatcherException("Patch step paths must be relative: " + relativePath);
        }

        boolean optionalSource = object.optionalBoolean("optionalSource", false);
        Path patchFile = this.pathValidator.resolveInside(patchSetRoot, relativePath);
        if (!Files.isRegularFile(patchFile) && !patchSetRoot.equals(sourceRoot)) {
            patchFile = this.pathValidator.resolveInside(sourceRoot, relativePath);
        }
        if (!optionalSource && !Files.isRegularFile(patchFile)) {
            throw new PatcherException("Missing patch step file: " + patchFile);
        }

        String target = object.requiredString("target");
        this.contracts.validateJarEntryTarget(target);
        return new PatchStep.CopyOwnedFile(
            id,
            patchFile,
            target,
            description,
            this.readOptionalContainerJar(object),
            origin,
            object.optional("expectedTargetSha256").map(JSONValue::asString),
            optionalSource
        );
    }

    private PatchStep readCopyOwnedClassStep(
        final Path overlayClassesRoot,
        final JSONValue.JSONObject object,
        final String id,
        final String description,
        final String origin
    ) {
        Path relativePath = Path.of(object.requiredString("source"));
        if (relativePath.isAbsolute()) {
            throw new PatcherException("Overlay class source paths must be relative: " + relativePath);
        }

        if (!this.contracts.isClassPath(relativePath.toString())) {
            throw new PatcherException("copyOwnedClass source must end in .class: " + relativePath);
        }

        Path classFile = this.pathValidator.resolveInside(overlayClassesRoot, relativePath);
        if (!Files.isRegularFile(classFile)) {
            throw new PatcherException("Missing compiled overlay class: " + classFile);
        }

        String target = object.requiredString("target");
        this.contracts.validateJarEntryTarget(target);
        this.contracts.validateClassTarget(target);
        return new PatchStep.CopyOwnedClass(
            id, classFile, target, description, this.readOptionalContainerJar(object), origin
        );
    }

    private PatchStep readStripSignaturesStep(
        final JSONValue.JSONObject object,
        final String id,
        final String description,
        final String origin
    ) {
        return new PatchStep.StripSignatures(id, description, this.readOptionalContainerJar(object), origin);
    }

    private PatchStep readBytecodeHookStep(
        final JSONValue.JSONObject object,
        final String id,
        final String description,
        final String origin
    ) {
        String targetClass = this.readTargetClass(object);
        String methodName = object.requiredString("methodName");
        String methodDescriptor = object.requiredString("methodDescriptor");
        this.contracts.validateMethodReference(methodName, methodDescriptor, "target");

        String hookClass = object.requiredString("hookClass");
        this.contracts.validateInternalClassName(hookClass);
        String hookMethodName = object.requiredString("hookMethodName");
        String hookMethodDescriptor = object.requiredString("hookMethodDescriptor");
        this.contracts.validateMethodReference(hookMethodName, hookMethodDescriptor, "hook");
        if (!"()V".equals(hookMethodDescriptor)) {
            throw new PatcherException("bytecodeHook hook descriptor must be static no-arg void: " + hookMethodDescriptor);
        }

        return new PatchStep.BytecodeHook(
            id,
            targetClass,
            methodName,
            methodDescriptor,
            hookClass,
            hookMethodName,
            hookMethodDescriptor,
            description,
            this.readOptionalContainerJar(object),
            origin
        );
    }

    private PatchStep readBytecodeHookAtOffsetStep(
        final JSONValue.JSONObject object,
        final String id,
        final String description,
        final String origin
    ) {
        String targetClass = this.readTargetClass(object);
        String methodName = object.requiredString("methodName");
        String methodDescriptor = object.requiredString("methodDescriptor");
        this.contracts.validateMethodReference(methodName, methodDescriptor, "target");

        int expectedOpcode = this.contracts.parseBytecodeOpcode(object.requiredString("expectedOpcode"));
        long expectedOffset = object.requiredLong("expectedOffset");
        if (expectedOffset < 0L || expectedOffset > Integer.MAX_VALUE) {
            throw new PatcherException("bytecodeHookAtOffset expected offset is invalid: " + expectedOffset);
        }

        String hookClass = object.requiredString("hookClass");
        this.contracts.validateInternalClassName(hookClass);
        String hookMethodName = object.requiredString("hookMethodName");
        String hookMethodDescriptor = object.requiredString("hookMethodDescriptor");
        this.contracts.validateMethodReference(hookMethodName, hookMethodDescriptor, "hook");
        if (!"()V".equals(hookMethodDescriptor)) {
            throw new PatcherException(
                "bytecodeHookAtOffset hook descriptor must be static no-arg void: " + hookMethodDescriptor
            );
        }

        return new PatchStep.BytecodeHookAtOffset(
            id,
            targetClass,
            methodName,
            methodDescriptor,
            expectedOpcode,
            (int) expectedOffset,
            hookClass,
            hookMethodName,
            hookMethodDescriptor,
            description,
            this.readOptionalContainerJar(object),
            origin
        );
    }

    private PatchStep readBytecodeHookBeforeMethodCallStep(
        final JSONValue.JSONObject object,
        final String id,
        final String description,
        final String origin
    ) {
        String targetClass = this.readTargetClass(object);
        String methodName = object.requiredString("methodName");
        String methodDescriptor = object.requiredString("methodDescriptor");
        this.contracts.validateMethodReference(methodName, methodDescriptor, "target");

        int expectedInvokeOpcode = this.contracts.parseInvokeOpcode(object.requiredString("expectedInvokeOpcode"));
        String expectedInvokeOwner = object.requiredString("expectedInvokeOwner");
        this.contracts.validateInternalClassName(expectedInvokeOwner);
        String expectedInvokeName = object.requiredString("expectedInvokeName");
        String expectedInvokeDescriptor = object.requiredString("expectedInvokeDescriptor");
        this.contracts.validateMethodReference(expectedInvokeName, expectedInvokeDescriptor, "expected invoke");
        long expectedInvokeOffset = object.requiredLong("expectedInvokeOffset");
        if (expectedInvokeOffset < 0L || expectedInvokeOffset > Integer.MAX_VALUE) {
            throw new PatcherException(
                "bytecodeHookBeforeMethodCall expected invoke offset is invalid: " + expectedInvokeOffset
            );
        }

        String hookClass = object.requiredString("hookClass");
        this.contracts.validateInternalClassName(hookClass);
        String hookMethodName = object.requiredString("hookMethodName");
        String hookMethodDescriptor = object.requiredString("hookMethodDescriptor");
        this.contracts.validateMethodReference(hookMethodName, hookMethodDescriptor, "hook");
        if (!"()V".equals(hookMethodDescriptor)) {
            throw new PatcherException(
                "bytecodeHookBeforeMethodCall hook descriptor must be static no-arg void: " + hookMethodDescriptor
            );
        }

        return new PatchStep.BytecodeHookBeforeMethodCall(
            id,
            targetClass,
            methodName,
            methodDescriptor,
            expectedInvokeOpcode,
            expectedInvokeOwner,
            expectedInvokeName,
            expectedInvokeDescriptor,
            (int) expectedInvokeOffset,
            hookClass,
            hookMethodName,
            hookMethodDescriptor,
            description,
            this.readOptionalContainerJar(object),
            origin
        );
    }

    private PatchStep readBytecodeReplaceExactInvokeStep(
        final JSONValue.JSONObject object,
        final String id,
        final String description,
        final String origin
    ) {
        String targetClass = this.readTargetClass(object);
        String methodName = object.requiredString("methodName");
        String methodDescriptor = object.requiredString("methodDescriptor");
        this.contracts.validateMethodReference(methodName, methodDescriptor, "target");

        Optional<String> expectedClassSha256 = object.optional("expectedClassSha256")
            .map(JSONValue::asString)
            .map(value -> this.contracts.normalizeSha256(
                value,
                "Invalid exact invocation target class SHA-256"
            ));
        int expectedInvokeOpcode = this.contracts.parseInvokeOpcode(object.requiredString("expectedInvokeOpcode"));
        String expectedInvokeOwner = object.requiredString("expectedInvokeOwner");
        this.contracts.validateInternalClassName(expectedInvokeOwner);
        String expectedInvokeName = object.requiredString("expectedInvokeName");
        String expectedInvokeDescriptor = object.requiredString("expectedInvokeDescriptor");
        this.contracts.validateMethodReference(expectedInvokeName, expectedInvokeDescriptor, "expected invoke");
        long expectedInvokeOffset = object.requiredLong("expectedInvokeOffset");
        if (expectedInvokeOffset < 0L || expectedInvokeOffset > Integer.MAX_VALUE) {
            throw new PatcherException(
                "bytecodeReplaceExactInvoke expected invoke offset is invalid: " + expectedInvokeOffset
            );
        }

        String replacementStaticOwner = object.requiredString("replacementStaticOwner");
        this.contracts.validateInternalClassName(replacementStaticOwner);
        String replacementStaticName = object.requiredString("replacementStaticName");
        String replacementStaticDescriptor = object.requiredString("replacementStaticDescriptor");
        this.contracts.validateMethodReference(
            replacementStaticName, replacementStaticDescriptor, "replacement static"
        );
        boolean allowRepeatedTarget = object.optionalBoolean("allowRepeatedTarget", false);
        Optional<String> requiredMethodStringConstant = object.optional("requiredMethodStringConstant")
            .map(JSONValue::asString)
            .filter(value -> !value.isBlank());
        if ("*".equals(methodName) && requiredMethodStringConstant.isEmpty()) {
            throw new PatcherException(
                "bytecodeReplaceExactInvoke wildcard methodName requires requiredMethodStringConstant"
            );
        }

        return new PatchStep.BytecodeReplaceExactInvoke(
            id,
            targetClass,
            methodName,
            methodDescriptor,
            expectedClassSha256,
            expectedInvokeOpcode,
            expectedInvokeOwner,
            expectedInvokeName,
            expectedInvokeDescriptor,
            (int) expectedInvokeOffset,
            replacementStaticOwner,
            replacementStaticName,
            replacementStaticDescriptor,
            allowRepeatedTarget,
            requiredMethodStringConstant,
            description,
            this.readOptionalContainerJar(object),
            origin
        );
    }

    private PatchStep readBytecodeReplaceExactInstantiationStep(
        final JSONValue.JSONObject object,
        final String id,
        final String description,
        final String origin
    ) {
        String targetClass = this.readTargetClass(object);
        String methodName = object.requiredString("methodName");
        String methodDescriptor = object.requiredString("methodDescriptor");
        this.contracts.validateMethodReference(methodName, methodDescriptor, "target");

        String expectedType = object.requiredString("expectedType");
        this.contracts.validateInternalClassName(expectedType);
        String constructorDescriptor = object.requiredString("expectedConstructorDescriptor");
        this.contracts.validateMethodReference("<init>", constructorDescriptor, "expected constructor");
        if (!constructorDescriptor.endsWith(")V")) {
            throw new PatcherException(
                "bytecodeReplaceExactInstantiation constructor must return void: " + constructorDescriptor
            );
        }

        long expectedNewOffset = object.requiredLong("expectedNewOffset");
        long expectedConstructorOffset = object.requiredLong("expectedConstructorOffset");
        if (expectedNewOffset < 0L || expectedNewOffset > Integer.MAX_VALUE) {
            throw new PatcherException(
                "bytecodeReplaceExactInstantiation NEW offset is invalid: " + expectedNewOffset
            );
        }
        if (expectedConstructorOffset <= expectedNewOffset || expectedConstructorOffset > Integer.MAX_VALUE) {
            throw new PatcherException(
                "bytecodeReplaceExactInstantiation constructor offset is invalid: " + expectedConstructorOffset
            );
        }

        String replacementType = object.requiredString("replacementType");
        this.contracts.validateInternalClassName(replacementType);
        if (expectedType.equals(replacementType)) {
            throw new PatcherException(
                "bytecodeReplaceExactInstantiation replacement type must differ from expected type"
            );
        }
        boolean allowRepeatedTarget = object.optionalBoolean("allowRepeatedTarget", false);

        return new PatchStep.BytecodeReplaceExactInstantiation(
            id,
            targetClass,
            methodName,
            methodDescriptor,
            expectedType,
            (int) expectedNewOffset,
            constructorDescriptor,
            (int) expectedConstructorOffset,
            replacementType,
            allowRepeatedTarget,
            description,
            this.readOptionalContainerJar(object),
            origin
        );
    }

    private PatchStep readBytecodeReplaceExactFieldAccessStep(
        final JSONValue.JSONObject object,
        final String id,
        final String description,
        final String origin
    ) {
        String targetClass = this.readTargetClass(object);
        String methodName = object.requiredString("methodName");
        String methodDescriptor = object.requiredString("methodDescriptor");
        this.contracts.validateMethodReference(methodName, methodDescriptor, "target");

        int expectedFieldOpcode = this.contracts.parseFieldAccessOpcode(object.requiredString("expectedFieldOpcode"));
        String expectedFieldOwner = object.requiredString("expectedFieldOwner");
        this.contracts.validateInternalClassName(expectedFieldOwner);
        String expectedFieldName = object.requiredString("expectedFieldName");
        if (expectedFieldName.isBlank()) {
            throw new PatcherException(
                "bytecodeReplaceExactFieldAccess expected field name must not be blank"
            );
        }
        String expectedFieldDescriptor = object.requiredString("expectedFieldDescriptor");
        this.contracts.validateFieldDescriptor(expectedFieldDescriptor, "expected field");
        long expectedFieldOffset = object.requiredLong("expectedFieldOffset");
        if (expectedFieldOffset < 0L || expectedFieldOffset > Integer.MAX_VALUE) {
            throw new PatcherException(
                "bytecodeReplaceExactFieldAccess expected field offset is invalid: " + expectedFieldOffset
            );
        }

        String replacementStaticOwner = object.requiredString("replacementStaticOwner");
        this.contracts.validateInternalClassName(replacementStaticOwner);
        String replacementStaticName = object.requiredString("replacementStaticName");
        String replacementStaticDescriptor = object.requiredString("replacementStaticDescriptor");
        this.contracts.validateMethodReference(
            replacementStaticName, replacementStaticDescriptor, "replacement static"
        );
        Optional<String> requiredContextStringConstant = object.optional("requiredContextStringConstant")
            .map(JSONValue::asString)
            .filter(value -> !value.isBlank());
        long contextBefore = object.optionalLong("contextBefore", 0L);
        long contextAfter = object.optionalLong("contextAfter", 0L);
        if (contextBefore < 0L
            || contextBefore > Integer.MAX_VALUE
            || contextAfter < 0L
            || contextAfter > Integer.MAX_VALUE) {
            throw new PatcherException("bytecodeReplaceExactFieldAccess context window is invalid");
        }
        if (requiredContextStringConstant.isPresent() && contextBefore == 0L && contextAfter == 0L) {
            throw new PatcherException(
                "bytecodeReplaceExactFieldAccess requiredContextStringConstant requires a non-empty context window"
            );
        }

        return new PatchStep.BytecodeReplaceExactFieldAccess(
            id,
            targetClass,
            methodName,
            methodDescriptor,
            expectedFieldOpcode,
            expectedFieldOwner,
            expectedFieldName,
            expectedFieldDescriptor,
            (int) expectedFieldOffset,
            replacementStaticOwner,
            replacementStaticName,
            replacementStaticDescriptor,
            requiredContextStringConstant,
            (int) contextBefore,
            (int) contextAfter,
            description,
            this.readOptionalContainerJar(object),
            origin
        );
    }

    private PatchStep readBytecodeReplaceExactIntConstantStep(
        final JSONValue.JSONObject object,
        final String id,
        final String description,
        final String origin
    ) {
        String targetClass = this.readTargetClass(object);
        String methodName = object.requiredString("methodName");
        String methodDescriptor = object.requiredString("methodDescriptor");
        this.contracts.validateMethodReference(methodName, methodDescriptor, "target");
        if ("*".equals(methodName)) {
            throw new PatcherException("bytecodeReplaceExactIntConstant methodName must be exact");
        }

        int expectedOpcode = this.contracts.parseIntConstantOpcode(object.requiredString("expectedOpcode"));
        long expectedValue = object.requiredLong("expectedValue");
        long replacementValue = object.requiredLong("replacementValue");
        boolean expectedIconst = expectedOpcode >= 0x02 && expectedOpcode <= 0x08;
        boolean expectedBipush = expectedOpcode == 0x10;
        boolean expectedSipush = expectedOpcode == 0x11;
        if (expectedIconst && expectedValue != expectedOpcode - 0x03) {
            throw new PatcherException(
                "bytecodeReplaceExactIntConstant iconst opcode does not match expected value"
            );
        }
        if (expectedBipush && (expectedValue < Byte.MIN_VALUE || expectedValue > Byte.MAX_VALUE)) {
            throw new PatcherException(
                "bytecodeReplaceExactIntConstant bipush expected value must be between -128 and 127"
            );
        }
        if (expectedSipush && (expectedValue < Short.MIN_VALUE || expectedValue > Short.MAX_VALUE)) {
            throw new PatcherException(
                "bytecodeReplaceExactIntConstant sipush expected value must be between -32768 and 32767"
            );
        }
        if (replacementValue < Short.MIN_VALUE || replacementValue > Short.MAX_VALUE) {
            throw new PatcherException(
                "bytecodeReplaceExactIntConstant replacement value must be between -32768 and 32767"
            );
        }
        if (expectedValue == replacementValue) {
            throw new PatcherException(
                "bytecodeReplaceExactIntConstant replacement value must differ from expected value"
            );
        }

        long expectedOffset = object.requiredLong("expectedOffset");
        if (expectedOffset < 0L || expectedOffset > Integer.MAX_VALUE) {
            throw new PatcherException(
                "bytecodeReplaceExactIntConstant expected offset is invalid: " + expectedOffset
            );
        }

        Optional<String> requiredContextStringConstant = object.optional("requiredContextStringConstant")
            .map(JSONValue::asString)
            .filter(value -> !value.isBlank());
        long contextBefore = object.optionalLong("contextBefore", 0L);
        long contextAfter = object.optionalLong("contextAfter", 0L);
        if (contextBefore < 0L
            || contextBefore > Integer.MAX_VALUE
            || contextAfter < 0L
            || contextAfter > Integer.MAX_VALUE) {
            throw new PatcherException("bytecodeReplaceExactIntConstant context window is invalid");
        }
        if (requiredContextStringConstant.isPresent() && contextBefore == 0L && contextAfter == 0L) {
            throw new PatcherException(
                "bytecodeReplaceExactIntConstant requiredContextStringConstant requires a non-empty context window"
            );
        }
        if (requiredContextStringConstant.isEmpty() && (contextBefore != 0L || contextAfter != 0L)) {
            throw new PatcherException(
                "bytecodeReplaceExactIntConstant context window requires requiredContextStringConstant"
            );
        }

        return new PatchStep.BytecodeReplaceExactIntConstant(
            id,
            targetClass,
            methodName,
            methodDescriptor,
            expectedOpcode,
            (int) expectedValue,
            (int) replacementValue,
            (int) expectedOffset,
            requiredContextStringConstant,
            (int) contextBefore,
            (int) contextAfter,
            description,
            this.readOptionalContainerJar(object),
            origin
        );
    }

    private PatchStep readBytecodeReplaceExactPlayerChunkSelectionStep(
        final JSONValue.JSONObject object,
        final String id,
        final String description,
        final String origin
    ) {
        String targetClass = this.readTargetClass(object);
        String methodName = object.requiredString("methodName");
        String methodDescriptor = object.requiredString("methodDescriptor");
        this.contracts.validateMethodReference(methodName, methodDescriptor, "target");

        String expectedClassSha256 = this.contracts.normalizeSha256(
            object.requiredString("expectedClassSha256"),
            "Invalid expected PlayerChunkSender class SHA-256"
        );
        String pendingChunksFieldName = exactFieldName(object, "pendingChunksFieldName");
        String pendingChunksFieldDescriptor = exactFieldDescriptor(object, "pendingChunksFieldDescriptor");
        String memoryConnectionFieldName = exactFieldName(object, "memoryConnectionFieldName");
        String memoryConnectionFieldDescriptor = exactFieldDescriptor(object, "memoryConnectionFieldDescriptor");
        String batchQuotaFieldName = exactFieldName(object, "batchQuotaFieldName");
        String batchQuotaFieldDescriptor = exactFieldDescriptor(object, "batchQuotaFieldDescriptor");
        String replacementStaticOwner = object.requiredString("replacementStaticOwner");
        this.contracts.validateInternalClassName(replacementStaticOwner);
        String replacementStaticName = object.requiredString("replacementStaticName");
        String replacementStaticDescriptor = object.requiredString("replacementStaticDescriptor");
        this.contracts.validateMethodReference(
            replacementStaticName, replacementStaticDescriptor, "replacement static"
        );
        String expectedReplacementDescriptor = "(" + pendingChunksFieldDescriptor
            + memoryConnectionFieldDescriptor + batchQuotaFieldDescriptor
            + methodDescriptor.substring(1);
        if (!expectedReplacementDescriptor.equals(replacementStaticDescriptor)) {
            throw new PatcherException(
                "bytecodeReplaceExactPlayerChunkSelection replacement descriptor must prepend the declared exact fields: "
                    + expectedReplacementDescriptor
            );
        }

        return new PatchStep.BytecodeReplaceExactPlayerChunkSelection(
            id,
            targetClass,
            methodName,
            methodDescriptor,
            expectedClassSha256,
            pendingChunksFieldName,
            pendingChunksFieldDescriptor,
            memoryConnectionFieldName,
            memoryConnectionFieldDescriptor,
            batchQuotaFieldName,
            batchQuotaFieldDescriptor,
            replacementStaticOwner,
            replacementStaticName,
            replacementStaticDescriptor,
            description,
            this.readOptionalContainerJar(object),
            origin
        );
    }

    private String exactFieldName(final JSONValue.JSONObject object, final String field) {
        String name = object.requiredString(field);
        if (name.isBlank() || name.indexOf('/') >= 0 || name.indexOf('.') >= 0 || name.indexOf(';') >= 0) {
            throw new PatcherException("Invalid exact field name for " + field + ": " + name);
        }
        return name;
    }

    private String exactFieldDescriptor(final JSONValue.JSONObject object, final String field) {
        String descriptor = object.requiredString(field);
        this.contracts.validateFieldDescriptor(descriptor, field);
        return descriptor;
    }

    private PatchStep readReplaceExactStringConstantStep(
        final JSONValue.JSONObject object,
        final String id,
        final String description,
        final String origin
    ) {
        String targetClass = this.readTargetClass(object);
        String methodName = object.requiredString("methodName");
        String methodDescriptor = object.requiredString("methodDescriptor");
        this.contracts.validateMethodReference(methodName, methodDescriptor, "target");

        String expectedValue = object.requiredString("expectedValue");
        String replacementValue = object.requiredString("replacementValue");
        if (expectedValue.isEmpty() || replacementValue.isEmpty()) {
            throw new PatcherException("replaceExactStringConstant values must not be empty");
        }

        return new PatchStep.ReplaceExactStringConstant(
            id,
            targetClass,
            methodName,
            methodDescriptor,
            expectedValue,
            replacementValue,
            description,
            this.readOptionalContainerJar(object),
            origin
        );
    }

    private PatchStep readReplaceExactStringConcatRecipeStep(
        final JSONValue.JSONObject object,
        final String id,
        final String description,
        final String origin
    ) {
        String targetClass = this.readTargetClass(object);
        String methodName = object.requiredString("methodName");
        String methodDescriptor = object.requiredString("methodDescriptor");
        this.contracts.validateMethodReference(methodName, methodDescriptor, "target");

        String expectedValue = object.requiredString("expectedValue");
        String replacementValue = object.requiredString("replacementValue");
        if (expectedValue.isEmpty() || replacementValue.isEmpty()) {
            throw new PatcherException("replaceExactStringConcatRecipe values must not be empty");
        }

        return new PatchStep.ReplaceExactStringConcatRecipe(
            id,
            targetClass,
            methodName,
            methodDescriptor,
            expectedValue,
            replacementValue,
            description,
            this.readOptionalContainerJar(object),
            origin
        );
    }

    private PatchStep readReplaceExactEnumBooleanConstructorArgumentStep(
        final JSONValue.JSONObject object,
        final String id,
        final String description,
        final String origin
    ) {
        String targetClass = this.readTargetClass(object);
        String enumConstantName = object.requiredString("enumConstantName");
        if (enumConstantName.isBlank()) {
            throw new PatcherException(
                "replaceExactEnumBooleanConstructorArgument enumConstantName must not be blank"
            );
        }

        String constructorDescriptor = object.requiredString("constructorDescriptor");
        if (constructorDescriptor.isBlank() || !constructorDescriptor.startsWith("(")) {
            throw new PatcherException(
                "replaceExactEnumBooleanConstructorArgument constructor descriptor is invalid: "
                    + constructorDescriptor
            );
        }

        boolean expectedValue = object.required("expectedValue").asBoolean();
        boolean replacementValue = object.required("replacementValue").asBoolean();
        return new PatchStep.ReplaceExactEnumBooleanConstructorArgument(
            id,
            targetClass,
            enumConstantName,
            constructorDescriptor,
            expectedValue,
            replacementValue,
            description,
            this.readOptionalContainerJar(object),
            origin
        );
    }

    private String readTargetClass(final JSONValue.JSONObject object) {
        String targetClass = object.requiredString("targetClass");
        this.contracts.validateJarEntryTarget(targetClass);
        this.contracts.validateClassTarget(targetClass);
        return targetClass;
    }

    private Optional<String> readOptionalContainerJar(final JSONValue.JSONObject object) {
        return object.optional("containerJar")
            .map(JSONValue::asString)
            .map(value -> value.replace('\\', '/'))
            .map(value -> {
                this.contracts.validateJarEntryTarget(value);
                if (!value.endsWith(".jar")) {
                    throw new PatcherException("containerJar must target a nested jar entry: " + value);
                }
                return value;
            });
    }
}
