package io.sculk.patcher;

import io.sculk.patcher.bytecode.ClassFileHookInjector;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeElement;
import java.lang.classfile.Instruction;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Tag("unit")
@Timeout(value = 30, unit = TimeUnit.SECONDS)
final class JDKClassFileTransformerTest {
    @TempDir
    Path junitRoot;

    static void run(final Path tempRoot) throws Exception {
        modifiedUtf8AndSupplementaryUnicodeRoundTrip(tempRoot.resolve("classfile-mutf8"));
        sharedDescriptorUtf8RemainsUntouched(tempRoot.resolve("classfile-shared-descriptor"));
        sharedStringConstantIsRetargetedPerInstruction(tempRoot.resolve("classfile-shared-string"));
        bootstrapArgumentsAreRebuiltWithoutMutatingSharedEntries(tempRoot.resolve("classfile-bootstrap-arguments"));
        branchAndStackMapRelocationRemainValid(tempRoot.resolve("classfile-branch-relocation"));
        exceptionTablesRemainJvmVerifiable(tempRoot.resolve("classfile-exception-table"));
        malformedClassHasControlledDiagnostics(tempRoot.resolve("classfile-malformed"));
        transformedOutputIsDeterministic(tempRoot.resolve("classfile-deterministic"));
        exactIntegerReplacementSupportsSipushAndInstructionGrowth(tempRoot.resolve("classfile-integer-constants"));
    }

    @Test
    void modifiedUTF8AndSupplementaryUnicodeRoundTrip() throws Exception {
        modifiedUtf8AndSupplementaryUnicodeRoundTrip(this.junitRoot.resolve("classfile-mutf8"));
    }

    @Test
    void sharedDescriptorUTF8RemainsUntouched() throws Exception {
        sharedDescriptorUtf8RemainsUntouched(this.junitRoot.resolve("classfile-shared-descriptor"));
    }

    @Test
    void sharedStringConstantIsRetargetedPerInstruction() throws Exception {
        sharedStringConstantIsRetargetedPerInstruction(this.junitRoot.resolve("classfile-shared-string"));
    }

    @Test
    void bootstrapArgumentsAreRebuiltWithoutMutatingSharedEntries() throws Exception {
        bootstrapArgumentsAreRebuiltWithoutMutatingSharedEntries(
            this.junitRoot.resolve("classfile-bootstrap-arguments")
        );
    }

    @Test
    void tickHooksSeparatePausedAndCompletedReturns() throws Exception {
        byte[] original = compile(this.junitRoot.resolve("tick-hooks"), "TickFixture", """
            public final class TickFixture {
                public static String events = "";
                public static void begin() { events += "begin "; }
                public static void pause() { events += "pause "; }
                public static void work() { events += "work "; }
                public static void finish() { events += "finish "; }
                public static void tick(boolean paused) {
                    if (paused) { return; }
                    work();
                }
            }
            """);
        ClassFileHookInjector injector = new ClassFileHookInjector();
        byte[] finish = injector.injectAtExactOffset(original, new ClassFileHookInjector.ExactOffsetHookRequest(
            "tick", "(Z)V", Opcode.RETURN.bytecode(), 8, "TickFixture", "finish", "()V"
        ));
        byte[] pause = injector.injectAtExactOffset(finish, new ClassFileHookInjector.ExactOffsetHookRequest(
            "tick", "(Z)V", Opcode.RETURN.bytecode(), 4, "TickFixture", "pause", "()V"
        ));
        byte[] patched = injector.injectAtMethodEntry(pause, new ClassFileHookInjector.HookRequest(
            "tick", "(Z)V", "TickFixture", "begin", "()V"
        ));
        Class<?> type = define("TickFixture", patched);
        Method tick = type.getMethod("tick", boolean.class);
        tick.invoke(null, true);
        tick.invoke(null, false);
        TestSupport.assertEquals("begin pause begin work finish ", type.getField("events").get(null),
            "each call should reach exactly its own return hook after the entry hook");
    }

    @Test
    void branchAndStackMapRelocationRemainValid() throws Exception {
        branchAndStackMapRelocationRemainValid(this.junitRoot.resolve("classfile-branch-relocation"));
    }

    @Test
    void exceptionTablesRemainJVMVerifiable() throws Exception {
        exceptionTablesRemainJvmVerifiable(this.junitRoot.resolve("classfile-exception-table"));
    }

    @Test
    void malformedClassHasControlledDiagnostics() throws Exception {
        malformedClassHasControlledDiagnostics(this.junitRoot.resolve("classfile-malformed"));
    }

    @Test
    void transformedOutputIsDeterministic() throws Exception {
        transformedOutputIsDeterministic(this.junitRoot.resolve("classfile-deterministic"));
    }

    @Test
    void exactIntegerReplacementSupportsSipushAndInstructionGrowth() throws Exception {
        exactIntegerReplacementSupportsSipushAndInstructionGrowth(
            this.junitRoot.resolve("classfile-integer-constants")
        );
    }

    @Test
    void instanceInvocationCanBridgeToStaticDispatcherWithoutDroppingReceiver() throws Exception {
        Path workspace = this.junitRoot.resolve("classfile-instance-dispatch");
        byte[] original = compile(workspace, "InstanceDispatchFixture", """
            public final class InstanceDispatchFixture {
                private final String prefix;
                public InstanceDispatchFixture(String prefix) { this.prefix = prefix; }
                public String decorate(String value) { return this.prefix + ":" + value; }
                public String selected(String value) { return decorate(value); }
                public static String dispatch(InstanceDispatchFixture receiver, String value) {
                    return receiver.prefix + "=" + value;
                }
            }
            """);
        String targetDescriptor = "(Ljava/lang/String;)Ljava/lang/String;";
        int offset = invocationOffset(
            original,
            "selected",
            targetDescriptor,
            "InstanceDispatchFixture",
            "decorate",
            targetDescriptor
        );
        ClassFileHookInjector injector = new ClassFileHookInjector();
        byte[] transformed = injector.replaceExactInvocation(original, new ClassFileHookInjector.InvocationReplacementRequest(
            "selected",
            targetDescriptor,
            Optional.of(sha256(original)),
            Opcode.INVOKEVIRTUAL.bytecode(),
            "InstanceDispatchFixture",
            "decorate",
            targetDescriptor,
            offset,
            "InstanceDispatchFixture",
            "dispatch",
            "(LInstanceDispatchFixture;Ljava/lang/String;)Ljava/lang/String;",
            false,
            Optional.empty()
        ));

        Class<?> type = define("InstanceDispatchFixture", transformed);
        Object instance = type.getConstructor(String.class).newInstance("receiver");
        TestSupport.assertEquals(
            "receiver=value",
            type.getMethod("selected", String.class).invoke(instance, "value"),
            "static dispatcher should receive the original invocation receiver"
        );
        TestSupport.assertThrows(
            PatcherException.class,
            () -> injector.replaceExactInvocation(
                original,
                new ClassFileHookInjector.InvocationReplacementRequest(
                    "selected", targetDescriptor, Optional.of("0".repeat(64)),
                    Opcode.INVOKEVIRTUAL.bytecode(), "InstanceDispatchFixture", "decorate",
                    targetDescriptor, offset, "InstanceDispatchFixture", "dispatch",
                    "(LInstanceDispatchFixture;Ljava/lang/String;)Ljava/lang/String;",
                    false, Optional.empty()
                )
            ),
            "an unknown exact invocation target class must fail closed before rewriting"
        );
    }

    @Test
    void wildcardInvocationSelectionIsStructuralAndFailsClosed() throws Exception {
        Path workspace = this.junitRoot.resolve("classfile-structural-invoke");
        byte[] original = compile(workspace, "StructuralInvokeFixture", """
            public final class StructuralInvokeFixture {
                private static String decorate(String prefix, String value) { return prefix + ":" + value; }
                private static String replacement(String prefix, String value) { return prefix + "=" + value; }
                public static String selected(String value) { return decorate("options.gamma.max", value); }
                public static String other(String value) { return decorate("other", value); }
            }
            """);
        String descriptor = "(Ljava/lang/String;)Ljava/lang/String;";
        String invocationDescriptor = "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;";
        int offset = invocationOffset(
            original,
            "selected",
            descriptor,
            "StructuralInvokeFixture",
            "decorate",
            invocationDescriptor
        );
        ClassFileHookInjector injector = new ClassFileHookInjector();
        byte[] transformed = injector.replaceExactInvocation(original, new ClassFileHookInjector.InvocationReplacementRequest(
            "*",
            descriptor,
            Optional.empty(),
            Opcode.INVOKESTATIC.bytecode(),
            "StructuralInvokeFixture",
            "decorate",
            invocationDescriptor,
            offset,
            "StructuralInvokeFixture",
            "replacement",
            invocationDescriptor,
            false,
            Optional.of("options.gamma.max")
        ));
        Class<?> type = define("StructuralInvokeFixture", transformed);
        TestSupport.assertEquals(
            "options.gamma.max=value",
            type.getMethod("selected", String.class).invoke(null, "value"),
            "structural method context should select the intended invocation"
        );
        TestSupport.assertEquals(
            "other:value",
            type.getMethod("other", String.class).invoke(null, "value"),
            "structural method context must not alter another matching descriptor"
        );

        TestSupport.assertThrows(
            PatcherException.class,
            () -> injector.replaceExactInvocation(original, new ClassFileHookInjector.InvocationReplacementRequest(
                "*", descriptor, Optional.empty(), Opcode.INVOKESTATIC.bytecode(), "StructuralInvokeFixture", "decorate",
                invocationDescriptor, offset, "StructuralInvokeFixture", "replacement", invocationDescriptor,
                false, Optional.of("missing.context")
            )),
            "missing structural method context must fail closed"
        );

        byte[] ambiguous = compile(workspace.resolve("ambiguous"), "AmbiguousInvokeFixture", """
            public final class AmbiguousInvokeFixture {
                private static String decorate(String prefix, String value) { return prefix + value; }
                private static String replacement(String prefix, String value) { return prefix + value; }
                public static String first(String value) { return decorate("options.gamma.max", value); }
                public static String second(String value) { return decorate("options.gamma.max", value); }
            }
            """);
        int ambiguousOffset = invocationOffset(
            ambiguous,
            "first",
            descriptor,
            "AmbiguousInvokeFixture",
            "decorate",
            invocationDescriptor
        );
        RuntimeException ambiguousInvocation = TestSupport.assertThrows(
            PatcherException.class,
            () -> injector.replaceExactInvocation(ambiguous, new ClassFileHookInjector.InvocationReplacementRequest(
                "*", descriptor, Optional.empty(), Opcode.INVOKESTATIC.bytecode(), "AmbiguousInvokeFixture", "decorate",
                invocationDescriptor, ambiguousOffset, "AmbiguousInvokeFixture", "replacement", invocationDescriptor,
                false, Optional.of("options.gamma.max")
            )),
            "ambiguous structural method context must fail closed"
        );
        TestSupport.assertTrue(
            ambiguousInvocation.getMessage().contains("Ambiguous target method"),
            "structural invocation ambiguity should be diagnosed explicitly"
        );
    }

    @Test
    void contextualFieldSelectionRequiresUniqueNearbyString() throws Exception {
        Path workspace = this.junitRoot.resolve("classfile-contextual-field");
        byte[] original = compile(workspace, "ContextualFieldFixture", """
            public final class ContextualFieldFixture {
                private static String VALUE = "old";
                private static String replacement() { return "new"; }
                private static String marker(String value) { return value; }
                public static String selected() { return marker("options.gamma") + VALUE; }
            }
            """);
        String methodDescriptor = "()Ljava/lang/String;";
        int offset = fieldOffset(
            original,
            "selected",
            methodDescriptor,
            "ContextualFieldFixture",
            "VALUE",
            "Ljava/lang/String;"
        );
        ClassFileHookInjector injector = new ClassFileHookInjector();
        byte[] transformed = injector.replaceExactFieldAccess(original, new ClassFileHookInjector.FieldAccessReplacementRequest(
            "selected",
            methodDescriptor,
            Opcode.GETSTATIC.bytecode(),
            "ContextualFieldFixture",
            "VALUE",
            "Ljava/lang/String;",
            offset,
            "ContextualFieldFixture",
            "replacement",
            "()Ljava/lang/String;",
            Optional.of("options.gamma"),
            24,
            0
        ));
        TestSupport.assertEquals(
            "options.gammanew",
            invokeString("ContextualFieldFixture", transformed, "selected"),
            "nearby string context should select the intended field access"
        );

        TestSupport.assertThrows(
            PatcherException.class,
            () -> injector.replaceExactFieldAccess(original, new ClassFileHookInjector.FieldAccessReplacementRequest(
                "selected", methodDescriptor, Opcode.GETSTATIC.bytecode(), "ContextualFieldFixture", "VALUE",
                "Ljava/lang/String;", offset, "ContextualFieldFixture", "replacement", "()Ljava/lang/String;",
                Optional.of("missing.context"), 24, 0
            )),
            "missing field context must fail closed"
        );

        byte[] ambiguous = compile(workspace.resolve("ambiguous"), "AmbiguousFieldFixture", """
            public final class AmbiguousFieldFixture {
                private static String VALUE = "old";
                private static String replacement() { return "new"; }
                private static String marker(String value) { return value; }
                public static String selected() { return VALUE + VALUE + marker("options.gamma"); }
            }
            """);
        int ambiguousOffset = fieldOffset(
            ambiguous,
            "selected",
            methodDescriptor,
            "AmbiguousFieldFixture",
            "VALUE",
            "Ljava/lang/String;"
        );
        RuntimeException ambiguousField = TestSupport.assertThrows(
            PatcherException.class,
            () -> injector.replaceExactFieldAccess(ambiguous, new ClassFileHookInjector.FieldAccessReplacementRequest(
                "selected", methodDescriptor, Opcode.GETSTATIC.bytecode(), "AmbiguousFieldFixture", "VALUE",
                "Ljava/lang/String;", ambiguousOffset, "AmbiguousFieldFixture", "replacement", "()Ljava/lang/String;",
                Optional.of("options.gamma"), 0, 128
            )),
            "ambiguous field context must fail closed"
        );
        TestSupport.assertTrue(
            ambiguousField.getMessage().contains("Ambiguous exact contextual field access"),
            "contextual field ambiguity should be diagnosed explicitly"
        );
    }

    @Test
    void instanceFieldReplacementPassesReceiverToStaticAdapter() throws Exception {
        Path workspace = this.junitRoot.resolve("classfile-instance-field");
        byte[] original = compile(workspace, "InstanceFieldFixture", """
            public final class InstanceFieldFixture {
                private final double value;
                public InstanceFieldFixture(double value) { this.value = value; }
                private static double replacement(InstanceFieldFixture fixture) {
                    return fixture.value * 2.0D;
                }
                public double selected() { return this.value; }
            }
            """);
        String methodDescriptor = "()D";
        int offset = fieldOffset(
            original,
            "selected",
            methodDescriptor,
            "InstanceFieldFixture",
            "value",
            "D"
        );
        ClassFileHookInjector injector = new ClassFileHookInjector();
        byte[] transformed = injector.replaceExactFieldAccess(
            original,
            new ClassFileHookInjector.FieldAccessReplacementRequest(
                "selected",
                methodDescriptor,
                Opcode.GETFIELD.bytecode(),
                "InstanceFieldFixture",
                "value",
                "D",
                offset,
                "InstanceFieldFixture",
                "replacement",
                "(LInstanceFieldFixture;)D",
                Optional.empty(),
                0,
                0
            )
        );
        Class<?> type = define("InstanceFieldFixture", transformed);
        Object fixture = type.getConstructor(double.class).newInstance(3.5D);
        TestSupport.assertEquals(
            7.0D,
            type.getMethod("selected").invoke(fixture),
            "getfield replacement should consume the original receiver exactly once"
        );
    }

    @Test
    void exactPlayerChunkSelectionReplacementIsHashBoundAndFieldExact() {
        ClassDesc playerChunkSender = ClassDesc.ofInternalName(
            "net/minecraft/server/network/PlayerChunkSender"
        );
        MethodTypeDesc targetDescriptor = MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/server/level/ChunkMap;Lnet/minecraft/world/level/ChunkPos;)Ljava/util/List;"
        );
        byte[] original = ClassFile.of().build(playerChunkSender, builder -> builder
            .withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_SUPER)
            .withField(
                "pendingChunks",
                ClassDesc.ofDescriptor("Lit/unimi/dsi/fastutil/longs/LongSet;"),
                ClassFile.ACC_PRIVATE | ClassFile.ACC_FINAL
            )
            .withField(
                "memoryConnection",
                ClassDesc.ofDescriptor("Z"),
                ClassFile.ACC_PRIVATE | ClassFile.ACC_FINAL
            )
            .withField(
                "batchQuota",
                ClassDesc.ofDescriptor("F"),
                ClassFile.ACC_PRIVATE
            )
            .withMethodBody(
                "collectChunksToSend",
                targetDescriptor,
                ClassFile.ACC_PRIVATE,
                code -> code.aconst_null().areturn()
            ));
        String replacementDescriptor =
            "(Lit/unimi/dsi/fastutil/longs/LongSet;ZFLnet/minecraft/server/level/ChunkMap;"
                + "Lnet/minecraft/world/level/ChunkPos;)Ljava/util/List;";
        ClassFileHookInjector injector = new ClassFileHookInjector();
        byte[] transformed = injector.replaceExactPlayerChunkSelection(
            original,
            new ClassFileHookInjector.PlayerChunkSelectionReplacementRequest(
                "collectChunksToSend",
                targetDescriptor.descriptorString(),
                sha256(original),
                "pendingChunks",
                "Lit/unimi/dsi/fastutil/longs/LongSet;",
                "memoryConnection",
                "Z",
                "batchQuota",
                "F",
                "io/sculk/overlay/logicalserver/runtime/SculkPlayerChunkSendPipeline",
                "collectChunksToSend",
                replacementDescriptor
            )
        );

        MethodModel method = ClassFile.of().parse(transformed).methods().stream()
            .filter(candidate -> candidate.methodName().equalsString("collectChunksToSend"))
            .findFirst()
            .orElseThrow();
        List<Instruction> instructions = method.code().orElseThrow().elementStream()
            .filter(Instruction.class::isInstance)
            .map(Instruction.class::cast)
            .toList();
        TestSupport.assertEquals(
            List.of(
                Opcode.ALOAD_0,
                Opcode.GETFIELD,
                Opcode.ALOAD_0,
                Opcode.GETFIELD,
                Opcode.ALOAD_0,
                Opcode.GETFIELD,
                Opcode.ALOAD_1,
                Opcode.ALOAD_2,
                Opcode.INVOKESTATIC,
                Opcode.ARETURN
            ),
            instructions.stream().map(Instruction::opcode).toList(),
            "exact player chunk selection adapter should load only verified fields and arguments"
        );
        InvokeInstruction replacement = instructions.stream()
            .filter(InvokeInstruction.class::isInstance)
            .map(InvokeInstruction.class::cast)
            .findFirst()
            .orElseThrow();
        TestSupport.assertEquals(
            "io/sculk/overlay/logicalserver/runtime/SculkPlayerChunkSendPipeline",
            replacement.owner().asInternalName(),
            "replacement should target the owned Sculk pipeline"
        );
        TestSupport.assertEquals(
            replacementDescriptor,
            replacement.type().stringValue(),
            "replacement descriptor should preserve the exact adapter stack shape"
        );

        TestSupport.assertThrows(
            PatcherException.class,
            () -> injector.replaceExactPlayerChunkSelection(
                original,
                new ClassFileHookInjector.PlayerChunkSelectionReplacementRequest(
                    "collectChunksToSend",
                    targetDescriptor.descriptorString(),
                    "0".repeat(64),
                    "pendingChunks",
                    "Lit/unimi/dsi/fastutil/longs/LongSet;",
                    "memoryConnection",
                    "Z",
                    "batchQuota",
                    "F",
                    "io/sculk/overlay/logicalserver/runtime/SculkPlayerChunkSendPipeline",
                    "collectChunksToSend",
                    replacementDescriptor
                )
            ),
            "unknown PlayerChunkSender bytecode must fail closed"
        );
    }

    @Test
    void exactInstantiationReplacementRewritesNewAndConstructorTogether() throws Exception {
        Path workspace = this.junitRoot.resolve("classfile-exact-instantiation");
        byte[] original = compile(workspace, "InstantiationFixture", """
            public final class InstantiationFixture {
                public static class Base { }
                public static final class Replacement extends Base { }
                public static Base create() { return new Base(); }
            }
            """);
        String expectedType = "InstantiationFixture$Base";
        String replacementType = "InstantiationFixture$Replacement";
        String methodDescriptor = "()LInstantiationFixture$Base;";
        int newOffset = instructionOffset(
            original,
            "create",
            methodDescriptor,
            instruction -> instruction instanceof NewObjectInstruction newObject
                && newObject.className().asInternalName().equals(expectedType)
        );
        int constructorOffset = invocationOffset(
            original,
            "create",
            methodDescriptor,
            expectedType,
            "<init>",
            "()V"
        );

        ClassFileHookInjector injector = new ClassFileHookInjector();
        byte[] transformed = injector.replaceExactInstantiation(
            original,
            new ClassFileHookInjector.InstantiationReplacementRequest(
                "create",
                methodDescriptor,
                expectedType,
                newOffset,
                "()V",
                constructorOffset,
                replacementType,
                false
            )
        );
        MethodModel method = ClassFile.of().parse(transformed).methods().stream()
            .filter(candidate -> candidate.methodName().equalsString("create"))
            .findFirst()
            .orElseThrow();
        List<Instruction> instructions = method.code().orElseThrow().elementStream()
            .filter(Instruction.class::isInstance)
            .map(Instruction.class::cast)
            .toList();
        NewObjectInstruction replacementNew = instructions.stream()
            .filter(NewObjectInstruction.class::isInstance)
            .map(NewObjectInstruction.class::cast)
            .findFirst()
            .orElseThrow();
        InvokeInstruction replacementConstructor = instructions.stream()
            .filter(InvokeInstruction.class::isInstance)
            .map(InvokeInstruction.class::cast)
            .filter(instruction -> instruction.name().equalsString("<init>"))
            .findFirst()
            .orElseThrow();
        TestSupport.assertEquals(
            replacementType,
            replacementNew.className().asInternalName(),
            "NEW should use the exact replacement type"
        );
        TestSupport.assertEquals(
            replacementType,
            replacementConstructor.owner().asInternalName(),
            "constructor invocation should use the same exact replacement type"
        );

        byte[] ambiguous = compile(workspace.resolve("ambiguous"), "AmbiguousInstantiationFixture", """
            public final class AmbiguousInstantiationFixture {
                public static class Base { }
                public static final class Replacement extends Base { }
                public static Base create(boolean first) {
                    return first ? new Base() : new Base();
                }
            }
            """);
        String ambiguousType = "AmbiguousInstantiationFixture$Base";
        String ambiguousDescriptor = "(Z)LAmbiguousInstantiationFixture$Base;";
        int ambiguousNewOffset = instructionOffset(
            ambiguous,
            "create",
            ambiguousDescriptor,
            instruction -> instruction instanceof NewObjectInstruction newObject
                && newObject.className().asInternalName().equals(ambiguousType)
        );
        int ambiguousConstructorOffset = invocationOffset(
            ambiguous,
            "create",
            ambiguousDescriptor,
            ambiguousType,
            "<init>",
            "()V"
        );
        TestSupport.assertThrows(
            PatcherException.class,
            () -> injector.replaceExactInstantiation(
                ambiguous,
                new ClassFileHookInjector.InstantiationReplacementRequest(
                    "create",
                    ambiguousDescriptor,
                    ambiguousType,
                    ambiguousNewOffset,
                    "()V",
                    ambiguousConstructorOffset,
                    "AmbiguousInstantiationFixture$Replacement",
                    false
                )
            ),
            "multiple matching instantiations must fail closed"
        );

        byte[] oneRepeatedTarget = injector.replaceExactInstantiation(
            ambiguous,
            new ClassFileHookInjector.InstantiationReplacementRequest(
                "create",
                ambiguousDescriptor,
                ambiguousType,
                ambiguousNewOffset,
                "()V",
                ambiguousConstructorOffset,
                "AmbiguousInstantiationFixture$Replacement",
                true
            )
        );
        List<Instruction> repeatedInstructions = ClassFile.of().parse(oneRepeatedTarget).methods().stream()
            .filter(candidate -> candidate.methodName().equalsString("create"))
            .findFirst()
            .orElseThrow()
            .code()
            .orElseThrow()
            .elementStream()
            .filter(Instruction.class::isInstance)
            .map(Instruction.class::cast)
            .toList();
        long baseNewCount = repeatedInstructions.stream()
            .filter(NewObjectInstruction.class::isInstance)
            .map(NewObjectInstruction.class::cast)
            .filter(instruction -> instruction.className().asInternalName().equals(ambiguousType))
            .count();
        long replacementNewCount = repeatedInstructions.stream()
            .filter(NewObjectInstruction.class::isInstance)
            .map(NewObjectInstruction.class::cast)
            .filter(instruction -> instruction.className().asInternalName().equals(
                "AmbiguousInstantiationFixture$Replacement"
            ))
            .count();
        TestSupport.assertEquals(1L, baseNewCount, "one untargeted instantiation must remain unchanged");
        TestSupport.assertEquals(1L, replacementNewCount, "only the exact repeated target should change");
    }

    private static void modifiedUtf8AndSupplementaryUnicodeRoundTrip(final Path workspace) throws Exception {
        String expected = "before" + '\0' + new String(Character.toChars(0x1F600));
        String replacement = "after" + '\0' + new String(Character.toChars(0x1F680));
        String source = "public final class UnicodeFixture {"
            + " public static String value() { return \""
            + javaUnicodeLiteral(expected)
            + "\"; }"
            + "}";
        byte[] original = compile(workspace, "UnicodeFixture", source);
        byte[] transformed = replaceString(original, "value", "()Ljava/lang/String;", expected, replacement);
        TestSupport.assertEquals(replacement, invokeString("UnicodeFixture", transformed, "value"), "modified UTF-8 string should round-trip exactly");
    }

    private static void sharedDescriptorUtf8RemainsUntouched(final Path workspace) throws Exception {
        byte[] original = compile(workspace, "DescriptorFixture", """
            public final class DescriptorFixture {
                public static String value() { return "()V"; }
                public static void marker() { }
            }
            """);
        byte[] transformed = replaceString(original, "value", "()Ljava/lang/String;", "()V", "changed");
        Class<?> type = define("DescriptorFixture", transformed);
        type.getMethod("marker").invoke(null);
        TestSupport.assertEquals("changed", type.getMethod("value").invoke(null), "string replacement should not mutate a shared method descriptor");
    }

    private static void sharedStringConstantIsRetargetedPerInstruction(final Path workspace) throws Exception {
        byte[] original = compile(workspace, "SharedStringFixture", """
            public final class SharedStringFixture {
                public static String target() { return "shared"; }
                public static String untouched() { return "shared"; }
            }
            """);
        byte[] transformed = replaceString(original, "target", "()Ljava/lang/String;", "shared", "target-only");
        Class<?> type = define("SharedStringFixture", transformed);
        TestSupport.assertEquals("target-only", type.getMethod("target").invoke(null), "target instruction should use the new string entry");
        TestSupport.assertEquals("shared", type.getMethod("untouched").invoke(null), "shared CONSTANT_String users must remain unchanged");
    }

    private static void branchAndStackMapRelocationRemainValid(final Path workspace) throws Exception {
        StringBuilder source = new StringBuilder("public final class BranchFixture {");
        source.append("private static final String[] VALUES = new String[] {");
        for (int index = 0; index < 320; index++) {
            if (index > 0) {
                source.append(',');
            }
            source.append('"').append("constant-").append(index).append('"');
        }
        source.append("}; public static String value(boolean flag) {");
        source.append("if (flag) { return \"replace-me\"; } return VALUES[319]; }");
        source.append('}');
        byte[] original = compile(workspace, "BranchFixture", source.toString());
        byte[] transformed = replaceString(original, "value", "(Z)Ljava/lang/String;", "replace-me", "replacement-after-large-pool");
        Class<?> type = define("BranchFixture", transformed);
        Method value = type.getMethod("value", boolean.class);
        TestSupport.assertEquals("replacement-after-large-pool", value.invoke(null, true), "widened string load should preserve the true branch");
        TestSupport.assertEquals("constant-319", value.invoke(null, false), "branch relocation should preserve the false branch");
    }

    private static void bootstrapArgumentsAreRebuiltWithoutMutatingSharedEntries(final Path workspace) throws Exception {
        byte[] original = compile(workspace, "BootstrapFixture", """
            public final class BootstrapFixture {
                public static String target(String value) { return "left[" + value + "]right"; }
                public static String untouched(String value) { return "left[" + value + "]right"; }
            }
            """);
        byte[] transformed = new ClassFileHookInjector().replaceExactStringConcatRecipe(
            original,
            "target",
            "(Ljava/lang/String;)Ljava/lang/String;",
            "left[\u0001]right",
            "changed<\u0001>"
        );
        Class<?> type = define("BootstrapFixture", transformed);
        TestSupport.assertEquals("changed<value>", type.getMethod("target", String.class).invoke(null, "value"),
            "target invokedynamic bootstrap recipe should use the rebuilt constant-pool entry");
        TestSupport.assertEquals("left[value]right", type.getMethod("untouched", String.class).invoke(null, "value"),
            "shared bootstrap string users must remain unchanged");
    }

    private static void exceptionTablesRemainJvmVerifiable(final Path workspace) throws Exception {
        byte[] original = compile(workspace, "ExceptionFixture", """
            public final class ExceptionFixture {
                public static String value(boolean fail) {
                    try {
                        if (fail) {
                            throw new IllegalArgumentException("expected");
                        }
                        return "before";
                    } catch (IllegalArgumentException exception) {
                        return "fallback";
                    }
                }
            }
            """);
        byte[] transformed = replaceString(
            original,
            "value",
            "(Z)Ljava/lang/String;",
            "before",
            "after"
        );
        Class<?> type = define("ExceptionFixture", transformed);
        Method value = type.getMethod("value", boolean.class);
        TestSupport.assertEquals("after", value.invoke(null, false),
            "transformed instruction inside a protected region should remain executable");
        TestSupport.assertEquals("fallback", value.invoke(null, true),
            "exception handler range and target should remain valid after transformation");
    }

    private static void malformedClassHasControlledDiagnostics(final Path workspace) throws Exception {
        byte[] original = compile(workspace, "MalformedFixture", """
            public final class MalformedFixture {
                public static String value() { return "before"; }
            }
            """);
        byte[] malformed = original.clone();
        malformed[10] = (byte) 0x7F;
        RuntimeException failure = TestSupport.assertThrows(
            PatcherException.class,
            () -> replaceString(malformed, "value", "()Ljava/lang/String;", "before", "after"),
            "malformed constant pools should fail with controlled patcher diagnostics"
        );
        TestSupport.assertTrue(failure.getMessage().contains("Malformed class file"), "malformed diagnostic should identify the class structure");
    }

    private static void transformedOutputIsDeterministic(final Path workspace) throws Exception {
        byte[] original = compile(workspace, "DeterministicFixture", """
            public final class DeterministicFixture {
                public static String value() { return "before"; }
            }
            """);
        byte[] first = replaceString(original, "value", "()Ljava/lang/String;", "before", "after");
        byte[] second = replaceString(original, "value", "()Ljava/lang/String;", "before", "after");
        TestSupport.assertTrue(Arrays.equals(first, second), "identical class-file transformations should produce identical bytes");
    }

    private static void exactIntegerReplacementSupportsSipushAndInstructionGrowth(final Path workspace) throws Exception {
        byte[] original = compile(workspace, "IntegerConstantFixture", """
            public final class IntegerConstantFixture {
                public static int repeated(int input) { return input * 255 + 255; }
                public static int small() { return 0; }
                public static int color() { return -12566464; }
            }
            """);
        ClassFileHookInjector injector = new ClassFileHookInjector();
        int sipushOffset = constantOffset(original, "repeated", "(I)I", Opcode.SIPUSH, 255);
        byte[] sipushTransformed = injector.replaceExactIntConstant(
            original,
            new ClassFileHookInjector.IntConstantReplacementRequest(
                "repeated", "(I)I", Opcode.SIPUSH.bytecode(), 255, 223, sipushOffset,
                Optional.empty(), 0, 0
            )
        );
        TestSupport.assertEquals(
            478,
            define("IntegerConstantFixture", sipushTransformed).getMethod("repeated", int.class).invoke(null, 1),
            "an exact offset must disambiguate repeated sipush constants without fuzzy context"
        );

        int iconstOffset = constantOffset(original, "small", "()I", Opcode.ICONST_0, 0);
        byte[] iconstTransformed = injector.replaceExactIntConstant(
            original,
            new ClassFileHookInjector.IntConstantReplacementRequest(
                "small", "()I", Opcode.ICONST_0.bytecode(), 0, 247, iconstOffset,
                Optional.empty(), 0, 0
            )
        );
        TestSupport.assertEquals(
            247,
            define("IntegerConstantFixture", iconstTransformed).getMethod("small").invoke(null),
            "iconst replacements may grow to sipush while the Class-File API relocates the method"
        );

        int ldcOffset = constantOffset(original, "color", "()I", Opcode.LDC, -12566464);
        byte[] ldcTransformed = injector.replaceExactIntConstant(
            original,
            new ClassFileHookInjector.IntConstantReplacementRequest(
                "color", "()I", Opcode.LDC.bytecode(), -12566464, -1, ldcOffset,
                Optional.empty(), 0, 0
            )
        );
        TestSupport.assertEquals(
            -1,
            define("IntegerConstantFixture", ldcTransformed).getMethod("color").invoke(null),
            "ldc integer constants must support exact replacement with a compact constant"
        );
    }

    private static byte[] replaceString(
        final byte[] original,
        final String methodName,
        final String descriptor,
        final String expected,
        final String replacement
    ) {
        return new ClassFileHookInjector().replaceExactStringConstant(
            original,
            methodName,
            descriptor,
            expected,
            replacement
        );
    }

    private static byte[] compile(final Path workspace, final String className, final String source) throws Exception {
        Path sourceRoot = workspace.resolve("src");
        Path classes = workspace.resolve("classes");
        Files.createDirectories(sourceRoot);
        Files.createDirectories(classes);
        Path sourceFile = sourceRoot.resolve(className + ".java");
        Files.writeString(sourceFile, source, StandardCharsets.UTF_8);
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new AssertionError("JDK compiler is required for class-file transformer tests");
        }
        List<String> arguments = new ArrayList<>();
        arguments.add("--release");
        arguments.add("26");
        arguments.add("-encoding");
        arguments.add("UTF-8");
        arguments.add("-d");
        arguments.add(classes.toString());
        arguments.add(sourceFile.toString());
        int result = compiler.run(null, null, null, arguments.toArray(String[]::new));
        if (result != 0) {
            throw new AssertionError("Class-file transformer fixture compilation failed: " + className);
        }
        return Files.readAllBytes(classes.resolve(className + ".class"));
    }

    private static int invocationOffset(
        final byte[] classBytes,
        final String methodName,
        final String methodDescriptor,
        final String owner,
        final String name,
        final String descriptor
    ) {
        return instructionOffset(classBytes, methodName, methodDescriptor, instruction ->
            instruction instanceof InvokeInstruction invoke
                && invoke.owner().asInternalName().equals(owner)
                && invoke.name().equalsString(name)
                && invoke.type().equalsString(descriptor)
        );
    }

    private static int fieldOffset(
        final byte[] classBytes,
        final String methodName,
        final String methodDescriptor,
        final String owner,
        final String name,
        final String descriptor
    ) {
        return instructionOffset(classBytes, methodName, methodDescriptor, instruction ->
            instruction instanceof FieldInstruction field
                && field.owner().asInternalName().equals(owner)
                && field.name().equalsString(name)
                && field.type().equalsString(descriptor)
        );
    }

    private static int constantOffset(
        final byte[] classBytes,
        final String methodName,
        final String methodDescriptor,
        final Opcode opcode,
        final int value
    ) {
        return instructionOffset(classBytes, methodName, methodDescriptor, instruction ->
            instruction.opcode() == opcode
                && instruction instanceof ConstantInstruction constant
                && constant.constantValue() instanceof Integer integer
                && integer.intValue() == value
        );
    }

    private static int instructionOffset(
        final byte[] classBytes,
        final String methodName,
        final String methodDescriptor,
        final java.util.function.Predicate<Instruction> predicate
    ) {
        MethodModel method = ClassFile.of().parse(classBytes).methods().stream()
            .filter(candidate -> candidate.methodName().equalsString(methodName)
                && candidate.methodType().equalsString(methodDescriptor))
            .findFirst()
            .orElseThrow();
        int offset = 0;
        for (CodeElement element : method.code().orElseThrow().elementList()) {
            if (element instanceof Instruction instruction) {
                if (predicate.test(instruction)) {
                    return offset;
                }
                offset = Math.addExact(offset, instruction.sizeInBytes());
            }
        }
        throw new AssertionError("Expected class-file instruction was not found");
    }

    private static String javaUnicodeLiteral(final String value) {
        StringBuilder escaped = new StringBuilder();
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            if (character == 0) {
                escaped.append("\\0");
            } else if (character == '\\' || character == '"') {
                escaped.append('\\').append(character);
            } else if (character >= 0x20 && character <= 0x7E) {
                escaped.append(character);
            } else {
                escaped.append(String.format("\\u%04X", (int) character));
            }
        }
        return escaped.toString();
    }

    private static String sha256(final byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new AssertionError(exception);
        }
    }

    private static String invokeString(
        final String className,
        final byte[] classBytes,
        final String methodName
    ) throws Exception {
        return (String) define(className, classBytes).getMethod(methodName).invoke(null);
    }

    private static Class<?> define(final String name, final byte[] classBytes) {
        return new ClassLoader(null) {
            Class<?> defineClassBytes() {
                return defineClass(name, classBytes, 0, classBytes.length);
            }
        }.defineClassBytes();
    }
}
