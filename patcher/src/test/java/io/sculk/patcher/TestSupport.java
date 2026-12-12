package io.sculk.patcher;

import java.util.Objects;

final class TestSupport {
    private TestSupport() {
    }

    static void assertEquals(final Object expected, final Object actual, final String message) {
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError(message + " expected=" + expected + " actual=" + actual);
        }
    }

    static void assertTrue(final boolean condition, final String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    static <T extends Throwable> T assertThrows(final Class<T> expectedType, final ThrowingRunnable runnable, final String message) {
        try {
            runnable.run();
        } catch (Throwable actual) {
            if (expectedType.isInstance(actual)) {
                return expectedType.cast(actual);
            }

            throw new AssertionError(message + " expected=" + expectedType.getName() + " actual=" + actual.getClass().getName(), actual);
        }

        throw new AssertionError(message + " expected exception " + expectedType.getName());
    }

    @FunctionalInterface
    interface ThrowingRunnable {
        void run() throws Exception;
    }
}
