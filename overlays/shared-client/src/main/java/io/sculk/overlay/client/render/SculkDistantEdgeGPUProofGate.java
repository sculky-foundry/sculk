package io.sculk.overlay.client.render;

final class SculkDistantEdgeGPUProofGate {
    private static final int EXPECTED_PIXEL_ARGB = 0xFF00FF00;

    private final String status;
    private final boolean readbackCompleted;
    private final int actualPixelArgb;

    private SculkDistantEdgeGPUProofGate(
        final String status,
        final boolean readbackCompleted,
        final int actualPixelArgb
    ) {
        this.status = status;
        this.readbackCompleted = readbackCompleted;
        this.actualPixelArgb = actualPixelArgb;
    }

    static SculkDistantEdgeGPUProofGate pending() {
        return new SculkDistantEdgeGPUProofGate("PENDING", false, 0);
    }

    static SculkDistantEdgeGPUProofGate fromReadback(final int actualPixelArgb) {
        return new SculkDistantEdgeGPUProofGate(
            actualPixelArgb == EXPECTED_PIXEL_ARGB ? "PASSED" : "FAILED",
            true,
            actualPixelArgb
        );
    }

    String status() {
        return this.status;
    }

    boolean readbackCompleted() {
        return this.readbackCompleted;
    }

    int expectedPixelArgb() {
        return EXPECTED_PIXEL_ARGB;
    }

    int actualPixelArgb() {
        return this.actualPixelArgb;
    }

    boolean permitsActive() {
        return this.readbackCompleted
            && this.actualPixelArgb == EXPECTED_PIXEL_ARGB
            && "PASSED".equals(this.status);
    }
}
