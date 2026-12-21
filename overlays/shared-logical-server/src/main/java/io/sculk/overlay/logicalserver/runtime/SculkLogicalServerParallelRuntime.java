package io.sculk.overlay.logicalserver.runtime;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;

public final class SculkLogicalServerParallelRuntime implements AutoCloseable {
    private static final int MAXIMUM_WORKERS = 8;
    private static final int MINIMUM_QUEUE_CAPACITY = 8;
    private static final int QUEUE_SLOTS_PER_WORKER = 8;
    private static final long DEFAULT_COMMIT_BUDGET_NANOS = Duration.ofMillis(2).toNanos();
    // One nominal 20 TPS server tick is the maximum owner-thread barrier for a pure detached batch.
    private static final long DEFAULT_DETACHED_BATCH_DEADLINE_NANOS = Duration.ofMillis(50).toNanos();
    private static final long SHUTDOWN_TIMEOUT_MILLIS = Duration.ofSeconds(5).toMillis();

    private final String component;
    private final String minecraftVersion;
    private final Thread ownerThread;
    private final SculkServerTickMetrics tickMetrics = new SculkServerTickMetrics();
    private final long sessionStartNanos = System.nanoTime();
    private final AtomicLong preparationNanos = new AtomicLong();
    private final int workerCount;
    private final int maximumInFlightTasks;
    private final long commitBudgetNanos;
    private final long detachedBatchDeadlineNanos;
    private final ThreadPoolExecutor workers;
    private final Semaphore admissionPermits;
    private final ConcurrentSkipListMap<Long, Runnable> preparedCommits = new ConcurrentSkipListMap<>();
    private final AtomicReference<SculkLogicalServerRuntimeState> state =
        new AtomicReference<>(SculkLogicalServerRuntimeState.NEW);
    private final AtomicReference<RuntimeException> firstFailure = new AtomicReference<>();
    private final AtomicLong generation = new AtomicLong(1L);
    private final AtomicLong nextSubmissionSequence = new AtomicLong();
    private final AtomicLong submittedTasks = new AtomicLong();
    private final AtomicLong completedPreparations = new AtomicLong();
    private final AtomicLong committedTasks = new AtomicLong();
    private final AtomicLong capacityRejections = new AtomicLong();
    private final AtomicLong serialFallbacks = new AtomicLong();
    private final AtomicLong cancelledPreparations = new AtomicLong();
    private final AtomicLong detachedBatches = new AtomicLong();
    private final AtomicLong detachedBatchTasks = new AtomicLong();
    private final AtomicLong completedDetachedBatchTasks = new AtomicLong();
    private final AtomicLong detachedBatchFallbacks = new AtomicLong();
    private final AtomicLong detachedBatchTimeouts = new AtomicLong();
    private final AtomicLong detachedBatchCancellationRequests = new AtomicLong();
    private final AtomicLong detachedBatchOwnerWaitNanos = new AtomicLong();
    private final AtomicLong detachedBatchOwnerWaitMaxNanos = new AtomicLong();
    private final AtomicLong detachedBatchWorkerNanos = new AtomicLong();
    private final AtomicLong detachedBatchWorkerMaxNanos = new AtomicLong();
    private final AtomicLong nextDetachedBatchId = new AtomicLong();
    private final AtomicReference<String> lastDetachedBatchDiagnostic = new AtomicReference<>("none");
    private final AtomicLong chunkPrioritySelections = new AtomicLong();
    private final AtomicLong chunkPriorityInputPositions = new AtomicLong();
    private final AtomicLong chunkPrioritySelectedPositions = new AtomicLong();
    private final AtomicLong chunkPriorityOwnerNanos = new AtomicLong();
    private final AtomicLong chunkPriorityOwnerMaxNanos = new AtomicLong();
    private final SculkAdaptiveParallelPolicy chunkPacketEncodingPolicy =
        new SculkAdaptiveParallelPolicy();
    private long nextCommitSequence;

    public static SculkLogicalServerParallelRuntime createDefault(
        final String component,
        final String minecraftVersion,
        final Thread ownerThread
    ) {
        int workers = defaultWorkerCount(Runtime.getRuntime().availableProcessors());
        return new SculkLogicalServerParallelRuntime(
            component,
            minecraftVersion,
            ownerThread,
            workers,
            defaultQueueCapacity(workers),
            DEFAULT_COMMIT_BUDGET_NANOS
        );
    }

    SculkLogicalServerParallelRuntime(
        final String component,
        final String minecraftVersion,
        final Thread ownerThread,
        final int workerCount,
        final int queueCapacity,
        final long commitBudgetNanos
    ) {
        this(
            component,
            minecraftVersion,
            ownerThread,
            workerCount,
            queueCapacity,
            commitBudgetNanos,
            DEFAULT_DETACHED_BATCH_DEADLINE_NANOS
        );
    }

    SculkLogicalServerParallelRuntime(
        final String component,
        final String minecraftVersion,
        final Thread ownerThread,
        final int workerCount,
        final int queueCapacity,
        final long commitBudgetNanos,
        final long detachedBatchDeadlineNanos
    ) {
        this.component = requireNonBlank(component, "component");
        this.minecraftVersion = requireNonBlank(minecraftVersion, "minecraftVersion");
        this.ownerThread = Objects.requireNonNull(ownerThread, "ownerThread");
        if (workerCount < 1) {
            throw new IllegalArgumentException("Sculk logical-server worker count must be positive");
        }
        if (queueCapacity < 1) {
            throw new IllegalArgumentException("Sculk logical-server queue capacity must be positive");
        }
        if (commitBudgetNanos < 1L) {
            throw new IllegalArgumentException("Sculk logical-server commit budget must be positive");
        }
        if (detachedBatchDeadlineNanos < 1L) {
            throw new IllegalArgumentException("Sculk logical-server detached batch deadline must be positive");
        }
        this.workerCount = workerCount;
        this.maximumInFlightTasks = workerCount + queueCapacity;
        this.commitBudgetNanos = commitBudgetNanos;
        this.detachedBatchDeadlineNanos = detachedBatchDeadlineNanos;
        this.admissionPermits = new Semaphore(this.maximumInFlightTasks);
        this.workers = new ThreadPoolExecutor(
            workerCount,
            workerCount,
            0L,
            TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(queueCapacity),
            this.workerThreadFactory(),
            new ThreadPoolExecutor.AbortPolicy()
        );
        if (!this.state.compareAndSet(SculkLogicalServerRuntimeState.NEW, SculkLogicalServerRuntimeState.RUNNING)) {
            throw new IllegalStateException("Unable to start the Sculk logical-server runtime");
        }
    }

    public <T> SculkLogicalServerWorkDisposition submitDetached(
        final String taskId,
        final Supplier<? extends T> detachedPreparation,
        final Consumer<? super T> ownerThreadCommit,
        final Runnable ownerThreadCapacityFallback
    ) {
        this.requireOwnerThread("submit");
        requireNonBlank(taskId, "taskId");
        Objects.requireNonNull(detachedPreparation, "detachedPreparation");
        Objects.requireNonNull(ownerThreadCommit, "ownerThreadCommit");
        Objects.requireNonNull(ownerThreadCapacityFallback, "ownerThreadCapacityFallback");

        if (this.state.get() != SculkLogicalServerRuntimeState.RUNNING) {
            return SculkLogicalServerWorkDisposition.NOT_RUNNING;
        }
        if (!this.admissionPermits.tryAcquire()) {
            this.capacityRejections.incrementAndGet();
            try {
                ownerThreadCapacityFallback.run();
            } catch (Throwable exception) {
                throw this.recordAndPropagate(
                    "Sculk logical-server serial capacity fallback failed for task " + taskId,
                    exception
                );
            }
            this.serialFallbacks.incrementAndGet();
            return SculkLogicalServerWorkDisposition.CAPACITY_REJECTED;
        }

        long taskGeneration = this.generation.get();
        long sequence = this.nextSubmissionSequence.getAndIncrement();
        Runnable workerTask = () -> this.prepare(
            taskId,
            sequence,
            taskGeneration,
            detachedPreparation,
            ownerThreadCommit
        );
        try {
            this.workers.execute(workerTask);
            this.submittedTasks.incrementAndGet();
            return SculkLogicalServerWorkDisposition.ACCEPTED;
        } catch (RejectedExecutionException exception) {
            this.admissionPermits.release();
            if (this.state.get() != SculkLogicalServerRuntimeState.RUNNING) {
                return SculkLogicalServerWorkDisposition.NOT_RUNNING;
            }
            throw this.recordAndPropagate(
                "Sculk logical-server executor rejected admitted task " + taskId,
                exception
            );
        }
    }

    public <T> List<T> prepareDetachedBatch(
        final String taskId,
        final List<Supplier<T>> detachedPreparations,
        final Supplier<List<T>> ownerThreadCapacityFallback
    ) {
        this.requireOwnerThread("detached batch preparation");
        requireNonBlank(taskId, "taskId");
        Objects.requireNonNull(detachedPreparations, "detachedPreparations");
        Objects.requireNonNull(ownerThreadCapacityFallback, "ownerThreadCapacityFallback");
        List<Supplier<T>> preparations = List.copyOf(detachedPreparations);
        if (preparations.isEmpty()) {
            throw new IllegalArgumentException("Sculk logical-server detached batch must not be empty");
        }
        preparations.forEach(preparation -> Objects.requireNonNull(preparation, "detachedPreparation"));

        long batchId = this.nextDetachedBatchId.incrementAndGet();
        long waitStart = System.nanoTime();
        if (!this.hasImmediateDetachedBatchCapacity(preparations.size())
                || !this.admissionPermits.tryAcquire(preparations.size())) {
            this.capacityRejections.incrementAndGet();
            this.recordDetachedBatchDiagnostic(
                batchId,
                taskId,
                preparations.size(),
                waitStart,
                "capacity-fallback"
            );
            return this.runDetachedBatchFallback(taskId, ownerThreadCapacityFallback);
        }

        long batchGeneration = this.generation.get();
        List<Future<T>> futures = new ArrayList<>(preparations.size());
        try {
            for (Supplier<T> preparation : preparations) {
                AdmissionFutureTask<T> future = new AdmissionFutureTask<>(() -> this.prepareBatchValue(
                    taskId,
                    batchGeneration,
                    preparation
                ));
                futures.add(future);
                this.workers.execute(future);
            }
            this.detachedBatches.incrementAndGet();
            this.detachedBatchTasks.addAndGet(preparations.size());

            List<T> results = new ArrayList<>(futures.size());
            for (Future<T> future : futures) {
                long elapsedNanos = System.nanoTime() - waitStart;
                long remainingNanos = this.detachedBatchDeadlineNanos - elapsedNanos;
                if (remainingNanos <= 0L) {
                    throw new TimeoutException("Sculk logical-server detached batch deadline expired");
                }
                results.add(future.get(remainingNanos, TimeUnit.NANOSECONDS));
            }
            this.throwIfFailed();
            return List.copyOf(results);
        } catch (RejectedExecutionException exception) {
            this.cancelUnfinishedDetachedBatch(futures);
            String diagnostic = this.recordDetachedBatchDiagnostic(
                batchId,
                taskId,
                preparations.size(),
                waitStart,
                "executor-rejected"
            );
            throw this.recordAndPropagate(
                "Sculk logical-server executor rejected admitted detached batch: " + diagnostic,
                exception
            );
        } catch (TimeoutException exception) {
            this.detachedBatchTimeouts.incrementAndGet();
            this.cancelUnfinishedDetachedBatch(futures);
            String diagnostic = this.recordDetachedBatchDiagnostic(
                batchId,
                taskId,
                preparations.size(),
                waitStart,
                "deadline-exceeded"
            );
            this.fail(new IllegalStateException(
                "Sculk logical-server detached batch exceeded its owner-thread deadline: " + diagnostic,
                exception
            ));
            return this.runDetachedBatchFallback(taskId, ownerThreadCapacityFallback);
        } catch (InterruptedException exception) {
            this.cancelUnfinishedDetachedBatch(futures);
            Thread.currentThread().interrupt();
            String diagnostic = this.recordDetachedBatchDiagnostic(
                batchId,
                taskId,
                preparations.size(),
                waitStart,
                "owner-interrupted"
            );
            throw this.recordAndPropagate(
                "Interrupted while waiting for Sculk logical-server detached batch: " + diagnostic,
                exception
            );
        } catch (CancellationException exception) {
            this.cancelUnfinishedDetachedBatch(futures);
            this.recordDetachedBatchDiagnostic(
                batchId,
                taskId,
                preparations.size(),
                waitStart,
                "worker-cancelled"
            );
            this.throwIfFailed();
            throw this.recordAndPropagate(
                "Sculk logical-server detached batch was cancelled while running: " + taskId,
                exception
            );
        } catch (ExecutionException exception) {
            this.cancelUnfinishedDetachedBatch(futures);
            String diagnostic = this.recordDetachedBatchDiagnostic(
                batchId,
                taskId,
                preparations.size(),
                waitStart,
                "worker-failed"
            );
            throw this.recordAndPropagate(
                "Sculk logical-server detached batch failed: " + diagnostic,
                exception.getCause()
            );
        } catch (RuntimeException | Error exception) {
            this.cancelUnfinishedDetachedBatch(futures);
            String diagnostic = this.recordDetachedBatchDiagnostic(
                batchId,
                taskId,
                preparations.size(),
                waitStart,
                "owner-failed"
            );
            throw this.recordAndPropagate(
                "Sculk logical-server detached batch owner path failed: " + diagnostic,
                exception
            );
        } finally {
            int unrepresentedPreparations = preparations.size() - futures.size();
            if (unrepresentedPreparations > 0) {
                this.admissionPermits.release(unrepresentedPreparations);
            }
            long waitNanos = System.nanoTime() - waitStart;
            this.detachedBatchOwnerWaitNanos.addAndGet(waitNanos);
            this.detachedBatchOwnerWaitMaxNanos.accumulateAndGet(waitNanos, Math::max);
        }
    }

    SculkServerTickMetrics tickMetrics() {
        this.requireOwnerThread("tick metrics");
        return this.tickMetrics;
    }

    String tickSummary() {
        this.requireOwnerThread("tick summary");
        long busy = this.preparationNanos.get() + this.detachedBatchWorkerNanos.get();
        long elapsed = System.nanoTime() - this.sessionStartNanos;
        return this.tickMetrics.summary()
            + ",workerBusyNanos=" + busy
            + ",workerUtilisationPercent=" + workerUtilisation(busy, elapsed, this.workerCount)
            + ",activeWorkers=" + this.activeWorkerCount()
            + ",queuedPreparations=" + this.queuedPreparationCount();
    }

    static String workerUtilisation(final long busy, final long elapsed, final int workers) {
        return elapsed == 0 ? "n/a" : String.format(Locale.ROOT, "%.3f", 100.0 * busy / elapsed / workers);
    }

    public int drainOwnerThreadCommits() {
        this.requireOwnerThread("commit drain");
        this.throwIfFailed();
        if (this.state.get() != SculkLogicalServerRuntimeState.RUNNING) {
            return 0;
        }

        int drained = 0;
        long deadline = System.nanoTime() + this.commitBudgetNanos;
        while (drained == 0 || System.nanoTime() < deadline) {
            Runnable commit = this.preparedCommits.remove(this.nextCommitSequence);
            if (commit == null) {
                break;
            }
            this.nextCommitSequence++;
            try {
                commit.run();
            } catch (Throwable exception) {
                throw this.recordAndPropagate(
                    "Sculk logical-server owner-thread commit failed at sequence " + (this.nextCommitSequence - 1L),
                    exception
                );
            } finally {
                this.admissionPermits.release();
            }
            this.committedTasks.incrementAndGet();
            drained++;
        }
        this.throwIfFailed();
        return drained;
    }

    public SculkLogicalServerRuntimeState state() {
        return this.state.get();
    }

    public String component() {
        return this.component;
    }

    public String minecraftVersion() {
        return this.minecraftVersion;
    }

    public Thread ownerThread() {
        return this.ownerThread;
    }

    public int workerCount() {
        return this.workerCount;
    }

    public int maximumInFlightTaskCount() {
        return this.maximumInFlightTasks;
    }

    public int inFlightTaskCount() {
        return this.maximumInFlightTasks - this.admissionPermits.availablePermits();
    }

    public int activeWorkerCount() {
        return this.workers.getActiveCount();
    }

    public int queuedPreparationCount() {
        return this.workers.getQueue().size();
    }

    public int pendingCommitCount() {
        return this.preparedCommits.size();
    }

    boolean canPrepareDetachedBatch(final int taskCount) {
        this.requireOwnerThread("detached batch capacity check");
        if (taskCount < 1) {
            throw new IllegalArgumentException("Detached batch task count must be positive");
        }
        return this.hasImmediateDetachedBatchCapacity(taskCount);
    }

    boolean shouldParallelizeChunkPacketEncoding(final int serializedBytes) {
        this.requireOwnerThread("chunk-packet encoding decision");
        this.throwIfFailed();
        return this.chunkPacketEncodingPolicy.shouldParallelize(serializedBytes);
    }

    void recordChunkPacketEncoding(
        final boolean parallel,
        final long serializedBytes,
        final long elapsedNanos
    ) {
        this.requireOwnerThread("chunk-packet encoding metric publication");
        if (serializedBytes < 1L || elapsedNanos < 0L) {
            throw new IllegalArgumentException("Chunk-packet encoding metrics must be non-negative and non-empty");
        }
        this.chunkPacketEncodingPolicy.record(parallel, serializedBytes, elapsedNanos);
    }

    public long submittedTaskCount() {
        return this.submittedTasks.get();
    }

    public long completedPreparationCount() {
        return this.completedPreparations.get();
    }

    public long committedTaskCount() {
        return this.committedTasks.get();
    }

    public long capacityRejectionCount() {
        return this.capacityRejections.get();
    }

    public long serialFallbackCount() {
        return this.serialFallbacks.get();
    }

    public long cancelledPreparationCount() {
        return this.cancelledPreparations.get();
    }

    public long detachedBatchCount() {
        return this.detachedBatches.get();
    }

    public long detachedBatchTaskCount() {
        return this.detachedBatchTasks.get();
    }

    public long completedDetachedBatchTaskCount() {
        return this.completedDetachedBatchTasks.get();
    }

    public long detachedBatchFallbackCount() {
        return this.detachedBatchFallbacks.get();
    }

    public long detachedBatchOwnerWaitAverageNanos() {
        long batches = this.detachedBatchCount();
        return batches == 0L ? 0L : this.detachedBatchOwnerWaitNanos.get() / batches;
    }

    public long detachedBatchOwnerWaitMaxNanos() {
        return this.detachedBatchOwnerWaitMaxNanos.get();
    }

    public long detachedBatchWorkerAverageNanos() {
        long tasks = this.completedDetachedBatchTaskCount();
        return tasks == 0L ? 0L : this.detachedBatchWorkerNanos.get() / tasks;
    }

    public long detachedBatchWorkerMaxNanos() {
        return this.detachedBatchWorkerMaxNanos.get();
    }

    public long detachedBatchTimeoutCount() {
        return this.detachedBatchTimeouts.get();
    }

    public long detachedBatchCancellationRequestCount() {
        return this.detachedBatchCancellationRequests.get();
    }

    public String lastDetachedBatchDiagnostic() {
        return this.lastDetachedBatchDiagnostic.get();
    }

    public long chunkPrioritySelectionCount() {
        return this.chunkPrioritySelections.get();
    }

    public long chunkPriorityInputPositionCount() {
        return this.chunkPriorityInputPositions.get();
    }

    public long chunkPrioritySelectedPositionCount() {
        return this.chunkPrioritySelectedPositions.get();
    }

    public long chunkPriorityOwnerAverageNanos() {
        long selections = this.chunkPrioritySelectionCount();
        return selections == 0L ? 0L : this.chunkPriorityOwnerNanos.get() / selections;
    }

    public long chunkPriorityOwnerMaxNanos() {
        return this.chunkPriorityOwnerMaxNanos.get();
    }

    public long chunkPacketSerialEncodeCount() {
        return this.chunkPacketEncodingPolicy.metrics().serialAttempts();
    }

    public long chunkPacketParallelEncodeCount() {
        return this.chunkPacketEncodingPolicy.metrics().parallelAttempts();
    }

    public long chunkPacketSerialAverageNanos() {
        SculkAdaptiveParallelPolicy.MetricsSnapshot metrics = this.chunkPacketEncodingPolicy.metrics();
        return average(metrics.serialNanos(), metrics.serialAttempts());
    }

    public long chunkPacketParallelAverageNanos() {
        SculkAdaptiveParallelPolicy.MetricsSnapshot metrics = this.chunkPacketEncodingPolicy.metrics();
        return average(metrics.parallelNanos(), metrics.parallelAttempts());
    }

    public long chunkPacketSerialTotalNanos() {
        return this.chunkPacketEncodingPolicy.metrics().serialNanos();
    }

    public long chunkPacketParallelTotalNanos() {
        return this.chunkPacketEncodingPolicy.metrics().parallelNanos();
    }

    public long chunkPacketSerialBytes() {
        return this.chunkPacketEncodingPolicy.metrics().serialBytes();
    }

    public long chunkPacketParallelBytes() {
        return this.chunkPacketEncodingPolicy.metrics().parallelBytes();
    }

    public String chunkPacketPreferredMode() {
        return this.chunkPacketEncodingPolicy.metrics().mode().name();
    }

    public SculkAdaptiveParallelPolicy.MetricsSnapshot chunkPacketMetricsSnapshot() {
        return this.chunkPacketEncodingPolicy.metrics();
    }

    public RuntimeException firstFailure() {
        return this.firstFailure.get();
    }

    public String summary() {
        return "state=" + this.state()
            + ",workers=" + this.workerCount
            + ",submitted=" + this.submittedTaskCount()
            + ",prepared=" + this.completedPreparationCount()
            + ",committed=" + this.committedTaskCount()
            + ",rejected=" + this.capacityRejectionCount()
            + ",serialFallbacks=" + this.serialFallbackCount()
            + ",cancelled=" + this.cancelledPreparationCount()
            + ",detachedBatches=" + this.detachedBatchCount()
            + ",detachedBatchTasks=" + this.detachedBatchTaskCount()
            + ",detachedBatchTasksCompleted=" + this.completedDetachedBatchTaskCount()
            + ",detachedBatchFallbacks=" + this.detachedBatchFallbackCount()
            + ",detachedBatchTimeouts=" + this.detachedBatchTimeoutCount()
            + ",detachedBatchCancellationRequests=" + this.detachedBatchCancellationRequestCount()
            + ",detachedBatchOwnerWaitAvgNanos=" + this.detachedBatchOwnerWaitAverageNanos()
            + ",detachedBatchOwnerWaitMaxNanos=" + this.detachedBatchOwnerWaitMaxNanos()
            + ",detachedBatchWorkerAvgNanos=" + this.detachedBatchWorkerAverageNanos()
            + ",detachedBatchWorkerMaxNanos=" + this.detachedBatchWorkerMaxNanos()
            + ",lastDetachedBatch={" + this.lastDetachedBatchDiagnostic() + "}"
            + ",chunkPrioritySelections=" + this.chunkPrioritySelectionCount()
            + ",chunkPriorityInputPositions=" + this.chunkPriorityInputPositionCount()
            + ",chunkPrioritySelectedPositions=" + this.chunkPrioritySelectedPositionCount()
            + ",chunkPriorityOwnerAvgNanos=" + this.chunkPriorityOwnerAverageNanos()
            + ",chunkPriorityOwnerMaxNanos=" + this.chunkPriorityOwnerMaxNanos()
            + ",chunkPacketSerialEncodes=" + this.chunkPacketSerialEncodeCount()
            + ",chunkPacketSerialBytes=" + this.chunkPacketSerialBytes()
            + ",chunkPacketSerialNanos=" + this.chunkPacketSerialTotalNanos()
            + ",chunkPacketSerialAvgNanos=" + this.chunkPacketSerialAverageNanos()
            + ",chunkPacketParallelEncodes=" + this.chunkPacketParallelEncodeCount()
            + ",chunkPacketParallelBytes=" + this.chunkPacketParallelBytes()
            + ",chunkPacketParallelNanos=" + this.chunkPacketParallelTotalNanos()
            + ",chunkPacketParallelAvgNanos=" + this.chunkPacketParallelAverageNanos()
            + ",chunkPacketPreferredMode=" + this.chunkPacketPreferredMode()
            + ",chunkPacketIgnoredSamples=" + this.chunkPacketMetricsSnapshot().ignoredSamples()
            + ",chunkPacketClampedOutliers=" + this.chunkPacketMetricsSnapshot().clampedOutliers()
            + ",inFlight=" + this.inFlightTaskCount()
            + ",queued=" + this.queuedPreparationCount()
            + ",pendingCommits=" + this.pendingCommitCount();
    }

    @Override
    public void close() {
        this.requireOwnerThread("shutdown");
        SculkLogicalServerRuntimeState current = this.state.get();
        if (current == SculkLogicalServerRuntimeState.STOPPED) {
            return;
        }
        if (current != SculkLogicalServerRuntimeState.FAILED) {
            this.state.set(SculkLogicalServerRuntimeState.STOPPING);
        }
        this.generation.incrementAndGet();
        this.cancelQueuedPreparations();
        this.discardPreparedCommits();
        try {
            if (!this.workers.awaitTermination(SHUTDOWN_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)) {
                this.fail(new IllegalStateException(
                    "Sculk logical-server workers did not terminate within " + SHUTDOWN_TIMEOUT_MILLIS + " ms"
                ));
                throw this.failureException();
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            this.fail(new IllegalStateException("Interrupted while stopping Sculk logical-server workers", exception));
            throw this.failureException();
        }
        if (this.state.get() != SculkLogicalServerRuntimeState.FAILED) {
            this.state.set(SculkLogicalServerRuntimeState.STOPPED);
        }
    }

    public static boolean cancellationRequested() {
        return Thread.currentThread().isInterrupted();
    }

    static int defaultWorkerCount(final int availableProcessors) {
        return Math.max(1, Math.min(MAXIMUM_WORKERS, availableProcessors - 2));
    }

    static int defaultQueueCapacity(final int workerCount) {
        return Math.max(MINIMUM_QUEUE_CAPACITY, workerCount * QUEUE_SLOTS_PER_WORKER);
    }

    static long defaultDetachedBatchDeadlineNanos() {
        return DEFAULT_DETACHED_BATCH_DEADLINE_NANOS;
    }

    private <T> void prepare(
        final String taskId,
        final long sequence,
        final long taskGeneration,
        final Supplier<? extends T> detachedPreparation,
        final Consumer<? super T> ownerThreadCommit
    ) {
        if (!this.accepts(taskGeneration)) {
            this.cancelledPreparations.incrementAndGet();
            this.admissionPermits.release();
            return;
        }
        long started = System.nanoTime();
        try {
            T prepared = detachedPreparation.get();
            if (!this.accepts(taskGeneration)) {
                this.cancelledPreparations.incrementAndGet();
                this.admissionPermits.release();
                return;
            }
            Runnable commit = () -> ownerThreadCommit.accept(prepared);
            this.preparedCommits.put(sequence, commit);
            if (!this.accepts(taskGeneration)) {
                if (this.preparedCommits.remove(sequence, commit)) {
                    this.cancelledPreparations.incrementAndGet();
                    this.admissionPermits.release();
                }
                return;
            }
            this.completedPreparations.incrementAndGet();
        } catch (CancellationException cancellation) {
            if (this.sessionInvalidated(taskGeneration)) {
                this.cancelledPreparations.incrementAndGet();
                this.admissionPermits.release();
                return;
            }
            this.admissionPermits.release();
            throw this.recordAndPropagate(
                "Sculk logical-server detached preparation failed for task " + taskId,
                cancellation
            );
        } catch (Throwable exception) {
            this.admissionPermits.release();
            throw this.recordAndPropagate(
                "Sculk logical-server detached preparation failed for task " + taskId,
                exception
            );
        } finally {
            this.preparationNanos.addAndGet(System.nanoTime() - started);
        }
    }

    private <T> T prepareBatchValue(
        final String taskId,
        final long batchGeneration,
        final Supplier<T> detachedPreparation
    ) {
        long started = System.nanoTime();
        try {
            if (!this.accepts(batchGeneration)) {
                throw new CancellationException("Sculk logical-server detached batch is no longer current");
            }
            T prepared = Objects.requireNonNull(
                detachedPreparation.get(),
                "Sculk logical-server detached batch preparation returned null"
            );
            if (!this.accepts(batchGeneration)) {
                throw new CancellationException("Sculk logical-server detached batch became stale");
            }
            this.completedDetachedBatchTasks.incrementAndGet();
            return prepared;
        } catch (CancellationException exception) {
            throw exception;
        } catch (RuntimeException | Error exception) {
            this.fail(new IllegalStateException(
                "Sculk logical-server detached batch preparation failed for task " + taskId,
                exception
            ));
            throw exception;
        } finally {
            long elapsed = System.nanoTime() - started;
            this.detachedBatchWorkerNanos.addAndGet(elapsed);
            this.detachedBatchWorkerMaxNanos.accumulateAndGet(elapsed, Math::max);
        }
    }

    void recordChunkPrioritySelection(
        final int inputPositions,
        final int selectedPositions,
        final long ownerNanos
    ) {
        this.requireOwnerThread("chunk-priority metric publication");
        this.chunkPrioritySelections.incrementAndGet();
        this.chunkPriorityInputPositions.addAndGet(inputPositions);
        this.chunkPrioritySelectedPositions.addAndGet(selectedPositions);
        this.chunkPriorityOwnerNanos.addAndGet(ownerNanos);
        this.chunkPriorityOwnerMaxNanos.accumulateAndGet(ownerNanos, Math::max);
    }

    private <T> List<T> runDetachedBatchFallback(
        final String taskId,
        final Supplier<List<T>> ownerThreadCapacityFallback
    ) {
        try {
            List<T> fallback = List.copyOf(ownerThreadCapacityFallback.get());
            this.serialFallbacks.incrementAndGet();
            this.detachedBatchFallbacks.incrementAndGet();
            return fallback;
        } catch (Throwable exception) {
            throw this.recordAndPropagate(
                "Sculk logical-server detached batch fallback failed for task " + taskId,
                exception
            );
        }
    }

    private void cancelUnfinishedDetachedBatch(final List<? extends Future<?>> futures) {
        long cancellationRequests = 0L;
        for (Future<?> future : futures) {
            if (!future.isDone() && future.cancel(true)) {
                cancellationRequests++;
            }
        }
        this.detachedBatchCancellationRequests.addAndGet(cancellationRequests);
    }

    private String recordDetachedBatchDiagnostic(
        final long batchId,
        final String taskId,
        final int taskCount,
        final long startedNanos,
        final String reason
    ) {
        String diagnostic = "batchId=" + batchId
            + ",taskId=" + taskId
            + ",taskCount=" + taskCount
            + ",elapsedNanos=" + (System.nanoTime() - startedNanos)
            + ",reason=" + reason;
        this.lastDetachedBatchDiagnostic.set(diagnostic);
        SculkLogicalServerDiagnostics.warningRateLimited(
            "LOGICAL_SERVER_BATCH_FALLBACK",
            this.component,
            this.minecraftVersion,
            this.runtimeTarget(),
            this.ownerThread.getName(),
            "Detached batch did not complete on the parallel lane",
            null,
            "batchId",
            Long.toString(batchId),
            "taskId",
            taskId,
            "taskCount",
            Integer.toString(taskCount),
            "elapsedNanos",
            Long.toString(System.nanoTime() - startedNanos),
            "reason",
            reason
        );
        return diagnostic;
    }

    private String runtimeTarget() {
        if ("dedicated-logical-server".equals(this.component)) {
            return "server";
        }
        if ("integrated-logical-server".equals(this.component)) {
            return "client";
        }
        return "internal";
    }

    private boolean hasImmediateDetachedBatchCapacity(final int taskCount) {
        return this.state.get() == SculkLogicalServerRuntimeState.RUNNING
            && taskCount <= this.workerCount
            && this.workers.getQueue().isEmpty()
            && this.workers.getActiveCount() + taskCount <= this.workerCount
            && this.admissionPermits.availablePermits() >= taskCount;
    }

    private boolean accepts(final long taskGeneration) {
        return this.state.get() == SculkLogicalServerRuntimeState.RUNNING
            && this.generation.get() == taskGeneration
            && !Thread.currentThread().isInterrupted();
    }

    private boolean sessionInvalidated(final long taskGeneration) {
        return this.state.get() != SculkLogicalServerRuntimeState.RUNNING
            || this.generation.get() != taskGeneration;
    }

    private ThreadFactory workerThreadFactory() {
        AtomicInteger sequence = new AtomicInteger();
        String prefix = "Sculk " + this.component + " Worker ";
        return task -> {
            Thread thread = Thread.ofPlatform()
                .name(prefix + sequence.incrementAndGet())
                .daemon(true)
                .unstarted(task);
            thread.setUncaughtExceptionHandler((ignored, failure) -> this.fail(
                new IllegalStateException("Uncaught Sculk logical-server worker failure", failure)
            ));
            return thread;
        };
    }

    private void requireOwnerThread(final String operation) {
        if (Thread.currentThread() == this.ownerThread) {
            return;
        }
        IllegalStateException failure = new IllegalStateException(
            "Sculk logical-server " + operation + " must run on owner thread "
                + this.ownerThread.getName() + ", not " + Thread.currentThread().getName()
        );
        this.fail(failure);
        throw failure;
    }

    private void fail(final RuntimeException failure) {
        if (this.firstFailure.compareAndSet(null, failure)) {
            this.state.set(SculkLogicalServerRuntimeState.FAILED);
            this.generation.incrementAndGet();
            this.cancelQueuedPreparations();
            this.discardPreparedCommits();
        }
    }

    private RuntimeException recordAndPropagate(
        final String message,
        final Throwable failure
    ) {
        IllegalStateException contextualFailure = new IllegalStateException(message, failure);
        this.fail(contextualFailure);
        if (failure instanceof Error error) {
            throw error;
        }
        if (failure instanceof RuntimeException runtimeException) {
            return runtimeException;
        }
        return contextualFailure;
    }

    private void cancelQueuedPreparations() {
        List<Runnable> queued = this.workers.shutdownNow();
        int cancelled = queued.size();
        for (Runnable task : queued) {
            if (task instanceof AdmissionManagedTask managedTask) {
                managedTask.cancelBeforeStart();
            } else {
                this.admissionPermits.release();
            }
        }
        if (cancelled > 0) {
            this.cancelledPreparations.addAndGet(cancelled);
        }
    }

    private void discardPreparedCommits() {
        int discarded = 0;
        while (this.preparedCommits.pollFirstEntry() != null) {
            discarded++;
        }
        if (discarded > 0) {
            this.cancelledPreparations.addAndGet(discarded);
            this.admissionPermits.release(discarded);
        }
    }

    private void throwIfFailed() {
        if (this.state.get() == SculkLogicalServerRuntimeState.FAILED) {
            throw this.failureException();
        }
    }

    private IllegalStateException failureException() {
        RuntimeException failure = this.firstFailure.get();
        return new IllegalStateException("Sculk logical-server parallel runtime failed", failure);
    }

    private static String requireNonBlank(final String value, final String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Sculk logical-server " + name + " must not be blank");
        }
        return value;
    }

    private static long average(final long total, final long count) {
        return count == 0L ? 0L : total / count;
    }

    private interface AdmissionManagedTask {
        void cancelBeforeStart();
    }

    private final class AdmissionFutureTask<T> extends FutureTask<T> implements AdmissionManagedTask {
        private final AtomicBoolean admissionReleased = new AtomicBoolean();

        private AdmissionFutureTask(final Supplier<T> preparation) {
            super(preparation::get);
        }

        // FutureTask can wake get() callers before done() runs. Return capacity
        // before publishing a result or failure, even if cancellation races us.
        @Override
        protected void set(final T value) {
            this.releaseAdmission();
            super.set(value);
        }

        @Override
        protected void setException(final Throwable failure) {
            this.releaseAdmission();
            super.setException(failure);
        }

        @Override
        protected void done() {
            if (this.isCancelled()) {
                this.releaseAdmission();
            }
        }

        @Override
        public void cancelBeforeStart() {
            this.cancel(false);
            this.releaseAdmission();
        }

        private void releaseAdmission() {
            if (this.admissionReleased.compareAndSet(false, true)) {
                SculkLogicalServerParallelRuntime.this.admissionPermits.release();
            }
        }
    }
}
