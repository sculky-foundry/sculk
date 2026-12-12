package io.sculk.patcher.bytecode;

import io.sculk.patcher.io.ClassByteSource;
import io.sculk.patcher.PatcherException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Compatibility facade for the exact Sculk class-file transformations.
 *
 * <p>The JDK Class-File API owns parsing, rewriting, branch relocation, stack-map
 * generation, and modified UTF-8 handling. This facade retains the established
 * request records and validates replacement stack shapes before transformation.</p>
 */
public final class ClassFileHookInjector {
    private final JDKClassFileTransformer jdkTransformer;
    private static final int OPCODE_INVOKEVIRTUAL = 0xB6;
    private static final int OPCODE_INVOKESPECIAL = 0xB7;
    private static final int OPCODE_INVOKESTATIC = 0xB8;
    private static final int OPCODE_INVOKEINTERFACE = 0xB9;
    private static final int OPCODE_GETSTATIC = 0xB2;
    private static final int OPCODE_GETFIELD = 0xB4;

    public ClassFileHookInjector() {
        this.jdkTransformer = new JDKClassFileTransformer();
    }

    public ClassFileHookInjector(final Map<String, byte[]> classEntries) {
        this.jdkTransformer = new JDKClassFileTransformer(classEntries);
    }

    public ClassFileHookInjector(final ClassByteSource classSource) {
        this.jdkTransformer = new JDKClassFileTransformer(classSource);
    }

    public byte[] injectAtMethodEntry(final byte[] classBytes, final HookRequest request) {
        return this.jdkTransformer.injectAtMethodEntry(classBytes, request);
    }

    public byte[] injectBeforeMethodCall(final byte[] classBytes, final MethodCallHookRequest request) {
        return this.jdkTransformer.injectBeforeMethodCall(classBytes, request);
    }

    public byte[] injectAtExactOffset(final byte[] classBytes, final ExactOffsetHookRequest request) {
        return this.jdkTransformer.injectAtExactOffset(classBytes, request);
    }

    public byte[] replaceExactInvocation(
        final byte[] classBytes,
        final InvocationReplacementRequest request
    ) {
        validateSameStackShape(request);
        return this.jdkTransformer.replaceExactInvocation(classBytes, request);
    }

    public byte[] replaceExactInstantiation(
        final byte[] classBytes,
        final InstantiationReplacementRequest request
    ) {
        return this.jdkTransformer.replaceExactInstantiation(classBytes, request);
    }

    public byte[] replaceExactFieldAccess(
        final byte[] classBytes,
        final FieldAccessReplacementRequest request
    ) {
        validateSameStackShape(request);
        return this.jdkTransformer.replaceExactFieldAccess(classBytes, request);
    }

    public byte[] replaceExactIntConstant(
        final byte[] classBytes,
        final IntConstantReplacementRequest request
    ) {
        return this.jdkTransformer.replaceExactIntConstant(classBytes, request);
    }

    public byte[] replaceExactPlayerChunkSelection(
        final byte[] classBytes,
        final PlayerChunkSelectionReplacementRequest request
    ) {
        return this.jdkTransformer.replaceExactPlayerChunkSelection(classBytes, request);
    }

    public void validateStaticNoArgHook(
        final byte[] hookClassBytes,
        final String hookMethodName,
        final String hookMethodDescriptor
    ) {
        this.jdkTransformer.validateStaticNoArgHook(
            hookClassBytes,
            hookMethodName,
            hookMethodDescriptor
        );
    }

    public byte[] replaceExactStringConstant(
        final byte[] classBytes,
        final String methodName,
        final String methodDescriptor,
        final String expectedValue,
        final String replacementValue
    ) {
        return this.jdkTransformer.replaceExactStringConstant(
            classBytes,
            methodName,
            methodDescriptor,
            expectedValue,
            replacementValue
        );
    }

    public byte[] replaceExactEnumBooleanConstructorArgument(
        final byte[] classBytes,
        final String enumConstantName,
        final String constructorDescriptor,
        final boolean expectedValue,
        final boolean replacementValue
    ) {
        return this.jdkTransformer.replaceExactEnumBooleanConstructorArgument(
            classBytes,
            enumConstantName,
            constructorDescriptor,
            expectedValue,
            replacementValue
        );
    }

    public byte[] replaceExactStringConcatRecipe(
        final byte[] classBytes,
        final String methodName,
        final String methodDescriptor,
        final String expectedValue,
        final String replacementValue
    ) {
        return this.jdkTransformer.replaceExactStringConcatRecipe(
            classBytes,
            methodName,
            methodDescriptor,
            expectedValue,
            replacementValue
        );
    }

    public record HookRequest(
        String targetMethodName,
        String targetMethodDescriptor,
        String hookClass,
        String hookMethodName,
        String hookMethodDescriptor
    ) {
    }

    public record MethodCallHookRequest(
        String targetMethodName,
        String targetMethodDescriptor,
        int expectedInvokeOpcode,
        String expectedInvokeOwner,
        String expectedInvokeName,
        String expectedInvokeDescriptor,
        int expectedInvokeOffset,
        String hookClass,
        String hookMethodName,
        String hookMethodDescriptor
    ) {
    }

    public record ExactOffsetHookRequest(
        String targetMethodName,
        String targetMethodDescriptor,
        int expectedOpcode,
        int expectedOffset,
        String hookClass,
        String hookMethodName,
        String hookMethodDescriptor
    ) {
    }

    public record InvocationReplacementRequest(
        String targetMethodName,
        String targetMethodDescriptor,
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
        Optional<String> requiredMethodStringConstant
    ) {
        public InvocationReplacementRequest(
            final String targetMethodName,
            final String targetMethodDescriptor,
            final int expectedInvokeOpcode,
            final String expectedInvokeOwner,
            final String expectedInvokeName,
            final String expectedInvokeDescriptor,
            final int expectedInvokeOffset,
            final String replacementStaticOwner,
            final String replacementStaticName,
            final String replacementStaticDescriptor,
            final boolean allowRepeatedTarget,
            final Optional<String> requiredMethodStringConstant
        ) {
            this(
                targetMethodName,
                targetMethodDescriptor,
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
                requiredMethodStringConstant
            );
        }
    }

    public record InstantiationReplacementRequest(
        String targetMethodName,
        String targetMethodDescriptor,
        String expectedType,
        int expectedNewOffset,
        String expectedConstructorDescriptor,
        int expectedConstructorOffset,
        String replacementType,
        boolean allowRepeatedTarget
    ) {
    }

    public record FieldAccessReplacementRequest(
        String targetMethodName,
        String targetMethodDescriptor,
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
        int contextAfter
    ) {
    }

    public record IntConstantReplacementRequest(
        String targetMethodName,
        String targetMethodDescriptor,
        int expectedOpcode,
        int expectedValue,
        int replacementValue,
        int expectedOffset,
        Optional<String> requiredContextStringConstant,
        int contextBefore,
        int contextAfter
    ) {
    }

    public record PlayerChunkSelectionReplacementRequest(
        String targetMethodName,
        String targetMethodDescriptor,
        String expectedClassSha256,
        String pendingChunksFieldName,
        String pendingChunksFieldDescriptor,
        String memoryConnectionFieldName,
        String memoryConnectionFieldDescriptor,
        String batchQuotaFieldName,
        String batchQuotaFieldDescriptor,
        String replacementStaticOwner,
        String replacementStaticName,
        String replacementStaticDescriptor
    ) {
    }

    private static void validateSameStackShape(final InvocationReplacementRequest request) {
        if (!isInvokeOpcode(request.expectedInvokeOpcode())) {
            throw new PatcherException(
                "Exact invocation replacement expected opcode is not an invoke instruction: "
                    + opcodeName(request.expectedInvokeOpcode())
            );
        }

        if ("<init>".equals(request.expectedInvokeName())) {
            throw new PatcherException(
                "Exact invocation replacement does not support constructor invocation replacement"
            );
        }

        validateNormalStaticReplacementName(request.replacementStaticName());

        MethodDescriptorParts original = parseMethodDescriptor(
            request.expectedInvokeDescriptor(),
            "expected invocation"
        );
        MethodDescriptorParts replacement = parseMethodDescriptor(
            request.replacementStaticDescriptor(),
            "replacement static"
        );
        List<String> expectedReplacementParameters = new ArrayList<>();
        if (request.expectedInvokeOpcode() != OPCODE_INVOKESTATIC) {
            expectedReplacementParameters.add("L" + request.expectedInvokeOwner() + ";");
        }
        expectedReplacementParameters.addAll(original.parameters());

        if (!expectedReplacementParameters.equals(replacement.parameters())
            || !methodReturnMayBeStackCompatible(
                original.returnDescriptor(),
                replacement.returnDescriptor()
            )) {
            throw new PatcherException(
                "Replacement static descriptor is not stack-compatible: expected parameters "
                    + expectedReplacementParameters
                    + " and return "
                    + original.returnDescriptor()
                    + " but found parameters "
                    + replacement.parameters()
                    + " and return "
                    + replacement.returnDescriptor()
            );
        }
    }

    private static void validateSameStackShape(final FieldAccessReplacementRequest request) {
        if (request.expectedFieldOpcode() != OPCODE_GETSTATIC
            && request.expectedFieldOpcode() != OPCODE_GETFIELD) {
            throw new PatcherException(
                "Exact field access replacement supports getstatic and getfield only: "
                    + opcodeName(request.expectedFieldOpcode())
            );
        }

        validateNormalStaticReplacementName(request.replacementStaticName());

        MethodDescriptorParts replacement = parseMethodDescriptor(
            request.replacementStaticDescriptor(),
            "replacement static"
        );
        List<String> expectedParameters = request.expectedFieldOpcode() == OPCODE_GETFIELD
            ? List.of("L" + request.expectedFieldOwner() + ";")
            : List.of();
        if (!expectedParameters.equals(replacement.parameters())
            || !fieldReturnMayBeStackCompatible(
                request.expectedFieldDescriptor(),
                replacement.returnDescriptor()
            )) {
            throw new PatcherException(
                "Replacement static descriptor is not stack-compatible: expected parameters "
                    + expectedParameters + " and stack-compatible return "
                    + request.expectedFieldDescriptor()
                    + " but found parameters "
                    + replacement.parameters()
                    + " and return "
                    + replacement.returnDescriptor()
            );
        }
    }

    private static void validateNormalStaticReplacementName(final String methodName) {
        if ("<init>".equals(methodName) || "<clinit>".equals(methodName)) {
            throw new PatcherException(
                "Exact replacement target must be a normal static method: " + methodName
            );
        }
    }

    private static boolean isInvokeOpcode(final int opcode) {
        return opcode == OPCODE_INVOKEVIRTUAL
            || opcode == OPCODE_INVOKESPECIAL
            || opcode == OPCODE_INVOKESTATIC
            || opcode == OPCODE_INVOKEINTERFACE;
    }

    private static boolean methodReturnMayBeStackCompatible(
        final String original,
        final String replacement
    ) {
        return original.equals(replacement)
            || (isIntStackDescriptor(original) && isIntStackDescriptor(replacement));
    }

    private static boolean isIntStackDescriptor(final String descriptor) {
        return "B".equals(descriptor)
            || "C".equals(descriptor)
            || "I".equals(descriptor)
            || "S".equals(descriptor)
            || "Z".equals(descriptor);
    }

    private static boolean fieldReturnMayBeStackCompatible(
        final String fieldDescriptor,
        final String replacementReturnDescriptor
    ) {
        return fieldDescriptor.equals(replacementReturnDescriptor)
            || (isReferenceDescriptor(fieldDescriptor)
                && isReferenceDescriptor(replacementReturnDescriptor));
    }

    private static boolean isReferenceDescriptor(final String descriptor) {
        return descriptor.startsWith("L") || descriptor.startsWith("[");
    }

    private static MethodDescriptorParts parseMethodDescriptor(
        final String descriptor,
        final String role
    ) {
        if (descriptor == null || descriptor.isBlank() || descriptor.charAt(0) != '(') {
            throw new PatcherException("Invalid " + role + " method descriptor: " + descriptor);
        }

        List<String> parameters = new ArrayList<>();
        int position = 1;
        while (position < descriptor.length() && descriptor.charAt(position) != ')') {
            ParsedDescriptorType parsed = parseDescriptorType(
                descriptor,
                position,
                false,
                role
            );
            parameters.add(parsed.descriptor());
            position = parsed.nextPosition();
        }

        if (position >= descriptor.length() || descriptor.charAt(position) != ')') {
            throw new PatcherException("Invalid " + role + " method descriptor: " + descriptor);
        }

        ParsedDescriptorType returnType = parseDescriptorType(
            descriptor,
            position + 1,
            true,
            role
        );
        if (returnType.nextPosition() != descriptor.length()) {
            throw new PatcherException(
                "Invalid trailing data in " + role + " method descriptor: " + descriptor
            );
        }

        return new MethodDescriptorParts(List.copyOf(parameters), returnType.descriptor());
    }

    private static ParsedDescriptorType parseDescriptorType(
        final String descriptor,
        final int start,
        final boolean allowVoid,
        final String role
    ) {
        if (start >= descriptor.length()) {
            throw new PatcherException(
                "Missing type in " + role + " method descriptor: " + descriptor
            );
        }

        int position = start;
        while (position < descriptor.length() && descriptor.charAt(position) == '[') {
            position++;
        }

        if (position >= descriptor.length()) {
            throw new PatcherException(
                "Invalid array type in " + role + " method descriptor: " + descriptor
            );
        }

        char type = descriptor.charAt(position);
        if ("BCDFIJSZ".indexOf(type) >= 0) {
            return new ParsedDescriptorType(
                descriptor.substring(start, position + 1),
                position + 1
            );
        }

        if (type == 'V') {
            if (allowVoid && position == start) {
                return new ParsedDescriptorType("V", position + 1);
            }
            throw new PatcherException(
                "Invalid void type in " + role + " method descriptor: " + descriptor
            );
        }

        if (type == 'L') {
            int end = descriptor.indexOf(';', position);
            if (end < 0 || end == position + 1) {
                throw new PatcherException(
                    "Invalid object type in " + role + " method descriptor: " + descriptor
                );
            }
            return new ParsedDescriptorType(descriptor.substring(start, end + 1), end + 1);
        }

        throw new PatcherException(
            "Invalid type in " + role + " method descriptor: " + descriptor
        );
    }

    private static String opcodeName(final int opcode) {
        return switch (opcode) {
            case OPCODE_GETSTATIC -> "getstatic";
            case OPCODE_GETFIELD -> "getfield";
            case OPCODE_INVOKEVIRTUAL -> "invokevirtual";
            case OPCODE_INVOKESPECIAL -> "invokespecial";
            case OPCODE_INVOKESTATIC -> "invokestatic";
            case OPCODE_INVOKEINTERFACE -> "invokeinterface";
            default -> "opcode 0x" + Integer.toHexString(opcode).toUpperCase();
        };
    }

    private record MethodDescriptorParts(List<String> parameters, String returnDescriptor) {
    }

    private record ParsedDescriptorType(String descriptor, int nextPosition) {
    }
}
