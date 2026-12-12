package io.sculk.overlay.logicalserver.runtime;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Random;

public final class SculkLogicalServerChunkPriorityBenchmark {
    private static final int WARMUP_ITERATIONS = 5;
    private static final int MEASURED_ITERATIONS = 15;
    private static volatile long resultGuard;

    private SculkLogicalServerChunkPriorityBenchmark() {
    }

    public static void main(final String[] args) throws IOException {
        if (args.length != 1) {
            throw new IllegalArgumentException("Expected benchmark report path");
        }
        Path report = Path.of(args[0]).toAbsolutePath().normalize();
        Files.createDirectories(report.getParent());

        ScenarioResult initialQuota8192 = runScenario("feedback-initial-8192", 8_192, 9, 0x5C01009L);
        ScenarioResult maximumQuota8192 = runScenario("feedback-maximum-8192", 8_192, 64, 0x5C01864L);
        ScenarioResult initialQuota16384 = runScenario("feedback-initial-16384", 16_384, 9, 0x5C01609L);
        ScenarioResult maximumQuota16384 = runScenario("feedback-maximum-16384", 16_384, 64, 0x5C01664L);
        ScenarioResult maximumQuota32768 = runScenario("feedback-maximum-32768", 32_768, 64, 0x5C03264L);
        ScenarioResult maximumQuota65536 = runScenario("feedback-maximum-65536", 65_536, 64, 0x5C06564L);
        String json = """
            {
              "schemaVersion": 1,
              "scope": "PlayerChunkSender primitive ranking of an owner-thread-filtered position snapshot only; excludes chunk lookup, chunk generation, packet encoding, networking, and total tick time.",
              "baseline": "Preallocated boxed candidates with stable comparator ordering and a bounded max-heap for top-k; this emulates vanilla ordering costs but is not an end-to-end Mojang benchmark. Production feedback quotas use the primitive owner-thread path measured here.",
              "jvm": "%s",
              "availableProcessors": %d,
              "warmupIterations": %d,
              "measuredIterations": %d,
              "resultGuard": %d,
              "scenarios": [
            %s,
            %s,
            %s,
            %s,
            %s,
            %s
              ]
            }
            """.formatted(
                escape(System.getProperty("java.runtime.version")),
                Runtime.getRuntime().availableProcessors(),
                WARMUP_ITERATIONS,
                MEASURED_ITERATIONS,
                resultGuard,
                initialQuota8192.toJson("    "),
                maximumQuota8192.toJson("    "),
                initialQuota16384.toJson("    "),
                maximumQuota16384.toJson("    "),
                maximumQuota32768.toJson("    "),
                maximumQuota65536.toJson("    ")
            );
        Files.writeString(report, json, StandardCharsets.UTF_8);
        System.out.println("Sculk logical-server priority benchmark: " + report);
        System.out.println(initialQuota8192.summary());
        System.out.println(maximumQuota8192.summary());
        System.out.println(initialQuota16384.summary());
        System.out.println(maximumQuota16384.summary());
        System.out.println(maximumQuota32768.summary());
        System.out.println(maximumQuota65536.summary());
    }

    private static ScenarioResult runScenario(
        final String name,
        final int itemCount,
        final int limit,
        final long seed
    ) {
        long[] positions = positions(itemCount, seed);
        Candidate[] candidates = candidates(positions, 137, -91);
        long[] expected = boxedBaseline(candidates, limit);
        assertSame(expected, SculkLogicalServerChunkPriority.selectNearestSerial(positions, 137, -91, limit));

        for (int iteration = 0; iteration < WARMUP_ITERATIONS; iteration++) {
            consume(boxedBaseline(candidates, limit));
            consume(SculkLogicalServerChunkPriority.selectNearestSerial(positions, 137, -91, limit));
        }

        long[] boxedNanos = new long[MEASURED_ITERATIONS];
        long[] primitiveNanos = new long[MEASURED_ITERATIONS];
        for (int iteration = 0; iteration < MEASURED_ITERATIONS; iteration++) {
            int rotation = iteration % 2;
            for (int slot = 0; slot < 2; slot++) {
                int operation = (slot + rotation) % 2;
                long started = System.nanoTime();
                long[] selected = operation == 0
                    ? boxedBaseline(candidates, limit)
                    : SculkLogicalServerChunkPriority.selectNearestSerial(
                        positions,
                        137,
                        -91,
                        limit
                    );
                long elapsed = System.nanoTime() - started;
                assertSame(expected, selected);
                consume(selected);
                if (operation == 0) {
                    boxedNanos[iteration] = elapsed;
                } else {
                    primitiveNanos[iteration] = elapsed;
                }
            }
        }
        return new ScenarioResult(
            name,
            itemCount,
            limit,
            median(boxedNanos),
            median(primitiveNanos)
        );
    }

    private static long[] positions(final int itemCount, final long seed) {
        long[] positions = new long[itemCount];
        Random random = new Random(seed);
        for (int index = 0; index < positions.length; index++) {
            int x = index % 256 - 128;
            int z = index / 256 - 128;
            int swap = random.nextInt(index + 1);
            positions[index] = positions[swap];
            positions[swap] = pack(x, z);
        }
        return positions;
    }

    private static Candidate[] candidates(final long[] positions, final int centerX, final int centerZ) {
        Candidate[] candidates = new Candidate[positions.length];
        for (int index = 0; index < positions.length; index++) {
            candidates[index] = new Candidate(
                positions[index],
                distanceSquared(positions[index], centerX, centerZ),
                index
            );
        }
        return candidates;
    }

    private static long[] boxedBaseline(final Candidate[] candidates, final int requestedLimit) {
        int limit = Math.max(0, Math.min(requestedLimit, candidates.length));
        if (limit == 0) {
            return new long[0];
        }
        List<Candidate> selected;
        if (limit == candidates.length) {
            Candidate[] sorted = candidates.clone();
            Arrays.sort(sorted, Candidate.ORDER);
            selected = Arrays.asList(sorted);
        } else {
            PriorityQueue<Candidate> heap = new PriorityQueue<>(limit, Candidate.ORDER.reversed());
            for (Candidate candidate : candidates) {
                if (heap.size() < limit) {
                    heap.add(candidate);
                } else if (Candidate.ORDER.compare(candidate, heap.peek()) < 0) {
                    heap.poll();
                    heap.add(candidate);
                }
            }
            selected = new ArrayList<>(heap);
            selected.sort(Candidate.ORDER);
        }
        long[] result = new long[selected.size()];
        for (int index = 0; index < selected.size(); index++) {
            result[index] = selected.get(index).position();
        }
        return result;
    }

    private static void assertSame(final long[] expected, final long[] actual) {
        if (!Arrays.equals(expected, actual)) {
            throw new IllegalStateException("Benchmark implementations produced different selections");
        }
    }

    private static void consume(final long[] values) {
        if (values.length > 0) {
            resultGuard ^= values[0] ^ values[values.length - 1] ^ values.length;
        }
    }

    private static long median(final long[] values) {
        long[] sorted = values.clone();
        Arrays.sort(sorted);
        return sorted[sorted.length / 2];
    }

    private static int distanceSquared(final long packed, final int centerX, final int centerZ) {
        int deltaX = (int) packed - centerX;
        int deltaZ = (int) (packed >>> 32) - centerZ;
        return deltaX * deltaX + deltaZ * deltaZ;
    }

    private static long pack(final int x, final int z) {
        return (x & 0xFFFFFFFFL) | ((z & 0xFFFFFFFFL) << 32);
    }

    private static double reductionPercent(final long baselineNanos, final long candidateNanos) {
        return (baselineNanos - candidateNanos) * 100.0 / baselineNanos;
    }

    private static String escape(final String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private record Candidate(long position, int distance, int encounterIndex) {
        private static final Comparator<Candidate> ORDER = Comparator
            .comparingInt(Candidate::distance)
            .thenComparingInt(Candidate::encounterIndex);
    }

    private record ScenarioResult(
        String name,
        int itemCount,
        int limit,
        long boxedMedianNanos,
        long primitiveMedianNanos
    ) {
        private String toJson(final String indent) {
            return """
                %s{
                  "name": "%s",
                  "itemCount": %d,
                  "limit": %d,
                  "boxedComparatorMedianNanos": %d,
                  "primitiveOwnerMedianNanos": %d,
                  "primitiveOwnerVsBoxedReductionPercent": %.3f
                }
                """.formatted(
                    indent,
                    name,
                    itemCount,
                    limit,
                    boxedMedianNanos,
                    primitiveMedianNanos,
                    reductionPercent(boxedMedianNanos, primitiveMedianNanos)
                ).stripTrailing();
        }

        private String summary() {
            return "%s: primitive owner path vs boxed %.2f%%"
                .formatted(
                    name,
                    reductionPercent(boxedMedianNanos, primitiveMedianNanos)
                );
        }
    }
}
