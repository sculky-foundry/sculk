package io.sculk.overlay.logicalserver.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

final class SculkLogicalServerDiagnosticsJUnitTest {
    private final List<String> events = new ArrayList<>();

    @AfterEach
    void resetSink() {
        SculkLogicalServerDiagnostics.resetForTesting();
    }

    @Test
    void emitsBatchIdentityReasonAndRuntimeContextOncePerRateLimitWindow() {
        SculkLogicalServerDiagnostics.installTestSink((error, line) -> this.events.add(line));

        for (int attempt = 0; attempt < 2; attempt++) {
            SculkLogicalServerDiagnostics.warningRateLimited(
                "LOGICAL_SERVER_BATCH_FALLBACK",
                "dedicated-logical-server",
                "26.2",
                "server",
                "Server thread",
                "Detached batch did not complete",
                null,
                "batchId",
                Long.toString(91L + attempt),
                "taskCount",
                "4",
                "reason",
                "deadline-exceeded"
            );
        }

        assertEquals(1, this.events.size());
        String event = this.events.getFirst();
        assertTrue(event.contains("[Sculk][WARN][LOGICAL_SERVER_BATCH_FALLBACK]"));
        assertTrue(event.contains("component=dedicated-logical-server"));
        assertTrue(event.contains("version=26.2 target=server session=Server thread"));
        assertTrue(event.contains("batchId=91 taskCount=4 reason=deadline-exceeded"));
    }
}
