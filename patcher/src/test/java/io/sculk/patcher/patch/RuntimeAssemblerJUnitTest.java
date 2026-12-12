package io.sculk.patcher.patch;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeComponent;
import io.sculk.patcher.RuntimeTarget;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

final class RuntimeAssemblerJUnitTest {
    @Test
    void composedClientRequiresOneExactVerifiedOfficialJar() {
        Path officialJar = Path.of("official-client.jar");
        PatchDryRunResult.SidePlan frontend = plan(
            RuntimeComponent.CLIENT_FRONTEND,
            officialJar
        );
        PatchDryRunResult.SidePlan integrated = plan(
            RuntimeComponent.INTEGRATED_LOGICAL_SERVER,
            officialJar
        );
        RuntimeAssembler assembler = new RuntimeAssembler();

        assertDoesNotThrow(() ->
            assembler.validateComposableOfficialJar(List.of(frontend, integrated))
        );

        PatcherException mismatch = assertThrows(
            PatcherException.class,
            () -> assembler.validateComposableOfficialJar(List.of(
                frontend,
                plan(
                    RuntimeComponent.INTEGRATED_LOGICAL_SERVER,
                    Path.of("second-official-client.jar")
                )
            ))
        );
        assertTrue(mismatch.getMessage().contains("same verified official jar"));
    }

    private static PatchDryRunResult.SidePlan plan(
        final RuntimeComponent component,
        final Path officialJar
    ) {
        return new PatchDryRunResult.SidePlan(
            RuntimeTarget.CLIENT,
            component,
            RuntimeTarget.CLIENT.mojangSide(),
            "26.2",
            officialJar,
            "0".repeat(40),
            "1".repeat(64),
            Path.of("patches", component.id(), "26.2"),
            component.id() + "-26.2",
            "2".repeat(64),
            "3".repeat(64),
            128L,
            List.of()
        );
    }
}
