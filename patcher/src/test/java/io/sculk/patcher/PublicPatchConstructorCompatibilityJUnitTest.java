package io.sculk.patcher;

import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.bytecode.ClassFileHookInjector;
import io.sculk.patcher.patch.PatchStep;
import java.util.Optional;
import org.junit.jupiter.api.Test;

final class PublicPatchConstructorCompatibilityJUnitTest {
    @Test
    void exactInvocationRequestsRetainTheirPreHashConstructorSurface() {
        var request = new ClassFileHookInjector.InvocationReplacementRequest(
            "target",
            "()V",
            0xB8,
            "example/Owner",
            "original",
            "()V",
            0,
            "example/Replacement",
            "replacement",
            "()V",
            false,
            Optional.empty()
        );
        var step = new PatchStep.BytecodeReplaceExactInvoke(
            "replace",
            "example/Target.class",
            "target",
            "()V",
            0xB8,
            "example/Owner",
            "original",
            "()V",
            0,
            "example/Replacement",
            "replacement",
            "()V",
            false,
            Optional.empty(),
            "compatibility constructor",
            Optional.empty(),
            "declared"
        );

        assertTrue(request.expectedClassSha256().isEmpty());
        assertTrue(step.expectedClassSha256().isEmpty());
    }
}
