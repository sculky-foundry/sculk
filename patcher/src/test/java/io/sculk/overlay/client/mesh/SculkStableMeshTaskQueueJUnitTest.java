package io.sculk.overlay.client.mesh;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.ListIterator;
import java.util.Random;
import org.junit.jupiter.api.Test;

final class SculkStableMeshTaskQueueJUnitTest {
    private static final TestAdapter ADAPTER = new TestAdapter();

    @Test
    void preservesVanillaRecompileQuotaAndStrictCrossClassOrdering() {
        SculkStableMeshTaskQueue<TestTask, Camera> queue = queue();
        TestTask initialNear = new TestTask(1, false, 2.0, 0.0, 0.0);
        TestTask recompileFirst = new TestTask(2, true, 1.0, 0.0, 0.0);
        TestTask recompileSecond = new TestTask(3, true, Math.sqrt(2.0), 0.0, 0.0);
        TestTask recompileThird = new TestTask(4, true, Math.sqrt(3.0), 0.0, 0.0);
        TestTask initialFar = new TestTask(5, false, 10.0, 0.0, 0.0);
        addAll(queue, initialNear, recompileFirst, recompileSecond, recompileThird, initialFar);

        Camera camera = new Camera(0.0, 0.0, 0.0);
        assertEquals(2, queue.poll(camera).id());
        assertEquals(3, queue.poll(camera).id());
        assertEquals(1, queue.poll(camera).id());
        assertEquals(4, queue.poll(camera).id());
        assertEquals(5, queue.poll(camera).id());
        assertNull(queue.poll(camera));
    }

    @Test
    void preservesEncounterOrderForTiesAndInitialWinsCrossClassTie() {
        SculkStableMeshTaskQueue<TestTask, Camera> queue = queue();
        addAll(
            queue,
            new TestTask(1, true, 1.0, 0.0, 0.0),
            new TestTask(2, false, -1.0, 0.0, 0.0),
            new TestTask(3, false, 1.0, 0.0, 0.0),
            new TestTask(4, true, -1.0, 0.0, 0.0)
        );

        Camera camera = new Camera(0.0, 0.0, 0.0);
        assertEquals(2, queue.poll(camera).id());
        assertEquals(3, queue.poll(camera).id());
        assertEquals(1, queue.poll(camera).id());
        assertEquals(4, queue.poll(camera).id());
    }

    @Test
    void rebuildsPrioritiesWhenCameraChanges() {
        SculkStableMeshTaskQueue<TestTask, Camera> queue = queue();
        addAll(
            queue,
            new TestTask(1, false, 0.0, 0.0, 0.0),
            new TestTask(2, false, 100.0, 0.0, 0.0),
            new TestTask(3, false, 50.0, 0.0, 0.0)
        );

        assertEquals(1, queue.poll(new Camera(0.0, 0.0, 0.0)).id());
        assertEquals(2, queue.poll(new Camera(100.0, 0.0, 0.0)).id());
        assertEquals(3, queue.poll(new Camera(100.0, 0.0, 0.0)).id());
    }

    @Test
    void skipsCancelledTasksAndClearCancelsEveryRetainedTask() {
        SculkStableMeshTaskQueue<TestTask, Camera> queue = queue();
        TestTask cancelled = new TestTask(1, false, 1.0, 0.0, 0.0);
        TestTask selected = new TestTask(2, false, 2.0, 0.0, 0.0);
        TestTask retained = new TestTask(3, true, 3.0, 0.0, 0.0);
        addAll(queue, cancelled, selected, retained);
        cancelled.cancelled = true;

        assertEquals(2, queue.poll(new Camera(0.0, 0.0, 0.0)).id());
        queue.clear();
        assertTrue(retained.cancelled);
        assertEquals(0, queue.size());
    }

    @Test
    void randomizedOperationsMatchTheVanillaReferenceModelExactly() {
        SculkStableMeshTaskQueue<TestTask, Camera> queue = queue();
        VanillaReferenceQueue reference = new VanillaReferenceQueue();
        Random random = new Random(0x5C01C26L);
        List<TestTask> live = new ArrayList<>();
        Camera camera = new Camera(0.0, 0.0, 0.0);
        int nextId = 1;

        for (int operation = 0; operation < 10_000; operation++) {
            int choice = random.nextInt(10);
            if (choice < 6 || live.isEmpty()) {
                TestTask task = new TestTask(
                    nextId++,
                    random.nextBoolean(),
                    random.nextInt(513) - 256,
                    random.nextInt(129) - 64,
                    random.nextInt(513) - 256
                );
                live.add(task);
                queue.add(task);
                reference.add(task);
            } else if (choice < 8) {
                live.get(random.nextInt(live.size())).cancelled = true;
            } else {
                if (choice == 9) {
                    camera = new Camera(
                        random.nextInt(257) - 128,
                        random.nextInt(65) - 32,
                        random.nextInt(257) - 128
                    );
                }
                TestTask expected = reference.poll(camera);
                TestTask actual = queue.poll(camera);
                assertEquals(id(expected), id(actual), "operation " + operation);
                if (expected != null) {
                    live.remove(expected);
                }
            }
        }
    }

    private static int id(final TestTask task) {
        return task == null ? -1 : task.id();
    }

    private static SculkStableMeshTaskQueue<TestTask, Camera> queue() {
        return new SculkStableMeshTaskQueue<>(ADAPTER);
    }

    @SafeVarargs
    private static void addAll(
        final SculkStableMeshTaskQueue<TestTask, Camera> queue,
        final TestTask... tasks
    ) {
        for (TestTask task : tasks) {
            queue.add(task);
        }
    }

    private static final class VanillaReferenceQueue {
        private final List<TestTask> tasks = new ArrayList<>();
        private int recompileQuota = 2;

        private void add(final TestTask task) {
            this.tasks.add(task);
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
            task.cancelled = true;
        }
    }

    private static final class TestTask {
        private final int id;
        private final boolean recompile;
        private final double x;
        private final double y;
        private final double z;
        private boolean cancelled;

        private TestTask(
            final int id,
            final boolean recompile,
            final double x,
            final double y,
            final double z
        ) {
            this.id = id;
            this.recompile = recompile;
            this.x = x;
            this.y = y;
            this.z = z;
        }

        private int id() {
            return this.id;
        }
    }

    private record Camera(double x, double y, double z) {
    }
}
