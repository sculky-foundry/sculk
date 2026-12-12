package io.sculk.overlay.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.sculk.patcher.RuntimeComponent;
import io.sculk.patcher.capability.TargetCapabilityCatalogLoader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import org.junit.jupiter.api.Test;

final class SculkRuntimeBootstrapJUnitTest {
    @Test
    void acceptsExactlyTheDedicatedLogicalServerCapabilities() {
        List<String> expected = new TargetCapabilityCatalogLoader()
            .load(Path.of("manifests", "target-capabilities.json"))
            .componentCapabilities()
            .get(RuntimeComponent.DEDICATED_LOGICAL_SERVER);

        assertEquals(expected, SculkRuntimeBootstrap.capabilities(properties(expected)));

        List<String> incomplete = new ArrayList<>(expected);
        incomplete.remove("logical-server.distance-64-foundation");
        assertThrows(
            IllegalStateException.class,
            () -> SculkRuntimeBootstrap.capabilities(properties(incomplete))
        );
    }

    private static Properties properties(final List<String> capabilities) {
        Properties properties = new Properties();
        properties.setProperty("capabilities", String.join(",", capabilities));
        return properties;
    }
}
