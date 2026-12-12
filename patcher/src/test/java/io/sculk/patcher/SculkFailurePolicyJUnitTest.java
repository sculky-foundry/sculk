package io.sculk.patcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Tag("unit")
@Timeout(value = 10, unit = TimeUnit.SECONDS)
final class SculkFailurePolicyJUnitTest {
    @Test
    void fatalErrorsArePropagatedByIdentity() {
        OutOfMemoryError outOfMemory = new OutOfMemoryError("synthetic OOM");
        LinkageError linkage = new LinkageError("synthetic linkage failure");

        assertSame(
            outOfMemory,
            assertThrows(
                OutOfMemoryError.class,
                () -> SculkFailurePolicy.propagate(outOfMemory, "checked")
            )
        );
        assertSame(
            linkage,
            assertThrows(
                LinkageError.class,
                () -> SculkFailurePolicy.propagate(linkage, "checked")
            )
        );
    }

    @Test
    void runtimeFailuresRemainUnwrappedAndCheckedFailuresUseTheDomainException() {
        IllegalStateException runtime = new IllegalStateException("runtime");
        IOException checked = new IOException("checked");

        assertSame(runtime, SculkFailurePolicy.propagate(runtime, "domain"));
        RuntimeException wrapped = SculkFailurePolicy.propagate(checked, "domain");
        assertTrue(wrapped instanceof PatcherException);
        assertEquals("domain", wrapped.getMessage());
        assertSame(checked, wrapped.getCause());
    }

    @Test
    void cleanupFailureIsSuppressedWithoutReplacingThePrimaryFailure() {
        IOException primary = new IOException("primary");
        IOException cleanup = new IOException("cleanup");

        assertSame(primary, SculkFailurePolicy.attach(primary, cleanup));
        assertEquals(1, primary.getSuppressed().length);
        assertSame(cleanup, primary.getSuppressed()[0]);
        assertSame(cleanup, SculkFailurePolicy.attach(null, cleanup));
    }

    @Test
    void interruptedFailureRestoresTheCallerStatus() {
        assertFalse(Thread.currentThread().isInterrupted());
        try {
            SculkFailurePolicy.restoreInterrupt(new InterruptedException("interrupted"));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }
}
