package io.sculk.patcher.bytecode;

import io.sculk.patcher.io.ClassByteSource;
import io.sculk.patcher.PatcherException;
import java.io.InputStream;
import java.lang.VerifyError;
import java.lang.classfile.BootstrapMethodEntry;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeModel;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.Instruction;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.Opcode;
import java.lang.classfile.constantpool.ConstantPoolBuilder;
import java.lang.classfile.constantpool.InvokeDynamicEntry;
import java.lang.classfile.constantpool.LoadableConstantEntry;
import java.lang.classfile.constantpool.StringEntry;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.AccessFlag;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

final class JDKClassFileTransformer {
    private final ClassFile classFile;

    JDKClassFileTransformer() {
        this.classFile = ClassFile.of().withOptions(ClassFile.StackMapsOption.DROP_STACK_MAPS);
    }

    JDKClassFileTransformer(final Map<String, byte[]> classEntries) {
        this(ClassByteSource.fromMap(classEntries));
    }

    JDKClassFileTransformer(final ClassByteSource classSource) {
        Objects.requireNonNull(classSource, "classSource");
        ClassHierarchyResolver scopedResolver = ClassHierarchyResolver.ofResourceParsing(
            classDesc -> classStream(classSource, classDesc.descriptorString())
        ).orElse(ClassHierarchyResolver.defaultResolver());
        this.classFile = ClassFile.of().withOptions(
            ClassFile.StackMapsOption.DROP_STACK_MAPS,
            ClassFile.ClassHierarchyResolverOption.of(scopedResolver)
        );
    }

    byte[] injectAtMethodEntry(
        final byte[] classBytes,
        final ClassFileHookInjector.HookRequest request
    ) {
        ClassModel model = parse(classBytes);
        MethodModel target = exactMethod(model, request.targetMethodName(), request.targetMethodDescriptor());
        requireCode(target);
        AtomicInteger injections = new AtomicInteger();
        CodeTransform transform = (builder, element) -> {
            if (injections.compareAndSet(0, 1)) {
                emitStaticInvocation(
                    builder,
                    request.hookClass(),
                    request.hookMethodName(),
                    request.hookMethodDescriptor()
                );
            }
            builder.with(element);
        };
        byte[] transformed = transformTargetMethod(model, target, transform);
        requireOneTransformation(injections.get(), "method-entry hook injection");
        return verify(transformed, "method-entry hook injection");
    }

    byte[] injectBeforeMethodCall(
        final byte[] classBytes,
        final ClassFileHookInjector.MethodCallHookRequest request
    ) {
        ClassModel model = parse(classBytes);
        MethodModel target = exactMethod(model, request.targetMethodName(), request.targetMethodDescriptor());
        LocatedInstruction located = locateExactInvocation(
            target,
            request.expectedInvokeOpcode(),
            request.expectedInvokeOwner(),
            request.expectedInvokeName(),
            request.expectedInvokeDescriptor(),
            request.expectedInvokeOffset(),
            false
        );
        AtomicInteger injections = new AtomicInteger();
        CodeTransform transform = transformAtInstructionOffset(
            located.offset(),
            injections,
            true,
            builder ->
                emitStaticInvocation(
                    builder,
                    request.hookClass(),
                    request.hookMethodName(),
                    request.hookMethodDescriptor()
                )
        );
        byte[] transformed = transformTargetMethod(model, target, transform);
        requireOneTransformation(injections.get(), "method-call hook injection");
        return verify(transformed, "method-call hook injection");
    }

    byte[] injectAtExactOffset(
        final byte[] classBytes,
        final ClassFileHookInjector.ExactOffsetHookRequest request
    ) {
        ClassModel model = parse(classBytes);
        MethodModel target = exactMethod(model, request.targetMethodName(), request.targetMethodDescriptor());
        LocatedInstruction located = instructionAtOffset(target, request.expectedOffset());
        if (located.instruction().opcode().bytecode() != request.expectedOpcode()) {
            throw new PatcherException(
                "Expected exact hook opcode mismatch at offset " + request.expectedOffset()
                    + ": expected " + opcodeName(request.expectedOpcode())
                    + " but found " + located.instruction().opcode()
            );
        }
        AtomicInteger injections = new AtomicInteger();
        CodeTransform transform = transformAtInstructionOffset(
            located.offset(),
            injections,
            true,
            builder ->
                emitStaticInvocation(
                    builder,
                    request.hookClass(),
                    request.hookMethodName(),
                    request.hookMethodDescriptor()
                )
        );
        byte[] transformed = transformTargetMethod(model, target, transform);
        requireOneTransformation(injections.get(), "exact-offset hook injection");
        return verify(transformed, "exact-offset hook injection");
    }

    byte[] replaceExactInvocation(
        final byte[] classBytes,
        final ClassFileHookInjector.InvocationReplacementRequest request
    ) {
        request.expectedClassSha256().ifPresent(expected -> {
            String actual = sha256(classBytes);
            if (!expected.equalsIgnoreCase(actual)) {
                throw new PatcherException(
                    "Exact invocation target class SHA-256 mismatch: expected " + expected
                        + " but found " + actual
                );
            }
        });
        ClassModel model = parse(classBytes);
        MethodModel target = replacementTargetMethod(
            model,
            request.targetMethodName(),
            request.targetMethodDescriptor(),
            request.requiredMethodStringConstant(),
            "exact invocation replacement"
        );
        LocatedInstruction located = locateExactInvocation(
            target,
            request.expectedInvokeOpcode(),
            request.expectedInvokeOwner(),
            request.expectedInvokeName(),
            request.expectedInvokeDescriptor(),
            request.expectedInvokeOffset(),
            request.allowRepeatedTarget()
        );
        AtomicInteger replacements = new AtomicInteger();
        CodeTransform transform = transformAtInstructionOffset(
            located.offset(),
            replacements,
            false,
            builder ->
                emitStaticInvocation(
                    builder,
                    request.replacementStaticOwner(),
                    request.replacementStaticName(),
                    request.replacementStaticDescriptor()
                )
        );
        byte[] transformed = transformTargetMethod(model, target, transform);
        requireOneTransformation(replacements.get(), "exact invocation replacement");
        return verify(transformed, "exact invocation replacement");
    }

    byte[] replaceExactInstantiation(
        final byte[] classBytes,
        final ClassFileHookInjector.InstantiationReplacementRequest request
    ) {
        ClassModel model = parse(classBytes);
        MethodModel target = exactMethod(
            model,
            request.targetMethodName(),
            request.targetMethodDescriptor()
        );
        List<LocatedInstruction> instructions = locatedInstructions(target);
        LocatedInstruction expectedNew = instructionAtOffset(instructions, request.expectedNewOffset());
        LocatedInstruction expectedConstructor = instructionAtOffset(
            instructions,
            request.expectedConstructorOffset()
        );
        List<LocatedInstruction> newMatches = instructions.stream()
            .filter(located -> matchesNewObject(located, request.expectedType()))
            .toList();
        List<LocatedInstruction> constructorMatches = instructions.stream()
            .filter(located -> matchesInvocation(
                located,
                Opcode.INVOKESPECIAL.bytecode(),
                request.expectedType(),
                "<init>",
                request.expectedConstructorDescriptor()
            ))
            .toList();
        if (!matchesNewObject(expectedNew, request.expectedType())) {
            throw new PatcherException(
                "Expected exact NEW target mismatch at offset " + request.expectedNewOffset()
                    + ": " + request.expectedType() + "; exact matches found at offsets "
                    + locatedOffsets(newMatches)
            );
        }
        if (!matchesInvocation(
            expectedConstructor,
            Opcode.INVOKESPECIAL.bytecode(),
            request.expectedType(),
            "<init>",
            request.expectedConstructorDescriptor()
        )) {
            throw new PatcherException(
                "Expected exact constructor target mismatch at offset "
                    + request.expectedConstructorOffset() + ": " + request.expectedType()
                    + ".<init>" + request.expectedConstructorDescriptor()
                    + "; exact matches found at offsets " + locatedOffsets(constructorMatches)
            );
        }
        requireExactInstantiationPair(
            newMatches,
            constructorMatches,
            expectedNew,
            expectedConstructor
        );
        if (!request.allowRepeatedTarget()) {
            requireUniqueLocatedMatch(newMatches, expectedNew, "exact NEW replacement target");
            requireUniqueLocatedMatch(
                constructorMatches,
                expectedConstructor,
                "exact constructor replacement target"
            );
        }

        ClassDesc replacementType = ClassDesc.ofInternalName(request.replacementType());
        AtomicInteger newReplacements = new AtomicInteger();
        AtomicInteger constructorReplacements = new AtomicInteger();
        CodeTransform transform = CodeTransform.ofStateful(() -> {
            int[] originalOffset = { 0 };
            return (builder, element) -> {
                int offset = originalOffset[0];
                if (element instanceof Instruction instruction) {
                    originalOffset[0] = Math.addExact(offset, instruction.sizeInBytes());
                }
                if (offset == request.expectedNewOffset() && element instanceof Instruction) {
                    builder.new_(replacementType);
                    newReplacements.incrementAndGet();
                } else if (offset == request.expectedConstructorOffset()
                    && element instanceof Instruction) {
                    builder.invokespecial(
                        replacementType,
                        "<init>",
                        MethodTypeDesc.ofDescriptor(request.expectedConstructorDescriptor())
                    );
                    constructorReplacements.incrementAndGet();
                } else {
                    builder.with(element);
                }
            };
        });
        byte[] transformed = transformTargetMethod(model, target, transform);
        requireOneTransformation(newReplacements.get(), "exact NEW replacement");
        requireOneTransformation(constructorReplacements.get(), "exact constructor replacement");
        return verify(transformed, "exact instantiation replacement");
    }

    byte[] replaceExactFieldAccess(
        final byte[] classBytes,
        final ClassFileHookInjector.FieldAccessReplacementRequest request
    ) {
        ClassModel model = parse(classBytes);
        MethodModel target = exactMethod(model, request.targetMethodName(), request.targetMethodDescriptor());
        List<LocatedInstruction> instructions = locatedInstructions(target);
        List<LocatedInstruction> matches = instructions.stream()
            .filter(located -> matchesField(located, instructions, request))
            .toList();
        LocatedInstruction atExpected = instructionAtOffset(instructions, request.expectedFieldOffset());
        if (!matchesField(atExpected, instructions, request)) {
            throw new PatcherException(
                "Expected exact field access replacement target mismatch at offset " + request.expectedFieldOffset()
                    + ": " + request.expectedFieldOwner() + "." + request.expectedFieldName()
                    + ":" + request.expectedFieldDescriptor()
            );
        }
        if (request.requiredContextStringConstant().isPresent()) {
            requireUniqueLocatedMatch(matches, atExpected, "exact contextual field access replacement target");
        }
        AtomicInteger replacements = new AtomicInteger();
        CodeTransform transform = transformAtInstructionOffset(
            atExpected.offset(),
            replacements,
            false,
            builder ->
                emitStaticInvocation(
                    builder,
                    request.replacementStaticOwner(),
                    request.replacementStaticName(),
                    request.replacementStaticDescriptor()
                )
        );
        byte[] transformed = transformTargetMethod(model, target, transform);
        requireOneTransformation(replacements.get(), "exact field access replacement");
        return verify(transformed, "exact field access replacement");
    }

    byte[] replaceExactIntConstant(
        final byte[] classBytes,
        final ClassFileHookInjector.IntConstantReplacementRequest request
    ) {
        validateIntRequest(request);
        ClassModel model = parse(classBytes);
        MethodModel target = exactMethod(model, request.targetMethodName(), request.targetMethodDescriptor());
        List<LocatedInstruction> instructions = locatedInstructions(target);
        List<LocatedInstruction> matches = instructions.stream()
            .filter(located -> matchesIntConstant(located, instructions, request))
            .toList();
        LocatedInstruction atExpected = instructionAtOffset(instructions, request.expectedOffset());
        if (!matchesIntConstant(atExpected, instructions, request)) {
            throw new PatcherException(
                "Expected exact integer constant replacement target mismatch at offset " + request.expectedOffset()
            );
        }
        if (request.requiredContextStringConstant().isPresent()) {
            requireUniqueLocatedMatch(matches, atExpected, "exact contextual integer constant replacement target");
        }
        AtomicInteger replacements = new AtomicInteger();
        CodeTransform transform = transformAtInstructionOffset(
            atExpected.offset(),
            replacements,
            false,
            builder -> builder.loadConstant(request.replacementValue())
        );
        byte[] transformed = transformTargetMethod(model, target, transform);
        requireOneTransformation(replacements.get(), "exact integer constant replacement");
        return verify(transformed, "exact integer constant replacement");
    }

    byte[] replaceExactPlayerChunkSelection(
        final byte[] classBytes,
        final ClassFileHookInjector.PlayerChunkSelectionReplacementRequest request
    ) {
        String actualSha256 = sha256(classBytes);
        if (!actualSha256.equalsIgnoreCase(request.expectedClassSha256())) {
            throw new PatcherException(
                "Exact PlayerChunkSender class SHA-256 mismatch: expected "
                    + request.expectedClassSha256() + " but found " + actualSha256
            );
        }

        ClassModel model = parse(classBytes);
        String expectedOwner = model.thisClass().asInternalName();
        MethodModel target = exactMethod(
            model,
            request.targetMethodName(),
            request.targetMethodDescriptor()
        );
        requireCode(target);
        if (target.flags().has(AccessFlag.STATIC)) {
            throw new PatcherException("Exact player chunk selection target must be an instance method");
        }
        requireExactField(model, request.pendingChunksFieldName(), request.pendingChunksFieldDescriptor());
        requireExactField(model, request.memoryConnectionFieldName(), request.memoryConnectionFieldDescriptor());
        requireExactField(model, request.batchQuotaFieldName(), request.batchQuotaFieldDescriptor());

        String expectedReplacementDescriptor = "(" + request.pendingChunksFieldDescriptor()
            + request.memoryConnectionFieldDescriptor() + request.batchQuotaFieldDescriptor()
            + request.targetMethodDescriptor().substring(1);
        if (!expectedReplacementDescriptor.equals(request.replacementStaticDescriptor())) {
            throw new PatcherException(
                "Exact player chunk selection replacement descriptor mismatch: "
                    + request.replacementStaticDescriptor()
            );
        }

        ClassDesc owner = ClassDesc.ofInternalName(expectedOwner);
        ClassDesc pendingChunks = ClassDesc.ofDescriptor(request.pendingChunksFieldDescriptor());
        AtomicInteger replacements = new AtomicInteger();
        MethodTransform replacement = (builder, element) -> {
            if (element instanceof CodeModel) {
                replacements.incrementAndGet();
                builder.withCode(code -> code
                    .aload(0)
                    .getfield(owner, request.pendingChunksFieldName(), pendingChunks)
                    .aload(0)
                    .getfield(
                        owner,
                        request.memoryConnectionFieldName(),
                        ClassDesc.ofDescriptor(request.memoryConnectionFieldDescriptor())
                    )
                    .aload(0)
                    .getfield(
                        owner,
                        request.batchQuotaFieldName(),
                        ClassDesc.ofDescriptor(request.batchQuotaFieldDescriptor())
                    )
                    .aload(1)
                    .aload(2)
                    .invokestatic(
                        ClassDesc.ofInternalName(request.replacementStaticOwner()),
                        request.replacementStaticName(),
                        MethodTypeDesc.ofDescriptor(request.replacementStaticDescriptor())
                    )
                    .areturn());
            } else {
                builder.with(element);
            }
        };
        byte[] transformed;
        try {
            transformed = this.classFile.transformClass(
                model,
                ClassTransform.transformingMethods(method -> method == target, replacement)
            );
        } catch (IllegalArgumentException | IndexOutOfBoundsException exception) {
            throw new PatcherException(
                "Exact player chunk selection transformation failed: " + exception.getMessage(),
                exception
            );
        }
        requireOneTransformation(replacements.get(), "exact player chunk selection replacement");
        return verify(transformed, "exact player chunk selection replacement");
    }

    void validateStaticNoArgHook(
        final byte[] hookClassBytes,
        final String hookMethodName,
        final String hookMethodDescriptor
    ) {
        if (!"()V".equals(hookMethodDescriptor)) {
            throw new PatcherException("bytecodeHook hook descriptor must be static no-arg void: " + hookMethodDescriptor);
        }
        MethodModel method = exactMethod(parse(hookClassBytes), hookMethodName, hookMethodDescriptor);
        if (!method.flags().has(AccessFlag.STATIC)) {
            throw new PatcherException("Hook method must be static: " + hookMethodName + hookMethodDescriptor);
        }
    }

    byte[] replaceExactEnumBooleanConstructorArgument(
        final byte[] classBytes,
        final String enumConstantName,
        final String constructorDescriptor,
        final boolean expectedValue,
        final boolean replacementValue
    ) {
        ClassModel model = parse(classBytes);
        MethodModel classInitializer = exactMethod(model, "<clinit>", "()V");
        List<LocatedInstruction> instructions = locatedInstructions(classInitializer);
        List<LocatedInstruction> booleanTargets = new ArrayList<>();
        for (int nameIndex = 0; nameIndex < instructions.size(); nameIndex++) {
            if (!isStringLoad(instructions.get(nameIndex).instruction(), enumConstantName)) {
                continue;
            }
            int constructorIndex = findConstructorIndex(instructions, nameIndex + 1, constructorDescriptor);
            LocatedInstruction booleanTarget = findLastBooleanConstant(instructions, nameIndex + 1, constructorIndex);
            int expectedOpcode = expectedValue ? Opcode.ICONST_1.bytecode() : Opcode.ICONST_0.bytecode();
            if (booleanTarget.instruction().opcode().bytecode() != expectedOpcode) {
                throw new PatcherException(
                    "Enum constructor boolean argument did not match expected value for " + enumConstantName
                );
            }
            booleanTargets.add(booleanTarget);
        }
        if (booleanTargets.isEmpty()) {
            throw new PatcherException(
                "Missing enum constructor boolean argument target: " + enumConstantName + constructorDescriptor
            );
        }
        if (booleanTargets.size() > 1) {
            throw new PatcherException(
                "Ambiguous enum constructor boolean argument target: " + enumConstantName + constructorDescriptor
            );
        }

        AtomicInteger replacements = new AtomicInteger();
        CodeTransform transform = transformAtInstructionOffset(
            booleanTargets.getFirst().offset(),
            replacements,
            false,
            builder -> builder.loadConstant(replacementValue ? 1 : 0)
        );
        byte[] transformed = transformTargetMethod(model, classInitializer, transform);
        requireOneTransformation(replacements.get(), "enum boolean constructor argument replacement");
        return verify(transformed, "enum boolean constructor argument replacement");
    }

    byte[] replaceExactStringConstant(
        final byte[] classBytes,
        final String methodName,
        final String methodDescriptor,
        final String expectedValue,
        final String replacementValue
    ) {
        Objects.requireNonNull(expectedValue, "expectedValue");
        Objects.requireNonNull(replacementValue, "replacementValue");
        ClassModel model = parse(classBytes);
        MethodModel target = exactMethod(model, methodName, methodDescriptor);
        int matches = target.code().map(code -> Math.toIntExact(code.elementStream()
            .filter(element -> isStringLoad(element, expectedValue))
            .count())).orElse(0);
        requireOneMatch(
            matches,
            "Target method does not load exact string constant: " + methodName + methodDescriptor + " value=" + expectedValue,
            "Ambiguous exact string constant load in target method: " + methodName + methodDescriptor + " value=" + expectedValue
        );

        AtomicInteger replacements = new AtomicInteger();
        CodeTransform codeTransform = (builder, element) -> {
            if (isStringLoad(element, expectedValue)) {
                builder.ldc(replacementValue);
                replacements.incrementAndGet();
            } else {
                builder.with(element);
            }
        };
        byte[] transformed = transformTargetMethod(model, target, codeTransform);
        if (replacements.get() != 1) {
            throw new PatcherException("Exact string replacement count changed during transformation: " + replacements.get());
        }
        return verify(transformed, "exact string constant replacement");
    }

    byte[] replaceExactStringConcatRecipe(
        final byte[] classBytes,
        final String methodName,
        final String methodDescriptor,
        final String expectedValue,
        final String replacementValue
    ) {
        Objects.requireNonNull(expectedValue, "expectedValue");
        Objects.requireNonNull(replacementValue, "replacementValue");
        ClassModel model = parse(classBytes);
        MethodModel target = exactMethod(model, methodName, methodDescriptor);
        int matches = target.code().map(code -> Math.toIntExact(code.elementStream()
            .mapToLong(element -> matchingConcatArguments(element, expectedValue))
            .sum())).orElse(0);
        requireOneMatch(
            matches,
            "Target method does not use exact string concat recipe: " + methodName + methodDescriptor + " value=" + printable(expectedValue),
            "Ambiguous exact string concat recipe in target method: " + methodName + methodDescriptor + " value=" + printable(expectedValue)
        );

        AtomicInteger replacements = new AtomicInteger();
        CodeTransform codeTransform = (builder, element) -> {
            if (element instanceof InvokeDynamicInstruction instruction
                    && matchingConcatArguments(instruction, expectedValue) == 1L) {
                builder.invokedynamic(replaceBootstrapString(
                    builder.constantPool(),
                    instruction.invokedynamic(),
                    expectedValue,
                    replacementValue
                ));
                replacements.incrementAndGet();
            } else {
                builder.with(element);
            }
        };
        byte[] transformed = transformTargetMethod(model, target, codeTransform);
        if (replacements.get() != 1) {
            throw new PatcherException("Exact string concat replacement count changed during transformation: " + replacements.get());
        }
        return verify(transformed, "exact string concat recipe replacement");
    }

    private ClassModel parse(final byte[] classBytes) {
        if (classBytes == null) {
            throw new PatcherException("Class bytes are required");
        }
        try {
            return this.classFile.parse(classBytes);
        } catch (IllegalArgumentException | IndexOutOfBoundsException exception) {
            throw new PatcherException("Malformed class file: " + exception.getMessage(), exception);
        }
    }

    private static MethodModel exactMethod(
        final ClassModel model,
        final String methodName,
        final String methodDescriptor
    ) {
        Objects.requireNonNull(methodName, "methodName");
        Objects.requireNonNull(methodDescriptor, "methodDescriptor");
        List<MethodModel> matches = model.methods().stream()
            .filter(method -> method.methodName().equalsString(methodName))
            .filter(method -> method.methodType().equalsString(methodDescriptor))
            .toList();
        if (matches.isEmpty()) {
            throw new PatcherException("Missing target method: " + methodName + methodDescriptor);
        }
        if (matches.size() > 1) {
            throw new PatcherException("Ambiguous target method: " + methodName + methodDescriptor);
        }
        return matches.getFirst();
    }

    private static MethodModel replacementTargetMethod(
        final ClassModel model,
        final String methodName,
        final String methodDescriptor,
        final Optional<String> requiredStringConstant,
        final String operation
    ) {
        List<MethodModel> matches = new ArrayList<>();
        for (MethodModel method : model.methods()) {
            boolean descriptorMatches = method.methodType().equalsString(methodDescriptor);
            boolean nameMatches = "*".equals(methodName) || method.methodName().equalsString(methodName);
            if (!descriptorMatches || !nameMatches) {
                continue;
            }
            if (requiredStringConstant.isPresent()) {
                long constants = method.code().map(code -> code.elementStream()
                    .filter(element -> isStringLoad(element, requiredStringConstant.get()))
                    .count()).orElse(0L);
                if (constants == 0L) {
                    continue;
                }
                if (constants > 1L) {
                    throw new PatcherException(
                        "Ambiguous required method string constant for " + operation + ": "
                            + requiredStringConstant.get() + " in "
                            + method.methodName().stringValue() + method.methodType().stringValue()
                    );
                }
            }
            matches.add(method);
        }
        if (matches.isEmpty()) {
            throw new PatcherException(
                "Missing target method for " + operation + ": " + methodName + methodDescriptor
                    + requiredStringConstant.map(value -> " requiring string " + value).orElse("")
            );
        }
        if (matches.size() > 1) {
            throw new PatcherException(
                "Ambiguous target method for " + operation + ": " + methodName + methodDescriptor
                    + requiredStringConstant.map(value -> " requiring string " + value).orElse("")
            );
        }
        return matches.getFirst();
    }

    private static LocatedInstruction locateExactInvocation(
        final MethodModel target,
        final int expectedOpcode,
        final String expectedOwner,
        final String expectedName,
        final String expectedDescriptor,
        final int expectedOffset,
        final boolean allowRepeatedTarget
    ) {
        List<LocatedInstruction> instructions = locatedInstructions(target);
        LocatedInstruction atExpected = instructionAtOffset(instructions, expectedOffset);
        if (!matchesInvocation(atExpected, expectedOpcode, expectedOwner, expectedName, expectedDescriptor)) {
            throw new PatcherException(
                "Expected exact invocation target mismatch at offset " + expectedOffset + ": "
                    + expectedOwner + "." + expectedName + expectedDescriptor
            );
        }
        if (!allowRepeatedTarget) {
            List<LocatedInstruction> matches = instructions.stream()
                .filter(located -> matchesInvocation(
                    located,
                    expectedOpcode,
                    expectedOwner,
                    expectedName,
                    expectedDescriptor
                ))
                .toList();
            requireUniqueLocatedMatch(matches, atExpected, "exact invocation replacement target");
        }
        return atExpected;
    }

    private static boolean matchesInvocation(
        final LocatedInstruction located,
        final int expectedOpcode,
        final String expectedOwner,
        final String expectedName,
        final String expectedDescriptor
    ) {
        return located.instruction().opcode().bytecode() == expectedOpcode
            && located.instruction() instanceof InvokeInstruction instruction
            && instruction.owner().asInternalName().equals(expectedOwner)
            && instruction.name().equalsString(expectedName)
            && instruction.type().equalsString(expectedDescriptor);
    }

    private static boolean matchesNewObject(
        final LocatedInstruction located,
        final String expectedType
    ) {
        return located.instruction().opcode() == Opcode.NEW
            && located.instruction() instanceof NewObjectInstruction instruction
            && instruction.className().asInternalName().equals(expectedType);
    }

    private static boolean matchesField(
        final LocatedInstruction located,
        final List<LocatedInstruction> instructions,
        final ClassFileHookInjector.FieldAccessReplacementRequest request
    ) {
        return located.instruction().opcode().bytecode() == request.expectedFieldOpcode()
            && located.instruction() instanceof FieldInstruction instruction
            && instruction.owner().asInternalName().equals(request.expectedFieldOwner())
            && instruction.name().equalsString(request.expectedFieldName())
            && instruction.type().equalsString(request.expectedFieldDescriptor())
            && hasNearbyStringConstant(
                instructions,
                located.offset(),
                request.requiredContextStringConstant(),
                request.contextBefore(),
                request.contextAfter()
            );
    }

    private static boolean matchesIntConstant(
        final LocatedInstruction located,
        final List<LocatedInstruction> instructions,
        final ClassFileHookInjector.IntConstantReplacementRequest request
    ) {
        return located.instruction().opcode().bytecode() == request.expectedOpcode()
            && located.instruction() instanceof ConstantInstruction instruction
            && instruction.constantValue() instanceof Integer value
            && value.intValue() == request.expectedValue()
            && hasNearbyStringConstant(
                instructions,
                located.offset(),
                request.requiredContextStringConstant(),
                request.contextBefore(),
                request.contextAfter()
            );
    }

    private static boolean hasNearbyStringConstant(
        final List<LocatedInstruction> instructions,
        final int centerOffset,
        final Optional<String> requiredString,
        final int contextBefore,
        final int contextAfter
    ) {
        if (requiredString.isEmpty()) {
            return true;
        }
        int start = Math.max(0, centerOffset - contextBefore);
        int end = centerOffset + contextAfter;
        for (LocatedInstruction located : instructions) {
            if (located.offset() < start) {
                continue;
            }
            if (located.offset() > end) {
                return false;
            }
            if (isStringLoad(located.instruction(), requiredString.get())) {
                return true;
            }
        }
        return false;
    }

    private static void validateIntRequest(
        final ClassFileHookInjector.IntConstantReplacementRequest request
    ) {
        boolean expectedIconst = request.expectedOpcode() >= Opcode.ICONST_M1.bytecode()
            && request.expectedOpcode() <= Opcode.ICONST_5.bytecode();
        boolean expectedBipush = request.expectedOpcode() == Opcode.BIPUSH.bytecode();
        boolean expectedSipush = request.expectedOpcode() == Opcode.SIPUSH.bytecode();
        boolean expectedLdc = request.expectedOpcode() == Opcode.LDC.bytecode();
        if (!expectedIconst && !expectedBipush && !expectedSipush && !expectedLdc) {
            throw new PatcherException(
                "Exact integer constant replacement supports iconst, bipush, sipush, and ldc only"
            );
        }
        if (expectedIconst && request.expectedValue() != request.expectedOpcode() - Opcode.ICONST_0.bytecode()) {
            throw new PatcherException("Exact iconst opcode does not match expected value " + request.expectedValue());
        }
        if (expectedBipush && (request.expectedValue() < Byte.MIN_VALUE || request.expectedValue() > Byte.MAX_VALUE)) {
            throw new PatcherException("Exact bipush expected values must be between -128 and 127");
        }
        if (expectedSipush && (request.expectedValue() < Short.MIN_VALUE || request.expectedValue() > Short.MAX_VALUE)) {
            throw new PatcherException("Exact sipush expected values must be between -32768 and 32767");
        }
        if (request.replacementValue() < Short.MIN_VALUE || request.replacementValue() > Short.MAX_VALUE) {
            throw new PatcherException("Exact integer replacement values must be between -32768 and 32767");
        }
        if (request.contextBefore() < 0 || request.contextAfter() < 0) {
            throw new PatcherException("Exact integer replacement context windows must be non-negative");
        }
    }

    private static int findConstructorIndex(
        final List<LocatedInstruction> instructions,
        final int startIndex,
        final String constructorDescriptor
    ) {
        for (int index = startIndex; index < instructions.size(); index++) {
            Instruction candidate = instructions.get(index).instruction();
            if (candidate.opcode() == Opcode.INVOKESPECIAL
                    && candidate instanceof InvokeInstruction invocation
                    && invocation.name().equalsString("<init>")
                    && invocation.type().equalsString(constructorDescriptor)) {
                return index;
            }
        }
        throw new PatcherException("Missing enum constructor call after constant load");
    }

    private static LocatedInstruction findLastBooleanConstant(
        final List<LocatedInstruction> instructions,
        final int startIndex,
        final int endIndex
    ) {
        LocatedInstruction found = null;
        for (int index = startIndex; index < endIndex; index++) {
            LocatedInstruction candidate = instructions.get(index);
            if (candidate.instruction().opcode() == Opcode.ICONST_0
                    || candidate.instruction().opcode() == Opcode.ICONST_1) {
                found = candidate;
            }
        }
        if (found == null) {
            throw new PatcherException("Missing boolean constant before enum constructor call");
        }
        return found;
    }

    private static List<LocatedInstruction> locatedInstructions(final MethodModel method) {
        List<LocatedInstruction> instructions = new ArrayList<>();
        int offset = 0;
        for (CodeElement element : requireCode(method).elementList()) {
            if (element instanceof Instruction instruction) {
                instructions.add(new LocatedInstruction(offset, instruction));
                offset = Math.addExact(offset, instruction.sizeInBytes());
            }
        }
        return List.copyOf(instructions);
    }

    private static java.lang.classfile.CodeModel requireCode(final MethodModel method) {
        return method.code().orElseThrow(() -> new PatcherException(
            "Target method has no Code attribute: "
                + method.methodName().stringValue() + method.methodType().stringValue()
        ));
    }

    private static LocatedInstruction instructionAtOffset(
        final MethodModel method,
        final int expectedOffset
    ) {
        return instructionAtOffset(locatedInstructions(method), expectedOffset);
    }

    private static LocatedInstruction instructionAtOffset(
        final List<LocatedInstruction> instructions,
        final int expectedOffset
    ) {
        if (expectedOffset < 0) {
            throw new PatcherException("Expected bytecode offset is outside target method: " + expectedOffset);
        }
        for (LocatedInstruction located : instructions) {
            if (located.offset() == expectedOffset) {
                return located;
            }
            if (located.offset() > expectedOffset) {
                break;
            }
        }
        throw new PatcherException("Expected bytecode offset is not an instruction boundary: " + expectedOffset);
    }

    private static void requireUniqueLocatedMatch(
        final List<LocatedInstruction> matches,
        final LocatedInstruction expected,
        final String operation
    ) {
        if (matches.isEmpty()) {
            throw new PatcherException("Target method does not contain " + operation);
        }
        if (matches.size() > 1) {
            throw new PatcherException("Ambiguous " + operation + " in method");
        }
        if (matches.getFirst().offset() != expected.offset()) {
            throw new PatcherException(
                operation + " is not at expected offset " + expected.offset()
                    + "; found at " + matches.getFirst().offset()
            );
        }
    }

    private static void requireExactInstantiationPair(
        final List<LocatedInstruction> newMatches,
        final List<LocatedInstruction> constructorMatches,
        final LocatedInstruction expectedNew,
        final LocatedInstruction expectedConstructor
    ) {
        LocatedInstruction firstConstructorAfterNew = constructorMatches.stream()
            .filter(match -> match.offset() > expectedNew.offset())
            .findFirst()
            .orElseThrow(() -> new PatcherException(
                "Exact instantiation NEW has no following matching constructor"
            ));
        LocatedInstruction lastNewBeforeConstructor = newMatches.reversed().stream()
            .filter(match -> match.offset() < expectedConstructor.offset())
            .findFirst()
            .orElseThrow(() -> new PatcherException(
                "Exact instantiation constructor has no preceding matching NEW"
            ));
        if (firstConstructorAfterNew.offset() != expectedConstructor.offset()
            || lastNewBeforeConstructor.offset() != expectedNew.offset()) {
            throw new PatcherException(
                "Exact instantiation offsets do not identify one adjacent NEW/constructor pair"
            );
        }
    }

    private static List<Integer> locatedOffsets(final List<LocatedInstruction> instructions) {
        return instructions.stream().map(LocatedInstruction::offset).toList();
    }

    private static void emitStaticInvocation(
        final CodeBuilder builder,
        final String owner,
        final String name,
        final String descriptor
    ) {
        builder.invokestatic(
            ClassDesc.ofInternalName(owner),
            name,
            MethodTypeDesc.ofDescriptor(descriptor),
            false
        );
    }

    private static CodeTransform transformAtInstructionOffset(
        final int targetOffset,
        final AtomicInteger transformations,
        final boolean preserveTargetInstruction,
        final Consumer<CodeBuilder> replacement
    ) {
        return CodeTransform.ofStateful(() -> {
            int[] originalOffset = { 0 };
            return (builder, element) -> {
                boolean target = false;
                if (element instanceof Instruction instruction) {
                    target = originalOffset[0] == targetOffset;
                    originalOffset[0] = Math.addExact(originalOffset[0], instruction.sizeInBytes());
                }
                if (target) {
                    replacement.accept(builder);
                    transformations.incrementAndGet();
                    if (preserveTargetInstruction) {
                        builder.with(element);
                    }
                } else {
                    builder.with(element);
                }
            };
        });
    }

    private static void requireOneTransformation(final int count, final String operation) {
        if (count != 1) {
            throw new PatcherException(operation + " count changed during transformation: " + count);
        }
    }

    private static String opcodeName(final int opcode) {
        for (Opcode candidate : Opcode.values()) {
            if (candidate.bytecode() == opcode) {
                return candidate.toString();
            }
        }
        return "0x" + Integer.toHexString(opcode);
    }

    private record LocatedInstruction(int offset, Instruction instruction) {
    }

    private byte[] transformTargetMethod(
        final ClassModel model,
        final MethodModel target,
        final CodeTransform codeTransform
    ) {
        try {
            var stackMap = target.code()
                .flatMap(code -> code.findAttribute(Attributes.stackMapTable()));
            AtomicInteger stackMapsEmitted = new AtomicInteger();
            CodeTransform prependStackMap = (builder, element) -> {
                if (stackMapsEmitted.compareAndSet(0, 1)) {
                    stackMap.ifPresent(builder::with);
                }
                builder.with(element);
            };
            CodeTransform preservingStackMap = prependStackMap.andThen(codeTransform);
            return this.classFile.transformClass(
                model,
                ClassTransform.transformingMethods(
                    method -> method == target,
                    MethodTransform.transformingCode(preservingStackMap)
                )
            );
        } catch (IllegalArgumentException | IndexOutOfBoundsException exception) {
            throw new PatcherException("Class-file transformation failed: " + exception.getMessage(), exception);
        }
    }

    private static boolean isStringLoad(final CodeElement element, final String expectedValue) {
        return element instanceof ConstantInstruction.LoadConstantInstruction instruction
            && instruction.constantEntry() instanceof StringEntry stringEntry
            && stringEntry.equalsString(expectedValue);
    }

    private static long matchingConcatArguments(final CodeElement element, final String expectedValue) {
        if (!(element instanceof InvokeDynamicInstruction instruction)) {
            return 0L;
        }
        return matchingConcatArguments(instruction, expectedValue);
    }

    private static long matchingConcatArguments(
        final InvokeDynamicInstruction instruction,
        final String expectedValue
    ) {
        return instruction.invokedynamic().bootstrap().arguments().stream()
            .filter(argument -> argument instanceof StringEntry stringEntry && stringEntry.equalsString(expectedValue))
            .count();
    }

    private static InvokeDynamicEntry replaceBootstrapString(
        final ConstantPoolBuilder constantPool,
        final InvokeDynamicEntry original,
        final String expectedValue,
        final String replacementValue
    ) {
        List<ConstantDesc> arguments = new ArrayList<>();
        int replacements = 0;
        for (LoadableConstantEntry argument : original.bootstrap().arguments()) {
            if (argument instanceof StringEntry stringEntry && stringEntry.equalsString(expectedValue)) {
                arguments.add(replacementValue);
                replacements++;
            } else {
                arguments.add(argument.constantValue());
            }
        }
        if (replacements != 1) {
            throw new PatcherException("Expected one bootstrap string argument but found " + replacements);
        }
        BootstrapMethodEntry bootstrap = constantPool.bsmEntry(
            original.bootstrap().bootstrapMethod().asSymbol(),
            arguments
        );
        return constantPool.invokeDynamicEntry(
            bootstrap,
            constantPool.nameAndTypeEntry(
                original.name().stringValue(),
                MethodTypeDesc.ofDescriptor(original.type().stringValue())
            )
        );
    }

    private static void requireOneMatch(
        final int matches,
        final String missingMessage,
        final String ambiguousMessage
    ) {
        if (matches == 0) {
            throw new PatcherException(missingMessage);
        }
        if (matches > 1) {
            throw new PatcherException(ambiguousMessage);
        }
    }

    private static void requireExactField(
        final ClassModel model,
        final String name,
        final String descriptor
    ) {
        long matches = model.fields().stream()
            .filter(field -> field.fieldName().equalsString(name)
                && field.fieldType().equalsString(descriptor))
            .count();
        requireOneMatch(
            Math.toIntExact(matches),
            "Missing exact PlayerChunkSender field " + name + ":" + descriptor,
            "Ambiguous exact PlayerChunkSender field " + name + ":" + descriptor
        );
    }

    private static String sha256(final byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new PatcherException("JDK does not provide SHA-256", exception);
        }
    }

    private byte[] verify(final byte[] transformed, final String operation) {
        ClassModel parsed = parse(transformed);
        List<VerifyError> errors = this.classFile.verify(parsed).stream()
            .filter(error -> !isResolutionOnlyError(error))
            .toList();
        if (!errors.isEmpty()) {
            StringBuilder message = new StringBuilder(operation).append(" produced an invalid class");
            int limit = Math.min(3, errors.size());
            for (int index = 0; index < limit; index++) {
                message.append(index == 0 ? ": " : "; ").append(errors.get(index).getMessage());
            }
            throw new PatcherException(message.toString());
        }
        return transformed;
    }

    private static boolean isResolutionOnlyError(final VerifyError error) {
        String message = error.getMessage();
        if (message == null || message.isBlank()) {
            return false;
        }
        for (String part : message.split("; ")) {
            if (!part.startsWith("java.lang.IllegalArgumentException: Could not resolve class ")) {
                return false;
            }
        }
        return true;
    }

    private static InputStream classStream(final ClassByteSource classSource, final String descriptor) {
        if (descriptor.length() < 3 || descriptor.charAt(0) != 'L' || descriptor.charAt(descriptor.length() - 1) != ';') {
            return null;
        }
        return classSource.openClass(descriptor.substring(1, descriptor.length() - 1) + ".class");
    }


    private static String printable(final String value) {
        return value.replace("\u0001", "\\u0001").replace("\u0002", "\\u0002");
    }
}
