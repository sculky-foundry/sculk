package io.sculk.patcher;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.sculk.patcher.bytecode.ClassFileHookInjector;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.patch.PatchSetManifestLoader;
import java.lang.classfile.ClassFile;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(10)
final class ReleaseStartupPaletteJUnitTest {
    @Test
    void releaseProgressPaletteChangesRedAndGreenAndRetainsBlue() {
        Path workspace = Path.of("").toAbsolutePath().normalize();
        var steps = new PatchSetManifestLoader(new WorkspacePathValidator())
            .resolveContract(workspace, Path.of("patches/client/26.4")).steps().stream()
            .map(step -> step.object())
            .filter(step -> step.requiredString("id").startsWith("client-startup-progress-"))
            .toList();
        assertEquals(2, steps.size());
        String name = "extractProgressBar";
        String descriptor = "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIIIF)V";
        byte[] bytes = ClassFile.of().build(ClassDesc.of("PaletteFixture"), builder -> builder.withMethodBody(
            name, MethodTypeDesc.ofDescriptor(descriptor), ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, code -> {
                for (int offset = 0; offset < 29; offset++) {
                    code.nop();
                }
                code.sipush(255).sipush(255).sipush(255).pop().pop().pop().return_();
            }
        ));
        for (var step : steps) {
            bytes = new ClassFileHookInjector().replaceExactIntConstant(bytes,
                new ClassFileHookInjector.IntConstantReplacementRequest(name, descriptor,
                    Opcode.valueOf(step.requiredString("expectedOpcode").toUpperCase(Locale.ROOT)).bytecode(),
                    Math.toIntExact(step.requiredLong("expectedValue")),
                    Math.toIntExact(step.requiredLong("replacementValue")),
                    Math.toIntExact(step.requiredLong("expectedOffset")), Optional.empty(), 0, 0));
        }
        var method = ClassFile.of().parse(bytes).methods().getFirst();
        var colors = method.code().orElseThrow().elementStream()
            .filter(element -> element instanceof ConstantInstruction)
            .map(element -> ((ConstantInstruction) element).constantValue()).toList();
        assertEquals(List.of(32, 248, 255), colors);
    }
}
