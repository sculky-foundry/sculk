package io.sculk.patcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.inspect.ClassInspector;
import java.io.IOException;
import java.io.InputStream;
import java.util.Optional;
import org.junit.jupiter.api.Test;

final class ClassInspectorJUnitTest {
    @Test
    void bytecodeInspectionCanBeScopedToOneNamedMethod() throws Exception {
        ClassInspector.ClassInfo inspected = new ClassInspector().inspect(
            "io/sculk/patcher/ClassInspectorJUnitTest$Fixture.class",
            fixtureBytes(),
            Optional.of("target"),
            true
        );

        assertEquals(1, inspected.methods().size());
        ClassInspector.MethodInfo method = inspected.methods().getFirst();
        assertEquals("target", method.name());
        assertTrue(method.instructions().stream().anyMatch(instruction ->
            instruction.operand().filter("\"options.renderDistance\""::equals).isPresent()
        ));
        assertTrue(method.instructions().stream().anyMatch(instruction ->
            instruction.operand().filter("48"::equals).isPresent()
        ));
    }

    @Test
    void ordinaryInspectionDoesNotMaterializeMethodBytecode() throws Exception {
        ClassInspector.ClassInfo inspected = new ClassInspector().inspect(
            "io/sculk/patcher/ClassInspectorJUnitTest$Fixture.class",
            fixtureBytes()
        );

        assertTrue(inspected.methods().stream().allMatch(method -> method.instructions().isEmpty()));
    }

    private static byte[] fixtureBytes() throws IOException {
        String resource = "/io/sculk/patcher/ClassInspectorJUnitTest$Fixture.class";
        try (InputStream input = ClassInspectorJUnitTest.class.getResourceAsStream(resource)) {
            if (input == null) {
                throw new IOException("Missing test class resource " + resource);
            }
            return input.readAllBytes();
        }
    }

    private static final class Fixture {
        private static int target(final String value) {
            return "options.renderDistance".equals(value) ? 48 : 32;
        }

        private static int ignored() {
            return 64;
        }
    }
}
