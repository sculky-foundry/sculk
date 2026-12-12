package io.sculk.patcher.patch;

import io.sculk.patcher.PatcherException;

public enum PatchStepType {
    COPY_OWNED_FILE("copyOwnedFile"),
    COPY_OWNED_CLASS("copyOwnedClass"),
    STRIP_SIGNATURES("stripSignatures"),
    BYTECODE_HOOK("bytecodeHook"),
    BYTECODE_HOOK_AT_OFFSET("bytecodeHookAtOffset"),
    BYTECODE_HOOK_BEFORE_METHOD_CALL("bytecodeHookBeforeMethodCall"),
    BYTECODE_REPLACE_EXACT_INVOKE("bytecodeReplaceExactInvoke"),
    BYTECODE_REPLACE_EXACT_INSTANTIATION("bytecodeReplaceExactInstantiation"),
    BYTECODE_REPLACE_EXACT_FIELD_ACCESS("bytecodeReplaceExactFieldAccess"),
    BYTECODE_REPLACE_EXACT_INT_CONSTANT("bytecodeReplaceExactIntConstant"),
    BYTECODE_REPLACE_EXACT_PLAYER_CHUNK_SELECTION("bytecodeReplaceExactPlayerChunkSelection"),
    REPLACE_EXACT_STRING_CONSTANT("replaceExactStringConstant"),
    REPLACE_EXACT_STRING_CONCAT_RECIPE("replaceExactStringConcatRecipe"),
    REPLACE_EXACT_ENUM_BOOLEAN_CONSTRUCTOR_ARGUMENT("replaceExactEnumBooleanConstructorArgument");

    private final String id;

    PatchStepType(final String id) {
        this.id = id;
    }

    public static PatchStepType parse(final String value) {
        for (PatchStepType type : values()) {
            if (type.id.equalsIgnoreCase(value)) {
                return type;
            }
        }

        throw new PatcherException("Unsupported patch step type: " + value);
    }

    public String id() {
        return this.id;
    }
}
