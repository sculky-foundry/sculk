package io.sculk.overlay.client.mesh;

import java.util.Arrays;
import java.util.Objects;

/**
 * Stable two-class task scheduler matching Minecraft's mesh queue policy.
 *
 * <p>Distances are cached while the immutable camera position is unchanged.
 * Tasks stay instance-owned and are never dispatched or retained outside this
 * queue.</p>
 */
public final class SculkStableMeshTaskQueue<T, C> {
    private static final int MAX_RECOMPILE_QUOTA = 2;
    private static final int CANCELLATION_COMPACTION_INTERVAL = 64;

    private final TaskAdapter<T, C> adapter;
    private final TaskHeap<T> initialTasks = new TaskHeap<>();
    private final TaskHeap<T> recompileTasks = new TaskHeap<>();
    private long nextSequence;
    private C cachedCamera;
    private boolean hasCachedCamera;
    private int recompileQuota = MAX_RECOMPILE_QUOTA;
    private int pollsUntilCompaction = CANCELLATION_COMPACTION_INTERVAL;

    public SculkStableMeshTaskQueue(final TaskAdapter<T, C> adapter) {
        this.adapter = Objects.requireNonNull(adapter, "adapter");
    }

    public void add(final T task) {
        Objects.requireNonNull(task, "task");
        double distance = this.hasCachedCamera
            ? this.adapter.distanceSquared(task, this.cachedCamera)
            : Double.MAX_VALUE;
        TaskHeap<T> target = this.adapter.isRecompile(task)
            ? this.recompileTasks
            : this.initialTasks;
        target.add(task, distance, this.nextSequence++);
    }

    public T poll(final C camera) {
        Objects.requireNonNull(camera, "camera");
        if (!this.hasCachedCamera || !this.adapter.sameCamera(this.cachedCamera, camera)) {
            this.cachedCamera = camera;
            this.hasCachedCamera = true;
            this.rebuildAndCompact(camera);
        } else if (--this.pollsUntilCompaction == 0) {
            this.compactCancelled();
        } else {
            this.initialTasks.removeCancelledHeads(this.adapter);
            this.recompileTasks.removeCancelledHeads(this.adapter);
        }

        boolean hasInitial = this.initialTasks.hasSelectableHead();
        boolean hasRecompile = this.recompileTasks.hasSelectableHead();
        if (hasRecompile
            && (!hasInitial
                || (this.recompileQuota > 0
                    && this.recompileTasks.headDistance() < this.initialTasks.headDistance()))) {
            this.recompileQuota--;
            return this.recompileTasks.poll();
        }

        this.recompileQuota = MAX_RECOMPILE_QUOTA;
        return hasInitial ? this.initialTasks.poll() : null;
    }

    public int size() {
        return Math.addExact(this.initialTasks.size(), this.recompileTasks.size());
    }

    public void clear() {
        this.initialTasks.cancelAndClear(this.adapter);
        this.recompileTasks.cancelAndClear(this.adapter);
        this.nextSequence = 0L;
        this.cachedCamera = null;
        this.hasCachedCamera = false;
        this.recompileQuota = MAX_RECOMPILE_QUOTA;
        this.pollsUntilCompaction = CANCELLATION_COMPACTION_INTERVAL;
    }

    private void rebuildAndCompact(final C camera) {
        this.initialTasks.rebuild(camera, this.adapter);
        this.recompileTasks.rebuild(camera, this.adapter);
        this.pollsUntilCompaction = CANCELLATION_COMPACTION_INTERVAL;
    }

    private void compactCancelled() {
        this.initialTasks.compactCancelled(this.adapter);
        this.recompileTasks.compactCancelled(this.adapter);
        this.pollsUntilCompaction = CANCELLATION_COMPACTION_INTERVAL;
    }

    public interface TaskAdapter<T, C> {
        boolean isCancelled(T task);

        boolean isRecompile(T task);

        double distanceSquared(T task, C camera);

        boolean sameCamera(C first, C second);

        void cancel(T task);
    }

    private static final class TaskHeap<T> {
        private static final int INITIAL_CAPACITY = 16;

        private Object[] tasks = new Object[INITIAL_CAPACITY];
        private double[] distances = new double[INITIAL_CAPACITY];
        private long[] sequences = new long[INITIAL_CAPACITY];
        private int size;

        private void add(final T task, final double distance, final long sequence) {
            this.ensureCapacity(this.size + 1);
            int index = this.size++;
            this.tasks[index] = task;
            this.distances[index] = distance;
            this.sequences[index] = sequence;
            this.siftUp(index);
        }

        private T poll() {
            if (this.size == 0) {
                return null;
            }
            T result = this.taskAt(0);
            int last = --this.size;
            if (last > 0) {
                this.tasks[0] = this.tasks[last];
                this.distances[0] = this.distances[last];
                this.sequences[0] = this.sequences[last];
                this.siftDown(0);
            }
            this.tasks[last] = null;
            return result;
        }

        private void removeCancelledHeads(final TaskAdapter<T, ?> adapter) {
            while (this.size > 0 && adapter.isCancelled(this.taskAt(0))) {
                this.poll();
            }
        }

        private <C> void rebuild(final C camera, final TaskAdapter<T, C> adapter) {
            int retained = 0;
            for (int index = 0; index < this.size; index++) {
                T task = this.taskAt(index);
                if (!adapter.isCancelled(task)) {
                    this.tasks[retained] = task;
                    this.distances[retained] = adapter.distanceSquared(task, camera);
                    this.sequences[retained] = this.sequences[index];
                    retained++;
                }
            }
            this.clearTrailing(retained);
            this.size = retained;
            this.heapify();
        }

        private void compactCancelled(final TaskAdapter<T, ?> adapter) {
            int retained = 0;
            for (int index = 0; index < this.size; index++) {
                T task = this.taskAt(index);
                if (!adapter.isCancelled(task)) {
                    this.tasks[retained] = task;
                    this.distances[retained] = this.distances[index];
                    this.sequences[retained] = this.sequences[index];
                    retained++;
                }
            }
            this.clearTrailing(retained);
            this.size = retained;
            this.heapify();
        }

        private void cancelAndClear(final TaskAdapter<T, ?> adapter) {
            for (int index = 0; index < this.size; index++) {
                adapter.cancel(this.taskAt(index));
                this.tasks[index] = null;
            }
            this.size = 0;
        }

        private int size() {
            return this.size;
        }

        private boolean hasSelectableHead() {
            return this.size > 0 && this.distances[0] < Double.MAX_VALUE;
        }

        private double headDistance() {
            return this.distances[0];
        }

        private void ensureCapacity(final int required) {
            if (required <= this.tasks.length) {
                return;
            }
            int capacity = Math.max(required, this.tasks.length + (this.tasks.length >> 1));
            this.tasks = Arrays.copyOf(this.tasks, capacity);
            this.distances = Arrays.copyOf(this.distances, capacity);
            this.sequences = Arrays.copyOf(this.sequences, capacity);
        }

        private void heapify() {
            for (int index = (this.size >>> 1) - 1; index >= 0; index--) {
                this.siftDown(index);
            }
        }

        private void siftUp(int index) {
            while (index > 0) {
                int parent = (index - 1) >>> 1;
                if (!this.less(index, parent)) {
                    return;
                }
                this.swap(index, parent);
                index = parent;
            }
        }

        private void siftDown(int index) {
            int half = this.size >>> 1;
            while (index < half) {
                int child = (index << 1) + 1;
                int right = child + 1;
                if (right < this.size && this.less(right, child)) {
                    child = right;
                }
                if (!this.less(child, index)) {
                    return;
                }
                this.swap(index, child);
                index = child;
            }
        }

        private boolean less(final int first, final int second) {
            double firstDistance = this.distances[first];
            double secondDistance = this.distances[second];
            boolean firstSelectable = firstDistance < Double.MAX_VALUE;
            boolean secondSelectable = secondDistance < Double.MAX_VALUE;
            if (firstSelectable != secondSelectable) {
                return firstSelectable;
            }
            if (firstDistance < secondDistance) {
                return true;
            }
            if (secondDistance < firstDistance) {
                return false;
            }
            return this.sequences[first] < this.sequences[second];
        }

        private void swap(final int first, final int second) {
            Object task = this.tasks[first];
            this.tasks[first] = this.tasks[second];
            this.tasks[second] = task;

            double distance = this.distances[first];
            this.distances[first] = this.distances[second];
            this.distances[second] = distance;

            long sequence = this.sequences[first];
            this.sequences[first] = this.sequences[second];
            this.sequences[second] = sequence;
        }

        private void clearTrailing(final int retained) {
            Arrays.fill(this.tasks, retained, this.size, null);
        }

        @SuppressWarnings("unchecked")
        private T taskAt(final int index) {
            return (T) this.tasks[index];
        }
    }
}
