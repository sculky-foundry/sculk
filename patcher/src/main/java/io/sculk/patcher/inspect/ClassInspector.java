package io.sculk.patcher.inspect;

import io.sculk.patcher.PatcherException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.Instruction;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public final class ClassInspector {
    private final ClassFile classFile = ClassFile.of();

    public ClassInfo inspect(final String jarEntry, final byte[] classBytes) {
        return this.inspect(jarEntry, classBytes, Optional.empty(), false);
    }

    public ClassInfo inspect(
        final String jarEntry,
        final byte[] classBytes,
        final Optional<String> methodFilter,
        final boolean includeBytecode
    ) {
        if (classBytes == null) {
            throw new PatcherException("Class bytes are required for " + jarEntry);
        }

        final ClassModel model;
        try {
            model = this.classFile.parse(classBytes);
        } catch (IllegalArgumentException | IndexOutOfBoundsException exception) {
            throw new PatcherException("Malformed class file for " + jarEntry + ": " + exception.getMessage(), exception);
        }

        List<MethodInfo> methods = model.methods().stream()
            .filter(method -> matchesMethod(method, methodFilter))
            .map(method -> new MethodInfo(
                method.methodName().stringValue(),
                method.methodType().stringValue(),
                method.flags().flagsMask(),
                includeBytecode ? instructions(method) : List.of()
            ))
            .toList();
        return new ClassInfo(jarEntry, model.thisClass().asInternalName(), sha256(classBytes), methods);
    }

    private static boolean matchesMethod(final MethodModel method, final Optional<String> filter) {
        if (filter.isEmpty()) {
            return true;
        }
        String name = method.methodName().stringValue();
        String qualified = name + method.methodType().stringValue();
        String expected = filter.orElseThrow();
        return expected.equals(name) || expected.equals(qualified);
    }

    private static List<InstructionInfo> instructions(final MethodModel method) {
        if (method.code().isEmpty()) {
            return List.of();
        }
        List<InstructionInfo> instructions = new ArrayList<>();
        int offset = 0;
        for (CodeElement element : method.code().orElseThrow().elementList()) {
            if (element instanceof Instruction instruction) {
                instructions.add(new InstructionInfo(
                    offset,
                    instruction.opcode().name().toLowerCase(java.util.Locale.ROOT),
                    operand(instruction)
                ));
                offset = Math.addExact(offset, instruction.sizeInBytes());
            }
        }
        return List.copyOf(instructions);
    }

    private static Optional<String> operand(final Instruction instruction) {
        if (instruction instanceof ConstantInstruction constant) {
            Object value = constant.constantValue();
            return Optional.of(value instanceof String ? '"' + value.toString() + '"' : value.toString());
        }
        if (instruction instanceof FieldInstruction field) {
            return Optional.of(field.owner().asInternalName() + "." + field.name().stringValue()
                + ":" + field.type().stringValue());
        }
        if (instruction instanceof InvokeInstruction invoke) {
            return Optional.of(invoke.owner().asInternalName() + "." + invoke.name().stringValue()
                + invoke.type().stringValue());
        }
        if (instruction instanceof NewObjectInstruction object) {
            return Optional.of(object.className().asInternalName());
        }
        return Optional.empty();
    }

    private static String sha256(final byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("JVM does not provide SHA-256", exception);
        }
    }

    public record ClassInfo(String jarEntry, String className, String sha256, List<MethodInfo> methods) {
        public ClassInfo {
            methods = List.copyOf(methods);
        }
    }

    public record MethodInfo(
        String name,
        String descriptor,
        int accessFlags,
        List<InstructionInfo> instructions
    ) {
        public MethodInfo {
            instructions = List.copyOf(instructions);
        }
    }

    public record InstructionInfo(int offset, String opcode, Optional<String> operand) {
    }
}
