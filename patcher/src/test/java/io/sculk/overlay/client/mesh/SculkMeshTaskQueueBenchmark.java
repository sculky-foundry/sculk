package io.sculk.overlay.client.mesh;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.ListIterator;
import java.util.Random;

public final class SculkMeshTaskQueueBenchmark {
    private static final int WARMUP_ITERATIONS = 4;
    private static final int MEASURED_ITERATIONS = 11;
    private static final TestAdapter ADAPTER = new TestAdapter();
    private static volatile long resultGuard;

    private SculkMeshTaskQueueBenchmark() {
    }

    public static void main(final String[] args) throws IOException {
        if (args.length != 1) {
            throw new IllegalArgumentException("Expected benchmark report path");
        }
        Path report = Path.of(args[0]).toAbsolutePath().normalize();
        Files.createDirectories(report.getParent());

        ScenarioResult tiny = runScenario("tiny-static", 64, 64, 0, 0x5C01A01L);
        ScenarioResult normal = runScenario("normal-static", 1_024, 1_024, 0, 0x5C01A02L);
        ScenarioResult large = runScenario("large-static", 8_192, 2_048, 0, 0x5C01A03L);
        ScenarioResult moving = runScenario("large-camera-shift-64", 8_192, 2_048, 64, 0x5C01A04L);

        String json = """
            {
              "schemaVersion": 1,
              "scope": "SectionTaskDynamicQueue task-selection stage only; excludes section compilation, buffer allocation, GPU upload, draw submission, chunk generation, and total frame time.",
              "baseline": "Behavioural implementation of Minecraft's synchronised encounter-order full-list scan, cancelled-task removal, two-recompile quota, and ArrayList indexed removal.",
              "candidate": "Sculk primitive-array stable priority heaps with cached distances, camera-change rebuilds, lazy head cancellation, and bounded periodic cancellation compaction.",
              "jvm": "%s",
              "warmupIterations": %d,
              "measuredIterations": %d,
              "resultGuard": %d,
              "scenarios": [
            %s,
            %s,
            %s,
            %s
              ]
            }
            """.formatted(
                escape(System.getProperty("java.runtime.version")),
                WARMUP_ITERATIONS,
                MEASURED_ITERATIONS,
                resultGuard,
                tiny.toJson("    "),
                normal.toJson("    "),
                large.toJson("    "),
                moving.toJson("    ")
            );
        Files.writeString(report, json, StandardCharsets.UTF_8);
        System.out.println("Sculk mesh task queue benchmark: " + report);
        System.out.println(tiny.summary());
        System.out.println(normal.summary());
        System.out.println(large.summary());
        System.out.println(moving.summary());
    }

    private static ScenarioResult runScenario(
        final String name,
        final int taskCount,
        final int pollCount,
        final int cameraShiftInterval,
        final long seed
    ) {
        List<TestTask> tasks = tasks(taskCount, seed);
        int[] expected = runBaseline(tasks, pollCount, cameraShiftInterval).selectedIds();
        assertSame(expected, runCandidate(tasks, pollCount, cameraShiftInterval).selectedIds());

        for (int iteration = 0; iteration < WARMUP_ITERATIONS; iteration++) {
            consume(runBaseline(tasks, pollCount, cameraShiftInterval).selectedIds());
            Run candidate = runCandidate(tasks, pollCount, cameraShiftInterval);
            assertSame(expected, candidate.selectedIds());
            consume(candidate.selectedIds());
        }

        long[] baselineNanos = new long[MEASURED_ITERATIONS];
        long[] candidateNanos = new long[MEASURED_ITERATIONS];
        for (int iteration = 0; iteration < MEASURED_ITERATIONS; iteration++) {
            boolean candidateFirst = (iteration & 1) != 0;
            Run first = candidateFirst
                ? runCandidate(tasks, pollCount, cameraShiftInterval)
                : runBaseline(tasks, pollCount, cameraShiftInterval);
            Run second = candidateFirst
                ? runBaseline(tasks, pollCount, cameraShiftInterval)
                : runCandidate(tasks, pollCount, cameraShiftInterval);
            Run baseline = candidateFirst ? second : first;
            Run candidate = candidateFirst ? first : second;
            assertSame(expected, baseline.selectedIds());
            assertSame(expected, candidate.selectedIds());
            consume(baseline.selectedIds());
            consume(candidate.selectedIds());
            baselineNanos[iteration] = baseline.elapsedNanos();
            candidateNanos[iteration] = candidate.elapsedNanos();
        }

        return new ScenarioResult(
            name,
            taskCount,
            pollCount,
            cameraShiftInterval,
            median(baselineNanos),
            median(candidateNanos)
        );
    }

    private static Run runBaseline(
        final List<TestTask> source,
        final int pollCount,
        final int cameraShiftInterval
    ) {
        VanillaQueue queue = new VanillaQueue(source);
        int[] selected = new int[pollCount];
        long started = System.nanoTime();
        for (int poll = 0; poll < pollCount; poll++) {
            TestTask task = queue.poll(camera(poll, cameraShiftInterval));
            selected[poll] = id(task);
        }
        return new Run(System.nanoTime() - started, selected);
    }

    private static Run runCandidate(
        final List<TestTask> source,
        final int pollCount,
        final int cameraShiftInterval
    ) {
        SculkStableMeshTaskQueue<TestTask, Camera> queue =
            new SculkStableMeshTaskQueue<>(ADAPTER);
        for (TestTask task : source) {
            queue.add(task);
        }
        int[] selected = new int[pollCount];
        long started = System.nanoTime();
        for (int poll = 0; poll < pollCount; poll++) {
            TestTask task = queue.poll(camera(poll, cameraShiftInterval));
            selected[poll] = id(task);
        }
        return new Run(System.nanoTime() - started, selected);
    }

    private static List<TestTask> tasks(final int count, final long seed) {
        Random random = new Random(seed);
        List<TestTask> tasks = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            tasks.add(new TestTask(
                index,
                index % 3 == 0,
                random.nextInt(2_049) - 1_024,
                random.nextInt(513) - 256,
                random.nextInt(2_049) - 1_024,
                index % 11 == 0
            ));
        }
        return List.copyOf(tasks);
    }

    private static Camera camera(final int poll, final int shiftInterval) {
        if (shiftInterval <= 0) {
            return Camera.ORIGIN;
        }
        int shift = poll / shiftInterval;
        return new Camera(shift * 3.0, shift * 0.5, shift * -2.0);
    }

    private static int id(final TestTask task) {
        return task == null ? -1 : task.id;
    }

    private static void assertSame(final int[] expected, final int[] actual) {
        if (!Arrays.equals(expected, actual)) {
            throw new IllegalStateException("Mesh queue implementations produced different task order");
        }
    }

    private static void consume(final int[] values) {
        if (values.length > 0) {
            resultGuard ^= values[0] ^ values[values.length - 1] ^ values.length;
        }
    }

    private static long median(final long[] values) {
        long[] sorted = values.clone();
        Arrays.sort(sorted);
        return sorted[sorted.length / 2];
    }

    private static double reductionPercent(final long baselineNanos, final long candidateNanos) {
        return (baselineNanos - candidateNanos) * 100.0 / baselineNanos;
    }

    private static String escape(final String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static final class VanillaQueue {
        private final List<TestTask> tasks;
        private int recompileQuota = 2;

        private VanillaQueue(final List<TestTask> tasks) {
            this.tasks = new ArrayList<>(tasks);
        }

        private TestTask poll(final Camera camera) {
            int initialIndex = -1;
            int recompileIndex = -1;
            double initialDistance = Double.MAX_VALUE;
            double recompileDistance = Double.MAX_VALUE;
            ListIterator<TestTask> iterator = this.tasks.listIterator();
            while (iterator.hasNext()) {
                int index = iterator.nextIndex();
                TestTask task = iterator.next();
                if (task.cancelled) {
                    iterator.remove();
                    continue;
                }
                double distance = ADAPTER.distanceSquared(task, camera);
                if (!task.recompile && distance < initialDistance) {
                    initialDistance = distance;
                    initialIndex = index;
                }
                if (task.recompile && distance < recompileDistance) {
                    recompileDistance = distance;
                    recompileIndex = index;
                }
            }

            boolean hasRecompile = recompileIndex >= 0;
            boolean hasInitial = initialIndex >= 0;
            if (hasRecompile
                && (!hasInitial || (this.recompileQuota > 0 && recompileDistance < initialDistance))) {
                this.recompileQuota--;
                return this.tasks.remove(recompileIndex);
            }
            this.recompileQuota = 2;
            return hasInitial ? this.tasks.remove(initialIndex) : null;
        }
    }

    private static final class TestAdapter
        implements SculkStableMeshTaskQueue.TaskAdapter<TestTask, Camera> {
        @Override
        public boolean isCancelled(final TestTask task) {
            return task.cancelled;
        }

        @Override
        public boolean isRecompile(final TestTask task) {
            return task.recompile;
        }

        @Override
        public double distanceSquared(final TestTask task, final Camera camera) {
            double deltaX = task.x - camera.x;
            double deltaY = task.y - camera.y;
            double deltaZ = task.z - camera.z;
            return deltaX * deltaX + deltaY * deltaY + deltaZ * deltaZ;
        }

        @Override
        public boolean sameCamera(final Camera first, final Camera second) {
            return first.equals(second);
        }

        @Override
        public void cancel(final TestTask task) {
            throw new UnsupportedOperationException("Benchmark does not clear queues");
        }
    }

    private record Camera(double x, double y, double z) {
        private static final Camera ORIGIN = new Camera(0.0, 0.0, 0.0);
    }

    private record TestTask(
        int id,
        boolean recompile,
        double x,
        double y,
        double z,
        boolean cancelled
    ) {
    }

    private record Run(long elapsedNanos, int[] selectedIds) {
    }

    private record ScenarioResult(
        String name,
        int taskCount,
        int pollCount,
        int cameraShiftInterval,
        long baselineMedianNanos,
        long candidateMedianNanos
    ) {
        private String toJson(final String indent) {
            return """
                %s{
                  "name": "%s",
                  "taskCount": %d,
                  "pollCount": %d,
                  "cameraShiftInterval": %d,
                  "baselineMedianNanos": %d,
                  "candidateMedianNanos": %d,
                  "selectionStageReductionPercent": %.3f
                }
                """.formatted(
                    indent,
                    this.name,
                    this.taskCount,
                    this.pollCount,
                    this.cameraShiftInterval,
                    this.baselineMedianNanos,
                    this.candidateMedianNanos,
                    reductionPercent(this.baselineMedianNanos, this.candidateMedianNanos)
                ).stripTrailing();
        }

        private String summary() {
            return "%s: mesh task-selection stage %.2f%% reduction"
                .formatted(
                    this.name,
                    reductionPercent(this.baselineMedianNanos, this.candidateMedianNanos)
                );
        }
    }
}
