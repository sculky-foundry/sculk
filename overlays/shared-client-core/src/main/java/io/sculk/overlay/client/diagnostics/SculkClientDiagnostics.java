package io.sculk.overlay.client.diagnostics;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;

public final class SculkClientDiagnostics {
    private static final long REPEATED_EVENT_INTERVAL_NANOS = Duration.ofSeconds(10).toNanos();
    private static final ConcurrentHashMap<String, Long> LAST_EMISSION_NANOS = new ConcurrentHashMap<>();
    private static volatile BiConsumer<Boolean, String> testSink;

    private SculkClientDiagnostics() {
    }

    public static void info(
        final String eventCode,
        final String component,
        final String version,
        final String target,
        final String sessionId,
        final String message,
        final String... fields
    ) {
        emit(false, "INFO", eventCode, component, version, target, sessionId, message, null, fields);
    }

    public static void warningRateLimited(
        final String eventCode,
        final String component,
        final String version,
        final String target,
        final String sessionId,
        final String message,
        final Throwable failure,
        final String... fields
    ) {
        if (acquireRateLimit(eventCode + ':' + component + ':' + sessionId)) {
            emit(true, "WARN", eventCode, component, version, target, sessionId, message, failure, fields);
        }
    }

    public static void errorRateLimited(
        final String eventCode,
        final String component,
        final String version,
        final String target,
        final String sessionId,
        final String message,
        final Throwable failure,
        final String... fields
    ) {
        if (acquireRateLimit(eventCode + ':' + component + ':' + sessionId)) {
            emit(true, "ERROR", eventCode, component, version, target, sessionId, message, failure, fields);
        }
    }

    public static void exactInfoOnce(final String eventCode, final String message) {
        if (acquireRateLimit("exact:" + eventCode)) {
            publish(false, Objects.requireNonNull(message, "message"));
        }
    }

    static void installTestSink(final BiConsumer<Boolean, String> sink) {
        testSink = Objects.requireNonNull(sink, "sink");
        LAST_EMISSION_NANOS.clear();
    }

    static void resetForTesting() {
        testSink = null;
        LAST_EMISSION_NANOS.clear();
    }

    private static void emit(
        final boolean errorStream,
        final String severity,
        final String eventCode,
        final String component,
        final String version,
        final String target,
        final String sessionId,
        final String message,
        final Throwable failure,
        final String... fields
    ) {
        StringBuilder line = new StringBuilder(192)
            .append("[Sculk][")
            .append(requiredToken(severity, "severity"))
            .append("][")
            .append(requiredToken(eventCode, "eventCode"))
            .append("] component=")
            .append(value(component))
            .append(" version=")
            .append(value(version))
            .append(" target=")
            .append(value(target))
            .append(" session=")
            .append(value(sessionId))
            .append(" message=\"")
            .append(value(message))
            .append('"');
        appendFields(line, fields);
        if (failure != null) {
            line.append(" failureType=")
                .append(value(failure.getClass().getName()))
                .append(" failureMessage=\"")
                .append(value(failure.getMessage()))
                .append('"');
        }
        publish(errorStream, line.toString());
    }

    private static void appendFields(final StringBuilder line, final String[] fields) {
        Objects.requireNonNull(fields, "fields");
        if ((fields.length & 1) != 0) {
            throw new IllegalArgumentException("Sculk diagnostic fields must be key/value pairs");
        }
        for (int index = 0; index < fields.length; index += 2) {
            line.append(' ')
                .append(requiredToken(fields[index], "field key"))
                .append('=')
                .append(value(fields[index + 1]));
        }
    }

    private static boolean acquireRateLimit(final String key) {
        long now = System.nanoTime();
        while (true) {
            Long previous = LAST_EMISSION_NANOS.putIfAbsent(key, now);
            if (previous == null) {
                return true;
            }
            if (now - previous < REPEATED_EVENT_INTERVAL_NANOS) {
                return false;
            }
            if (LAST_EMISSION_NANOS.replace(key, previous, now)) {
                return true;
            }
        }
    }

    private static String requiredToken(final String value, final String name) {
        String token = Objects.requireNonNull(value, name);
        if (token.isBlank()) {
            throw new IllegalArgumentException("Sculk diagnostic " + name + " must not be blank");
        }
        return token.replaceAll("[^A-Za-z0-9_.:-]", "_");
    }

    private static String value(final Object value) {
        if (value == null) {
            return "none";
        }
        return value.toString().replace('\r', ' ').replace('\n', ' ').replace('\t', ' ');
    }

    private static void publish(final boolean errorStream, final String line) {
        BiConsumer<Boolean, String> sink = testSink;
        if (sink != null) {
            sink.accept(errorStream, line);
        } else if (errorStream) {
            System.err.println(line);
        } else {
            System.out.println(line);
        }
    }
}
