package io.sculk.overlay.client.render;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

final class SculkChunkSectionFadePolicyJUnitTest {
    @Test
    void preservesConfiguredFadeThroughVanillaDistanceCeiling() {
        assertEquals(0.75D, SculkChunkSectionFadePolicy.effectiveFadeInSeconds(32, 0.75D));
    }

    @Test
    void disablesIndependentSectionFadesAtExtendedDistances() {
        assertEquals(0.0D, SculkChunkSectionFadePolicy.effectiveFadeInSeconds(33, 0.75D));
        assertEquals(0.0D, SculkChunkSectionFadePolicy.effectiveFadeInSeconds(64, 0.75D));
    }

    @Test
    void rejectsInvalidOrDisabledDurations() {
        assertEquals(0.0D, SculkChunkSectionFadePolicy.effectiveFadeInSeconds(16, 0.0D));
        assertEquals(0.0D, SculkChunkSectionFadePolicy.effectiveFadeInSeconds(16, -1.0D));
        assertEquals(0.0D, SculkChunkSectionFadePolicy.effectiveFadeInSeconds(16, Double.NaN));
        assertEquals(0.0D, SculkChunkSectionFadePolicy.effectiveFadeInSeconds(16, Double.POSITIVE_INFINITY));
    }
}
