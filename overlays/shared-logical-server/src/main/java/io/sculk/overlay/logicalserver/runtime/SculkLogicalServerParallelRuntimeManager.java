package io.sculk.overlay.logicalserver.runtime;

import java.util.concurrent.ConcurrentHashMap;

public final class SculkLogicalServerParallelRuntimeManager {
    private static final ConcurrentHashMap<Thread, SculkLogicalServerParallelRuntime> ACTIVE_BY_OWNER =
        new ConcurrentHashMap<>();
    private final Object lifecycleLock = new Object();
    private final String component;
    private final String target;
    private volatile SculkLogicalServerParallelRuntime activeRuntime;

    public SculkLogicalServerParallelRuntimeManager(final String component) {
        this(component, "internal");
    }

    public SculkLogicalServerParallelRuntimeManager(final String component, final String target) {
        if (component == null || component.isBlank()) {
            throw new IllegalArgumentException("Sculk logical-server component must not be blank");
        }
        if (target == null || target.isBlank()) {
            throw new IllegalArgumentException("Sculk logical-server target must not be blank");
        }
        this.component = component;
        this.target = target;
    }

    public SculkLogicalServerParallelRuntime startSession(final String minecraftVersion) {
        Thread ownerThread = Thread.currentThread();
        SculkLogicalServerParallelRuntime replacement;
        synchronized (this.lifecycleLock) {
            SculkLogicalServerParallelRuntime current = this.activeRuntime;
            if (current != null) {
                if (current.state() == SculkLogicalServerRuntimeState.RUNNING) {
                    if (current.ownerThread() != ownerThread || !current.minecraftVersion().equals(minecraftVersion)) {
                        throw new IllegalStateException("Conflicting active Sculk logical-server runtime session");
                    }
                    return current;
                }
                if (current.state() != SculkLogicalServerRuntimeState.STOPPED) {
                    throw new IllegalStateException("Sculk logical-server runtime must be stopped before restart");
                }
            }
            replacement = SculkLogicalServerParallelRuntime.createDefault(
                this.component,
                minecraftVersion,
                ownerThread
            );
            SculkLogicalServerParallelRuntime conflict = ACTIVE_BY_OWNER.putIfAbsent(ownerThread, replacement);
            if (conflict != null) {
                replacement.close();
                throw new IllegalStateException(
                    "Conflicting Sculk logical-server runtime registered for owner thread " + ownerThread.getName()
                );
            }
            this.activeRuntime = replacement;
        }
        SculkLogicalServerDiagnostics.info(
            "LOGICAL_SERVER_LANE_ACTIVE",
            this.component,
            minecraftVersion,
            this.target,
            ownerThread.getName(),
            "Logical-server parallel lane started",
            "workers",
            Integer.toString(replacement.workerCount())
        );
        return replacement;
    }

    public int drainOwnerThreadCommits() {
        SculkLogicalServerParallelRuntime current = this.activeRuntime;
        if (current == null) {
            return 0;
        }
        current.tickMetrics().begin(System.nanoTime());
        return current.drainOwnerThreadCommits();
    }

    public void finishTick(final boolean paused) {
        SculkLogicalServerParallelRuntime current = this.activeRuntime;
        if (current == null) {
            return;
        }
        SculkServerTickMetrics metrics = current.tickMetrics();
        if (paused) {
            metrics.pause();
        } else if (metrics.finish(System.nanoTime())) {
            SculkLogicalServerDiagnostics.info(
                "LOGICAL_SERVER_TICK_METRICS",
                this.component,
                current.minecraftVersion(),
                this.target,
                current.ownerThread().getName(),
                "Logical-server tick metrics",
                "summary",
                current.tickSummary()
            );
        }
    }

    public void stopSession() {
        SculkLogicalServerParallelRuntime current;
        synchronized (this.lifecycleLock) {
            current = this.activeRuntime;
            if (current != null) {
                current.close();
                ACTIVE_BY_OWNER.remove(current.ownerThread(), current);
                this.activeRuntime = null;
            }
        }
        if (current != null) {
            SculkLogicalServerDiagnostics.info(
                "LOGICAL_SERVER_LANE_STOPPED",
                this.component,
                current.minecraftVersion(),
                this.target,
                current.ownerThread().getName(),
                "Logical-server parallel lane stopped",
                "summary",
                current.summary() + "," + current.tickSummary()
            );
        }
    }

    public SculkLogicalServerParallelRuntime activeRuntime() {
        return this.activeRuntime;
    }

    public static SculkLogicalServerParallelRuntime activeRuntimeForCurrentThread() {
        SculkLogicalServerParallelRuntime runtime = ACTIVE_BY_OWNER.get(Thread.currentThread());
        return runtime != null && runtime.state() == SculkLogicalServerRuntimeState.RUNNING
            ? runtime
            : null;
    }
}
