package io.sculk.overlay.logicalserver.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Tag("unit")
@Timeout(value = 10, unit = TimeUnit.SECONDS)
final class SculkLogicalServerParallelRuntimeJUnitTest {
    @Test
    void workerTimeIncludesBothBatchesAndIndividualPreparations() {
        var runtime = runtime("worker-time", 1, 4, Duration.ofSeconds(2).toNanos());
        long batchTime;
        try {
            List<Integer> results = runtime.prepareDetachedBatch("batch", List.of(() -> {
                long start = System.nanoTime();
                await(() -> System.nanoTime() != start);
                return 1;
            }), List::of);
            assertEquals(List.of(1), results);
            batchTime = runtime.detachedBatchWorkerAverageNanos();
            assertTrue(batchTime > 0);
            assertTrue(runtime.tickSummary().contains("workerBusyNanos=" + batchTime + ","));
            runtime.submitDetached("single", () -> {
                long start = System.nanoTime();
                await(() -> System.nanoTime() != start);
                return 2;
            }, ignored -> { }, () -> { });
            await(() -> runtime.completedPreparationCount() == 1L);
        } finally {
            runtime.close();
        }
        assertFalse(runtime.tickSummary().contains("workerBusyNanos=" + batchTime + ","));
    }

    @Test
    void preparesOffThreadAndCommitsOnOwnerThread() {
        Thread ownerThread = Thread.currentThread();
        AtomicReference<Thread> preparationThread = new AtomicReference<>();
        AtomicReference<Thread> commitThread = new AtomicReference<>();
        SculkLogicalServerParallelRuntime runtime = runtime("commit-owner", 2, 8);
        try {
            assertEquals(
                SculkLogicalServerWorkDisposition.ACCEPTED,
                runtime.submitDetached(
                    "prepare-one",
                    () -> {
                        preparationThread.set(Thread.currentThread());
                        return 42;
                    },
                    ignored -> commitThread.set(Thread.currentThread()),
                    () -> { }
                )
            );

            await(() -> runtime.completedPreparationCount() == 1L);
            assertEquals(1, runtime.drainOwnerThreadCommits());
            assertNotNull(preparationThread.get());
            assertNotSame(ownerThread, preparationThread.get());
            assertEquals(ownerThread, commitThread.get());
            assertEquals(1L, runtime.committedTaskCount());
        } finally {
            runtime.close();
        }
    }

    @Test
    void commitsInSubmissionOrderRatherThanWorkerCompletionOrder() {
        CountDownLatch firstMayFinish = new CountDownLatch(1);
        List<String> commits = new ArrayList<>();
        SculkLogicalServerParallelRuntime runtime = runtime("stable-order", 2, 8);
        try {
            runtime.submitDetached(
                "first",
                () -> {
                    awaitLatch(firstMayFinish);
                    return "first";
                },
                commits::add,
                () -> commits.add("first-fallback")
            );
            runtime.submitDetached(
                "second",
                () -> "second",
                commits::add,
                () -> commits.add("second-fallback")
            );

            await(() -> runtime.completedPreparationCount() == 1L);
            assertEquals(0, runtime.drainOwnerThreadCommits());
            firstMayFinish.countDown();
            await(() -> runtime.completedPreparationCount() == 2L);
            assertEquals(2, runtime.drainOwnerThreadCommits());
            assertEquals(List.of("first", "second"), commits);
        } finally {
            firstMayFinish.countDown();
            runtime.close();
        }
    }

    @Test
    void capacityFallbackRunsSynchronouslyWithoutGrowingPendingResults() {
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch firstMayFinish = new CountDownLatch(1);
        List<String> commits = new ArrayList<>();
        SculkLogicalServerParallelRuntime runtime = runtime("capacity", 1, 1);
        try {
            runtime.submitDetached(
                "first",
                () -> {
                    firstStarted.countDown();
                    awaitLatch(firstMayFinish);
                    return "first";
                },
                commits::add,
                () -> commits.add("first-fallback")
            );
            awaitLatch(firstStarted);
            runtime.submitDetached(
                "second",
                () -> "second",
                commits::add,
                () -> commits.add("second-fallback")
            );
            assertEquals(
                SculkLogicalServerWorkDisposition.CAPACITY_REJECTED,
                runtime.submitDetached(
                    "third",
                    () -> "third",
                    commits::add,
                    () -> commits.add("third-fallback")
                )
            );
            assertEquals(List.of("third-fallback"), commits);
            assertEquals(2, runtime.inFlightTaskCount());

            firstMayFinish.countDown();
            await(() -> runtime.completedPreparationCount() == 2L);
            assertEquals(2, runtime.drainOwnerThreadCommits());
            assertEquals(List.of("third-fallback", "first", "second"), commits);
            assertEquals(1L, runtime.capacityRejectionCount());
            assertEquals(1L, runtime.serialFallbackCount());
            assertEquals(0, runtime.inFlightTaskCount());
        } finally {
            firstMayFinish.countDown();
            runtime.close();
        }
    }

    @Test
    void delayedOwnerDrainKeepsPreparedResultsWithinTheSharedAdmissionBudget() {
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        List<String> committed = new ArrayList<>();
        SculkLogicalServerParallelRuntime runtime = runtime("prepared-budget", 1, 2);
        try {
            runtime.submitDetached(
                "first",
                () -> {
                    firstStarted.countDown();
                    awaitLatch(releaseFirst);
                    return "first";
                },
                committed::add,
                () -> committed.add("first-fallback")
            );
            awaitLatch(firstStarted);
            runtime.submitDetached("second", () -> "second", committed::add, () -> { });
            runtime.submitDetached("third", () -> "third", committed::add, () -> { });
            assertEquals(
                SculkLogicalServerWorkDisposition.CAPACITY_REJECTED,
                runtime.submitDetached("rejected", () -> "rejected", committed::add, () -> committed.add("fallback"))
            );

            releaseFirst.countDown();
            await(() -> runtime.completedPreparationCount() == 3L);
            assertEquals(3, runtime.pendingCommitCount());
            assertEquals(3, runtime.inFlightTaskCount());
            assertEquals(3, runtime.maximumInFlightTaskCount());
            assertEquals(List.of("fallback"), committed);

            assertEquals(3, runtime.drainOwnerThreadCommits());
            assertEquals(List.of("fallback", "first", "second", "third"), committed);
            assertEquals(0, runtime.inFlightTaskCount());
        } finally {
            releaseFirst.countDown();
            runtime.close();
        }
    }

    @Test
    void detachedBatchPreparesOffThreadAndReturnsInSubmissionOrder() {
        Thread ownerThread = Thread.currentThread();
        AtomicReference<Thread> firstThread = new AtomicReference<>();
        AtomicReference<Thread> secondThread = new AtomicReference<>();
        SculkLogicalServerParallelRuntime runtime = runtime("detached-batch", 2, 4);
        try {
            List<Integer> results = runtime.prepareDetachedBatch(
                "ordered-batch",
                List.of(
                    () -> {
                        firstThread.set(Thread.currentThread());
                        return 10;
                    },
                    () -> {
                        secondThread.set(Thread.currentThread());
                        return 20;
                    }
                ),
                () -> List.of(-1)
            );

            assertEquals(List.of(10, 20), results);
            assertNotNull(firstThread.get());
            assertNotNull(secondThread.get());
            assertNotSame(ownerThread, firstThread.get());
            assertNotSame(ownerThread, secondThread.get());
            assertEquals(1L, runtime.detachedBatchCount());
            assertEquals(2L, runtime.detachedBatchTaskCount());
            assertEquals(2L, runtime.completedDetachedBatchTaskCount());
            assertEquals(0L, runtime.detachedBatchFallbackCount());
            assertEquals(0, runtime.inFlightTaskCount());
        } finally {
            runtime.close();
        }
    }

    @Test
    void completedBatchesReturnTheirPermitsBeforeTheOwnerResumes() {
        SculkLogicalServerParallelRuntime runtime =
            runtime("batch-admission", 2, 4, Duration.ofSeconds(1).toNanos());
        try {
            for (int attempt = 0; attempt < 2_000; attempt++) {
                await(() -> runtime.canPrepareDetachedBatch(1));
                List<Integer> result = runtime.prepareDetachedBatch(
                    "quick-batch",
                    List.of(() -> 42),
                    () -> List.of(-1)
                );
                assertEquals(0, runtime.inFlightTaskCount());
                assertEquals(List.of(42), result);
            }
        } finally {
            runtime.close();
        }
    }

    @Test
    void detachedBatchDeadlineCancelsTheWorkerAndUsesOnlyTheCompleteOwnerFallback() throws Exception {
        Thread ownerThread = Thread.currentThread();
        CountDownLatch workerStarted = new CountDownLatch(1);
        CountDownLatch workerInterrupted = new CountDownLatch(1);
        CountDownLatch testFinished = new CountDownLatch(1);
        AtomicInteger fallbackCalls = new AtomicInteger();
        Thread watchdog = Thread.ofPlatform().start(() -> {
            awaitLatch(workerStarted);
            try {
                if (!testFinished.await(2L, TimeUnit.SECONDS)) {
                    ownerThread.interrupt();
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        });
        SculkLogicalServerParallelRuntime runtime = runtime("detached-batch-deadline", 1, 2);
        long started = System.nanoTime();
        try {
            List<Integer> result = runtime.prepareDetachedBatch(
                "never-finishes",
                List.of(() -> {
                    workerStarted.countDown();
                    try {
                        new CountDownLatch(1).await();
                        throw new AssertionError("Unreachable blocking-worker continuation");
                    } catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                        workerInterrupted.countDown();
                        throw new CancellationException("cancelled by detached-batch deadline");
                    }
                }),
                () -> {
                    fallbackCalls.incrementAndGet();
                    return List.of(99);
                }
            );

            assertEquals(List.of(99), result);
            assertTrue(System.nanoTime() - started < Duration.ofSeconds(1).toNanos());
            assertTrue(workerInterrupted.await(1L, TimeUnit.SECONDS));
            assertEquals(1, fallbackCalls.get());
            assertEquals(SculkLogicalServerRuntimeState.FAILED, runtime.state());
            await(() -> runtime.inFlightTaskCount() == 0);
            assertTrue(runtime.summary().contains("detachedBatchTimeouts=1"));
            assertTrue(runtime.summary().contains("reason=deadline-exceeded"));
        } finally {
            testFinished.countDown();
            watchdog.join();
            Thread.interrupted();
            runtime.close();
        }
    }

    @Test
    void detachedBatchDeadlineCancelsAllFuturesWithoutWaitingForLateWorkerCompletion() throws Exception {
        CountDownLatch workersStarted = new CountDownLatch(2);
        CountDownLatch firstInterrupted = new CountDownLatch(1);
        CountDownLatch lateWorkerInterrupted = new CountDownLatch(1);
        CountDownLatch lateWorkerMayFinish = new CountDownLatch(1);
        CountDownLatch lateWorkerFinished = new CountDownLatch(1);
        AtomicLong lateWorkerFinishedNanos = new AtomicLong();
        long deadlineNanos = Duration.ofMillis(200).toNanos();
        SculkLogicalServerParallelRuntime runtime = runtime(
            "detached-batch-late-worker",
            2,
            4,
            deadlineNanos
        );
        Thread lateWorkerRelease = Thread.ofPlatform().start(() -> {
            awaitLatch(workersStarted);
            try {
                Thread.sleep(350L);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            } finally {
                lateWorkerMayFinish.countDown();
            }
        });
        long started = System.nanoTime();
        try {
            List<Integer> result = runtime.prepareDetachedBatch(
                "late-worker",
                List.of(
                    () -> {
                        workersStarted.countDown();
                        try {
                            new CountDownLatch(1).await();
                            throw new AssertionError("Unreachable blocking-worker continuation");
                        } catch (InterruptedException exception) {
                            Thread.currentThread().interrupt();
                            firstInterrupted.countDown();
                            throw new CancellationException("cancelled first worker");
                        }
                    },
                    () -> {
                        workersStarted.countDown();
                        boolean interrupted = false;
                        while (true) {
                            try {
                                lateWorkerMayFinish.await();
                                break;
                            } catch (InterruptedException exception) {
                                interrupted = true;
                                lateWorkerInterrupted.countDown();
                            }
                        }
                        if (interrupted) {
                            Thread.currentThread().interrupt();
                        }
                        lateWorkerFinishedNanos.set(System.nanoTime());
                        lateWorkerFinished.countDown();
                        return 2;
                    }
                ),
                () -> List.of(10, 20)
            );

            assertEquals(List.of(10, 20), result);
            assertTrue(System.nanoTime() - started < Duration.ofMillis(325).toNanos());
            assertTrue(firstInterrupted.await(1L, TimeUnit.SECONDS));
            assertTrue(lateWorkerInterrupted.await(1L, TimeUnit.SECONDS));
            assertEquals(2L, runtime.detachedBatchCancellationRequestCount());
            assertEquals(0, runtime.inFlightTaskCount());
            assertEquals(0L, runtime.completedDetachedBatchTaskCount());
            assertEquals(SculkLogicalServerRuntimeState.FAILED, runtime.state());
            assertTrue(lateWorkerFinished.await(1L, TimeUnit.SECONDS));
            assertTrue(lateWorkerFinishedNanos.get() - started > deadlineNanos);
        } finally {
            lateWorkerMayFinish.countDown();
            lateWorkerRelease.join();
            runtime.close();
        }
    }

    @Test
    void ownerInterruptionCancelsTheWholeBatchAndPreservesInterruptStatus() throws Exception {
        Thread ownerThread = Thread.currentThread();
        CountDownLatch workersStarted = new CountDownLatch(2);
        CountDownLatch workersInterrupted = new CountDownLatch(2);
        SculkLogicalServerParallelRuntime runtime = runtime(
            "detached-batch-owner-interrupt",
            2,
            4,
            Duration.ofSeconds(5).toNanos()
        );
        Thread interrupter = Thread.ofPlatform().start(() -> {
            awaitLatch(workersStarted);
            ownerThread.interrupt();
        });
        try {
            IllegalStateException failure = assertThrows(
                IllegalStateException.class,
                () -> runtime.prepareDetachedBatch(
                    "owner-interrupted",
                    List.of(
                        () -> waitForBatchCancellation(workersStarted, workersInterrupted),
                        () -> waitForBatchCancellation(workersStarted, workersInterrupted)
                    ),
                    () -> List.of(10, 20)
                )
            );

            assertTrue(failure.getMessage().contains("owner-interrupted"));
            assertTrue(Thread.currentThread().isInterrupted());
            Thread.interrupted();
            assertTrue(workersInterrupted.await(1L, TimeUnit.SECONDS));
            assertEquals(2L, runtime.detachedBatchCancellationRequestCount());
            assertEquals(0, runtime.inFlightTaskCount());
            assertEquals(0L, runtime.detachedBatchFallbackCount());
            assertEquals(SculkLogicalServerRuntimeState.FAILED, runtime.state());
            assertTrue(runtime.lastDetachedBatchDiagnostic().contains("reason=owner-interrupted"));
        } finally {
            Thread.interrupted();
            interrupter.join();
            runtime.close();
        }
    }

    @Test
    void defaultDetachedBatchDeadlineIsOneNominalServerTick() {
        assertEquals(
            Duration.ofMillis(50).toNanos(),
            SculkLogicalServerParallelRuntime.defaultDetachedBatchDeadlineNanos()
        );
    }

    @Test
    void detachedBatchCapacityPressureUsesOwnerFallbackWithoutQueueGrowth() {
        CountDownLatch running = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        SculkLogicalServerParallelRuntime runtime = runtime("detached-batch-pressure", 1, 1);
        try {
            runtime.submitDetached(
                "running",
                () -> {
                    running.countDown();
                    awaitLatch(release);
                    return 1;
                },
                ignored -> { },
                () -> { }
            );
            awaitLatch(running);
            runtime.submitDetached("queued", () -> 2, ignored -> { }, () -> { });

            assertEquals(
                List.of(99),
                runtime.prepareDetachedBatch(
                    "fallback-batch",
                    List.of(() -> 3, () -> 4),
                    () -> List.of(99)
                )
            );
            assertEquals(1L, runtime.detachedBatchFallbackCount());
            assertEquals(1L, runtime.capacityRejectionCount());
            assertEquals(1L, runtime.serialFallbackCount());
            assertEquals(2, runtime.inFlightTaskCount());

            release.countDown();
            await(() -> runtime.completedPreparationCount() == 2L);
            assertEquals(2, runtime.drainOwnerThreadCommits());
        } finally {
            release.countDown();
            runtime.close();
        }
    }

    @Test
    void detachedBarrierDoesNotQueueBehindBusyWorkers() {
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch secondStarted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        SculkLogicalServerParallelRuntime runtime = runtime("detached-barrier-admission", 2, 4);
        try {
            runtime.submitDetached(
                "first-running",
                () -> {
                    firstStarted.countDown();
                    awaitLatch(release);
                    return 1;
                },
                ignored -> { },
                () -> { }
            );
            runtime.submitDetached(
                "second-running",
                () -> {
                    secondStarted.countDown();
                    awaitLatch(release);
                    return 2;
                },
                ignored -> { },
                () -> { }
            );
            awaitLatch(firstStarted);
            awaitLatch(secondStarted);

            assertFalse(runtime.canPrepareDetachedBatch(1));
            assertEquals(
                List.of(99),
                runtime.prepareDetachedBatch(
                    "must-not-queue",
                    List.of(() -> 3),
                    () -> List.of(99)
                )
            );
            assertEquals(1L, runtime.detachedBatchFallbackCount());
            assertEquals(2, runtime.inFlightTaskCount());
        } finally {
            release.countDown();
            await(() -> runtime.completedPreparationCount() == 2L);
            runtime.drainOwnerThreadCommits();
            runtime.close();
        }
    }

    @Test
    void shutdownCancelsDetachedWorkAndLeavesNoWorkerThread() {
        String component = "shutdown-leak-check";
        CountDownLatch started = new CountDownLatch(1);
        SculkLogicalServerParallelRuntime runtime = runtime(component, 1, 2);
        runtime.submitDetached(
            "blocking",
            () -> {
                started.countDown();
                while (!SculkLogicalServerParallelRuntime.cancellationRequested()) {
                    try {
                        Thread.sleep(10L);
                    } catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                    }
                }
                return "cancelled";
            },
            ignored -> { },
            () -> { }
        );
        awaitLatch(started);

        runtime.close();

        assertEquals(SculkLogicalServerRuntimeState.STOPPED, runtime.state());
        assertEquals(0, runtime.pendingCommitCount());
        assertEquals(0, runtime.inFlightTaskCount());
        await(() -> liveWorkerCount(component) == 0L);
    }

    @Test
    void shutdownTreatsAnInterruptedPreparationAsCancellation() {
        String component = "shutdown-interrupted-preparation";
        CountDownLatch started = new CountDownLatch(1);
        SculkLogicalServerParallelRuntime runtime = runtime(component, 1, 2);
        runtime.submitDetached(
            "interruptible",
            () -> {
                started.countDown();
                try {
                    new CountDownLatch(1).await();
                    throw new AssertionError("Unreachable interrupted-preparation continuation");
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new CancellationException("interrupted during shutdown");
                }
            },
            ignored -> { },
            () -> { }
        );
        awaitLatch(started);

        runtime.close();

        assertEquals(SculkLogicalServerRuntimeState.STOPPED, runtime.state());
        assertEquals(1L, runtime.cancelledPreparationCount());
        assertEquals(0, runtime.inFlightTaskCount());
        assertEquals(0, runtime.pendingCommitCount());
        await(() -> liveWorkerCount(component) == 0L);
    }

    @Test
    void workerDefectRacingWithShutdownRemainsTheRuntimeFailure() {
        String component = "shutdown-defect-race";
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch shutdownObserved = new CountDownLatch(1);
        CountDownLatch allowDefect = new CountDownLatch(1);
        SculkLogicalServerParallelRuntime runtime = runtime(component, 1, 2);
        Thread releaser = Thread.ofPlatform().start(() -> {
            awaitLatch(shutdownObserved);
            allowDefect.countDown();
        });
        try {
            runtime.submitDetached(
                "defective",
                () -> {
                    started.countDown();
                    while (!SculkLogicalServerParallelRuntime.cancellationRequested()) {
                        Thread.onSpinWait();
                    }
                    shutdownObserved.countDown();
                    while (allowDefect.getCount() != 0L) {
                        Thread.onSpinWait();
                    }
                    throw new IllegalArgumentException("genuine shutdown-race defect");
                },
                ignored -> { },
                () -> { }
            );
            awaitLatch(started);

            runtime.close();

            assertEquals(SculkLogicalServerRuntimeState.FAILED, runtime.state());
            assertNotNull(runtime.firstFailure());
            assertTrue(runtime.firstFailure().getCause() instanceof IllegalArgumentException);
            assertEquals("genuine shutdown-race defect", runtime.firstFailure().getCause().getMessage());
            assertEquals(0, runtime.inFlightTaskCount());
            await(() -> liveWorkerCount(component) == 0L);
        } finally {
            allowDefect.countDown();
            try {
                releaser.join();
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while joining shutdown-defect releaser", exception);
            }
            runtime.close();
        }
    }

    @Test
    void wrongThreadCommitAttemptFailsBeforeRunningACommit() throws Exception {
        AtomicReference<Throwable> observed = new AtomicReference<>();
        SculkLogicalServerParallelRuntime runtime = runtime("wrong-owner", 1, 2);
        Thread thread = Thread.ofPlatform().start(() -> {
            try {
                runtime.drainOwnerThreadCommits();
            } catch (Throwable exception) {
                observed.set(exception);
            }
        });
        thread.join();

        assertTrue(observed.get() instanceof IllegalStateException);
        assertEquals(SculkLogicalServerRuntimeState.FAILED, runtime.state());
        assertNotNull(runtime.firstFailure());
        runtime.close();
    }

    @Test
    void preparationFailureIsDistinctFromCapacityPressure() {
        SculkLogicalServerParallelRuntime runtime = runtime("preparation-failure", 1, 2);
        try {
            runtime.submitDetached(
                "broken-task",
                () -> {
                    throw new IllegalArgumentException("fixture failure");
                },
                ignored -> { },
                () -> { }
            );

            await(() -> runtime.state() == SculkLogicalServerRuntimeState.FAILED);
            IllegalStateException failure = assertThrows(
                IllegalStateException.class,
                runtime::drainOwnerThreadCommits
            );
            assertTrue(failure.getCause().getMessage().contains("broken-task"));
            assertEquals(0L, runtime.capacityRejectionCount());
        } finally {
            runtime.close();
        }
    }

    @Test
    void workerErrorFailsRuntimeWithoutLeakingAdmissionPermit() {
        SculkLogicalServerParallelRuntime runtime = runtime("worker-error", 1, 2);
        try {
            runtime.submitDetached(
                "error-task",
                () -> {
                    throw new AssertionError("fixture error");
                },
                ignored -> { },
                () -> { }
            );

            await(() -> runtime.state() == SculkLogicalServerRuntimeState.FAILED);
            assertEquals(0, runtime.inFlightTaskCount());
            assertTrue(runtime.firstFailure().getCause() instanceof AssertionError);
        } finally {
            runtime.close();
        }
    }

    @Test
    void ownerCommitFailureDiscardsLaterPreparedResultsAndReleasesEveryPermit() {
        SculkLogicalServerParallelRuntime runtime = runtime("commit-failure", 2, 2);
        try {
            runtime.submitDetached(
                "first",
                () -> "first",
                ignored -> {
                    throw new IllegalArgumentException("fixture commit failure");
                },
                () -> { }
            );
            runtime.submitDetached("second", () -> "second", ignored -> { }, () -> { });
            await(() -> runtime.completedPreparationCount() == 2L);

            IllegalArgumentException failure = assertThrows(
                IllegalArgumentException.class,
                runtime::drainOwnerThreadCommits
            );

            assertEquals("fixture commit failure", failure.getMessage());
            assertEquals(SculkLogicalServerRuntimeState.FAILED, runtime.state());
            assertEquals(0, runtime.pendingCommitCount());
            assertEquals(0, runtime.inFlightTaskCount());
        } finally {
            runtime.close();
        }
    }

    @Test
    void fatalErrorsFromSynchronousFallbackAndCommitAreNotWrapped() {
        LinkageError fallbackError = new LinkageError("fallback linkage");
        SculkLogicalServerParallelRuntime fallbackRuntime = runtime(
            "fatal-fallback",
            1,
            2
        );
        try {
            LinkageError propagated = assertThrows(
                LinkageError.class,
                () -> fallbackRuntime.prepareDetachedBatch(
                    "fatal-fallback",
                    List.of(() -> 1, () -> 2),
                    () -> {
                        throw fallbackError;
                    }
                )
            );
            assertTrue(propagated == fallbackError);
        } finally {
            fallbackRuntime.close();
        }

        OutOfMemoryError commitError = new OutOfMemoryError("commit OOM");
        SculkLogicalServerParallelRuntime commitRuntime = runtime("fatal-commit", 1, 2);
        try {
            commitRuntime.submitDetached(
                "fatal-commit",
                () -> 1,
                ignored -> {
                    throw commitError;
                },
                () -> { }
            );
            await(() -> commitRuntime.completedPreparationCount() == 1L);

            OutOfMemoryError propagated = assertThrows(
                OutOfMemoryError.class,
                commitRuntime::drainOwnerThreadCommits
            );
            assertTrue(propagated == commitError);
        } finally {
            commitRuntime.close();
        }
    }

    @Test
    void fatalErrorFromDetachedBatchWorkerReachesTheOwnerUnwrapped() {
        LinkageError workerError = new LinkageError("batch linkage");
        SculkLogicalServerParallelRuntime runtime = runtime("fatal-batch", 2, 4);
        try {
            LinkageError propagated = assertThrows(
                LinkageError.class,
                () -> runtime.prepareDetachedBatch(
                    "fatal-batch",
                    List.of(
                        () -> {
                            throw workerError;
                        },
                        () -> 2
                    ),
                    () -> List.of(1, 2)
                )
            );
            assertTrue(propagated == workerError);
        } finally {
            runtime.close();
        }
    }

    @Test
    void ownerCommitMayStopItsSessionWithoutDeadlock() {
        SculkLogicalServerParallelRuntimeManager manager =
            new SculkLogicalServerParallelRuntimeManager("reentrant-stop");
        SculkLogicalServerParallelRuntime runtime = manager.startSession("26.2");
        runtime.submitDetached(
            "stop-from-commit",
            () -> "prepared",
            ignored -> manager.stopSession(),
            () -> { }
        );

        await(() -> runtime.completedPreparationCount() == 1L);
        assertEquals(1, runtime.drainOwnerThreadCommits());
        assertEquals(SculkLogicalServerRuntimeState.STOPPED, runtime.state());
        assertEquals(0, runtime.inFlightTaskCount());
        assertEquals(null, manager.activeRuntime());
    }

    @Test
    void managerCreatesASeparateRuntimeForEachServerSession() {
        SculkLogicalServerParallelRuntimeManager manager =
            new SculkLogicalServerParallelRuntimeManager("session-manager");
        SculkLogicalServerParallelRuntime first = manager.startSession("26.2");
        assertEquals(first, manager.startSession("26.2"));
        manager.stopSession();
        SculkLogicalServerParallelRuntime second = manager.startSession("26.2");
        try {
            assertNotSame(first, second);
            assertEquals(SculkLogicalServerRuntimeState.STOPPED, first.state());
            assertEquals(SculkLogicalServerRuntimeState.RUNNING, second.state());
        } finally {
            manager.stopSession();
        }
    }

    @Test
    void failedStopRetainsTheSessionUntilTheOwnerCompletesShutdown() throws Exception {
        var manager = new SculkLogicalServerParallelRuntimeManager("failed-stop-retention");
        var runtime = manager.startSession("26.2");
        var failure = new AtomicReference<Throwable>();
        try {
            Thread other = Thread.ofPlatform().start(() -> {
                try {
                    manager.stopSession();
                } catch (Throwable exception) {
                    failure.set(exception);
                }
            });
            other.join();

            assertTrue(failure.get() instanceof IllegalStateException);
            assertEquals(runtime, manager.activeRuntime());
            assertThrows(IllegalStateException.class, () -> manager.startSession("26.2"));
            var competing = new SculkLogicalServerParallelRuntimeManager("competing-session");
            try {
                assertThrows(IllegalStateException.class, () -> competing.startSession("26.2"));
            } finally {
                competing.stopSession();
            }

            manager.stopSession();
            assertEquals(null, manager.activeRuntime());
            assertNotSame(runtime, manager.startSession("26.2"));
        } finally {
            manager.stopSession();
            runtime.close();
        }
    }

    @Test
    void managerRegistryExposesOnlyTheCurrentOwnerSession() throws Exception {
        SculkLogicalServerParallelRuntimeManager manager =
            new SculkLogicalServerParallelRuntimeManager("owner-registry");
        SculkLogicalServerParallelRuntime runtime = manager.startSession("26.2");
        try {
            assertEquals(runtime, SculkLogicalServerParallelRuntimeManager.activeRuntimeForCurrentThread());
            AtomicReference<SculkLogicalServerParallelRuntime> otherThreadRuntime = new AtomicReference<>();
            Thread other = Thread.ofPlatform().start(() -> otherThreadRuntime.set(
                SculkLogicalServerParallelRuntimeManager.activeRuntimeForCurrentThread()
            ));
            other.join();
            assertEquals(null, otherThreadRuntime.get());
        } finally {
            manager.stopSession();
        }
        assertEquals(null, SculkLogicalServerParallelRuntimeManager.activeRuntimeForCurrentThread());
    }

    @Test
    void repeatedServerSessionsLeaveNoWorkerThreads() {
        String component = "repeated-session-leak-check";
        SculkLogicalServerParallelRuntimeManager manager =
            new SculkLogicalServerParallelRuntimeManager(component);

        for (int session = 0; session < 20; session++) {
            SculkLogicalServerParallelRuntime runtime = manager.startSession("26.2");
            runtime.submitDetached(
                "session-" + session,
                () -> "prepared",
                ignored -> { },
                () -> { }
            );
            await(() -> runtime.completedPreparationCount() == 1L);
            assertEquals(1, manager.drainOwnerThreadCommits());
            manager.stopSession();
            assertEquals(SculkLogicalServerRuntimeState.STOPPED, runtime.state());
        }

        await(() -> liveWorkerCount(component) == 0L);
    }

    @Test
    void repeatedParallelCompletionAlwaysCommitsInStableOrder() {
        List<Integer> commits = new ArrayList<>();
        SculkLogicalServerParallelRuntime runtime = runtime("deterministic-stress", 4, 128);
        try {
            for (int task = 0; task < 100; task++) {
                int value = task;
                assertEquals(
                    SculkLogicalServerWorkDisposition.ACCEPTED,
                    runtime.submitDetached(
                        "stress-" + value,
                        () -> {
                            try {
                                Thread.sleep((value % 5L) + 1L);
                            } catch (InterruptedException exception) {
                                Thread.currentThread().interrupt();
                            }
                            return value;
                        },
                        commits::add,
                        () -> { }
                    )
                );
            }

            await(() -> runtime.completedPreparationCount() == 100L);
            while (runtime.committedTaskCount() < 100L) {
                runtime.drainOwnerThreadCommits();
            }
            assertEquals(java.util.stream.IntStream.range(0, 100).boxed().toList(), commits);
            assertEquals(0, runtime.inFlightTaskCount());
        } finally {
            runtime.close();
        }
    }

    @Test
    void defaultWorkerBudgetReservesOwnerAndClientCapacity() {
        assertEquals(1, SculkLogicalServerParallelRuntime.defaultWorkerCount(1));
        assertEquals(1, SculkLogicalServerParallelRuntime.defaultWorkerCount(2));
        assertEquals(2, SculkLogicalServerParallelRuntime.defaultWorkerCount(4));
        assertEquals(8, SculkLogicalServerParallelRuntime.defaultWorkerCount(32));
        assertEquals(64, SculkLogicalServerParallelRuntime.defaultQueueCapacity(8));
    }

    @Test
    void chunkPacketEncodingUsesProbesThenKeepsOnlyTheMeasuredWinner() {
        int workload = SculkAdaptiveParallelPolicy.MINIMUM_WORKLOAD_BYTES;
        long faster = workload * 100L;
        long slower = workload * 200L;
        SculkLogicalServerParallelRuntime serialWinner = runtime("serial-encoding-winner", 2, 8);
        try {
            for (int probe = 0; probe < SculkAdaptiveParallelPolicy.MINIMUM_SAMPLES_PER_MODE; probe++) {
                assertFalse(serialWinner.shouldParallelizeChunkPacketEncoding(workload));
                serialWinner.recordChunkPacketEncoding(false, workload, faster);
                assertTrue(serialWinner.shouldParallelizeChunkPacketEncoding(workload));
                serialWinner.recordChunkPacketEncoding(true, workload, slower);
            }

            assertFalse(serialWinner.shouldParallelizeChunkPacketEncoding(workload));
            assertEquals(6L, serialWinner.chunkPacketSerialEncodeCount());
            assertEquals(6L, serialWinner.chunkPacketParallelEncodeCount());
            assertEquals(faster * 6L, serialWinner.chunkPacketSerialTotalNanos());
            assertEquals(slower * 6L, serialWinner.chunkPacketParallelTotalNanos());
            assertEquals("SERIAL", serialWinner.chunkPacketPreferredMode());
        } finally {
            serialWinner.close();
        }

        SculkLogicalServerParallelRuntime parallelWinner = runtime("parallel-encoding-winner", 2, 8);
        try {
            for (int probe = 0; probe < SculkAdaptiveParallelPolicy.MINIMUM_SAMPLES_PER_MODE; probe++) {
                assertFalse(parallelWinner.shouldParallelizeChunkPacketEncoding(workload));
                parallelWinner.recordChunkPacketEncoding(false, workload, slower);
                assertTrue(parallelWinner.shouldParallelizeChunkPacketEncoding(workload));
                parallelWinner.recordChunkPacketEncoding(true, workload, faster);
            }

            assertTrue(parallelWinner.shouldParallelizeChunkPacketEncoding(workload));
            assertEquals("PARALLEL", parallelWinner.chunkPacketPreferredMode());
        } finally {
            parallelWinner.close();
        }
    }

    private static SculkLogicalServerParallelRuntime runtime(
        final String component,
        final int workers,
        final int queueCapacity
    ) {
        return new SculkLogicalServerParallelRuntime(
            component,
            "26.2",
            Thread.currentThread(),
            workers,
            queueCapacity,
            Duration.ofSeconds(1).toNanos()
        );
    }

    private static SculkLogicalServerParallelRuntime runtime(
        final String component,
        final int workers,
        final int queueCapacity,
        final long detachedBatchDeadlineNanos
    ) {
        return new SculkLogicalServerParallelRuntime(
            component,
            "26.2",
            Thread.currentThread(),
            workers,
            queueCapacity,
            Duration.ofSeconds(1).toNanos(),
            detachedBatchDeadlineNanos
        );
    }

    private static int waitForBatchCancellation(
        final CountDownLatch workersStarted,
        final CountDownLatch workersInterrupted
    ) {
        workersStarted.countDown();
        try {
            new CountDownLatch(1).await();
            throw new AssertionError("Unreachable blocking-worker continuation");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            workersInterrupted.countDown();
            throw new CancellationException("cancelled interrupted-owner batch worker");
        }
    }

    private static void await(final BooleanSupplier condition) {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            try {
                Thread.sleep(5L);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while waiting for test condition", exception);
            }
        }
        assertTrue(condition.getAsBoolean(), "Timed out waiting for test condition");
    }

    private static void awaitLatch(final CountDownLatch latch) {
        try {
            assertTrue(latch.await(5L, TimeUnit.SECONDS), "Timed out waiting for test latch");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while waiting for test latch", exception);
        }
    }

    private static long liveWorkerCount(final String component) {
        String prefix = "Sculk " + component + " Worker ";
        return Thread.getAllStackTraces().keySet().stream()
            .filter(Thread::isAlive)
            .filter(thread -> thread.getName().startsWith(prefix))
            .count();
    }
}
