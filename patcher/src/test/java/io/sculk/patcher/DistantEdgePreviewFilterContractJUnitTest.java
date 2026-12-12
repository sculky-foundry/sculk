package io.sculk.patcher;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

final class DistantEdgePreviewFilterContractJUnitTest {
    private static final Path SHADER = Path.of(
        "patches", "templates", "render", "shaders", "core", "distant_edge_antialias.fsh"
    );

    @Test
    void representativeUvDepthAndLinearDisocclusionRemainPaired() throws Exception {
        String shader = Files.readString(SHADER);

        assertTrue(shader.contains("inout float representativeDepth")
                && shader.contains("inout vec2 representativeUv")
                && shader.contains("representativeDepth = candidateDepth;")
                && shader.contains("representativeUv = candidateUv;"),
            "Preview reprojection must select depth and UV from the same scene sample");
        assertTrue(shader.contains("float expectedHistoryViewZ = signedViewZ(expectedHistoryDepth);")
                && shader.contains("float historyViewZ = signedViewZ(historyDepth);")
                && shader.contains("abs(historyViewZ - expectedHistoryViewZ)"),
            "Reverse-depth disocclusion must remain a view-space comparison");
    }

    @Test
    void currentPreviewHistoryContractRetainsAFullJitterSequenceWithoutWithdrawnMotionScale() throws Exception {
        String shader = Files.readString(SHADER);
        Matcher weights = Pattern.compile(
            "float\\s+temporalWeight\\s*=\\s*shimmerConfidence\\s*\\*\\s*mix\\(([0-9.]+),\\s*([0-9.]+),"
        ).matcher(shader);
        assertTrue(weights.find(), "Cannot locate the current preview history range");

        double minimumWeight = Double.parseDouble(weights.group(1));
        double maximumWeight = Double.parseDouble(weights.group(2));
        double effectiveSamples = (1.0 + minimumWeight) / (1.0 - minimumWeight);
        assertTrue(minimumWeight == 0.78 && maximumWeight == 0.90,
            "Cleanup must not tune the current preview history range");
        assertTrue(effectiveSamples >= 8.0,
            "The minimum preview history weight must retain the established eight-phase sequence");
        assertTrue(!shader.contains("TEMPORAL_MOVING_HISTORY_SCALE"),
            "The withdrawn large-motion history multiplier must not return");
    }

    @Test
    void regressiveDistanceThresholdExperimentRemainsAbsent() throws Exception {
        String shader = Files.readString(SHADER);

        assertTrue(shader.contains("float edgeThreshold = max(0.018, maximumLuma * 0.055);"),
            "The rolled-back threshold must remain at its last safe fixed contract");
        assertTrue(!shader.contains("sqrt(256.0 / radialDistance)")
                && !shader.contains("distanceThresholdScale"),
            "The client-hang-associated distance threshold experiment must remain absent");
    }
}
