package io.sculk.patcher.patch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.json.JSONParser;
import io.sculk.patcher.json.JSONValue;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Tag("unit")
@Timeout(value = 10, unit = TimeUnit.SECONDS)
final class PatchContractVerifierJUnitTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void exactInvocationHashContractSurvivesStepDecoding() {
        String uppercaseHash = "ABCDEF".repeat(10) + "ABCD";
        JSONValue.JSONObject object = JSONParser.parse("""
            {
              "id": "exact-invoke",
              "type": "bytecodeReplaceExactInvoke",
              "targetClass": "example/Target.class",
              "methodName": "selected",
              "methodDescriptor": "()V",
              "expectedClassSha256": "%s",
              "expectedInvokeOpcode": "invokestatic",
              "expectedInvokeOwner": "example/Target",
              "expectedInvokeName": "original",
              "expectedInvokeDescriptor": "()V",
              "expectedInvokeOffset": 0,
              "replacementStaticOwner": "example/Replacement",
              "replacementStaticName": "dispatch",
              "replacementStaticDescriptor": "()V"
            }
            """.formatted(uppercaseHash)).asObject();
        PatchContractVerifier contracts = new PatchContractVerifier();
        PatchStep step = new PatchStepDecoder(
            new WorkspacePathValidator(),
            contracts
        ).decode(
            this.temporaryDirectory, false,
            this.temporaryDirectory,
            this.temporaryDirectory,
            this.temporaryDirectory,
            object,
            "declared"
        );

        PatchStep.BytecodeReplaceExactInvoke exactInvoke = assertInstanceOf(
            PatchStep.BytecodeReplaceExactInvoke.class,
            step
        );
        assertEquals(uppercaseHash.toLowerCase(java.util.Locale.ROOT), exactInvoke.expectedClassSha256().orElseThrow());
        assertEquals(0xB8, exactInvoke.expectedInvokeOpcode());
    }

    @Test
    void optionalOwnedFileCanBeAbsentAtDecodeTime() {
        JSONValue.JSONObject object = JSONParser.parse("""
            {
              "id": "local-font",
              "type": "copyOwnedFile",
              "source": "font/MinecraftFive-Bold.ttf",
              "target": "assets/sculk/font/minecraftfive-bold.ttf",
              "optionalSource": true
            }
            """).asObject();

        PatchStep.CopyOwnedFile copyOwnedFile = assertInstanceOf(
            PatchStep.CopyOwnedFile.class,
            new PatchStepDecoder(
                new WorkspacePathValidator(),
                new PatchContractVerifier()
            ).decode(
                this.temporaryDirectory, false,
                this.temporaryDirectory,
                this.temporaryDirectory,
                this.temporaryDirectory,
                object,
                "declared"
            )
        );

        assertTrue(copyOwnedFile.optionalSource());
        assertEquals(
            this.temporaryDirectory.resolve(Path.of("font", "MinecraftFive-Bold.ttf")),
            copyOwnedFile.source()
        );
    }

    @Test
    void unsafeTargetsAndMalformedHashesFailClosed() {
        PatchContractVerifier contracts = new PatchContractVerifier();
        assertThrows(PatcherException.class, () -> contracts.validateJarEntryTarget("../Target.class"));
        assertThrows(
            PatcherException.class,
            () -> contracts.normalizeSha256("not-a-hash", "invalid hash")
        );
        assertThrows(PatcherException.class, () -> contracts.parseInvokeOpcode("invokeunknown"));

        assertThrows(
            PatcherException.class,
            () -> PatchSetManifestLoader.validateJarEntryTarget("../Target.class")
        );
        assertThrows(
            PatcherException.class,
            () -> PatchSetManifestLoader.validateClassTarget("example/Target.txt")
        );
    }
}
