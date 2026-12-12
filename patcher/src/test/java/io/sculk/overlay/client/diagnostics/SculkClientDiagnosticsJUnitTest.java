package io.sculk.overlay.client.diagnostics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

final class SculkClientDiagnosticsJUnitTest {
    private final List<Event> events = new ArrayList<>();

    @AfterEach
    void resetSink() {
        SculkClientDiagnostics.resetForTesting();
    }

    @Test
    void emitsStableStructuredFieldsWithoutStackTrace() {
        SculkClientDiagnostics.installTestSink((error, line) -> this.events.add(new Event(error, line)));
        IllegalStateException failure = new IllegalStateException("broken\nrender");

        SculkClientDiagnostics.errorRateLimited(
            "CLIENT_RENDER_FAILED",
            "world-render",
            "26.3",
            "client",
            "frame-42",
            "Render failed",
            failure,
            "target",
            "main\ncolor"
        );

        assertEquals(1, this.events.size());
        Event event = this.events.getFirst();
        assertTrue(event.errorStream());
        assertTrue(event.line().contains("[Sculk][ERROR][CLIENT_RENDER_FAILED]"));
        assertTrue(event.line().contains("component=world-render version=26.3 target=client session=frame-42"));
        assertTrue(event.line().contains("target=main color"));
        assertTrue(event.line().contains("failureType=java.lang.IllegalStateException"));
        assertTrue(event.line().contains("failureMessage=\"broken render\""));
        assertFalse(event.line().contains("\n"));
        assertFalse(event.line().contains("\tat "));
    }

    @Test
    void suppressesRepeatedFailuresForTheSameEventAndSession() {
        SculkClientDiagnostics.installTestSink((error, line) -> this.events.add(new Event(error, line)));

        for (int attempt = 0; attempt < 3; attempt++) {
            SculkClientDiagnostics.warningRateLimited(
                "CLIENT_RETRY",
                "pipeline",
                "26.3",
                "client",
                "session-7",
                "Repeated failure",
                null,
                "attempt",
                Integer.toString(attempt)
            );
        }

        assertEquals(1, this.events.size());
    }

    @Test
    void preservesTheExactPositiveGpuProofAnnouncementAndEmitsItOnce() {
        SculkClientDiagnostics.installTestSink((error, line) -> this.events.add(new Event(error, line)));
        String announcement =
            "[Sculk] Distant terrain edge antialiasing is active after a passed GPU draw/copy readback.";

        SculkClientDiagnostics.exactInfoOnce("DISTANT_EDGE_GPU_PROOF_PASSED", announcement);
        SculkClientDiagnostics.exactInfoOnce("DISTANT_EDGE_GPU_PROOF_PASSED", announcement);

        assertEquals(List.of(new Event(false, announcement)), this.events);
    }

    private record Event(boolean errorStream, String line) {
    }
}
