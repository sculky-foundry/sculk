package io.sculk.overlay.client.chunk;

import java.util.Objects;
import java.util.function.LongFunction;
import java.util.function.Supplier;

public final class SculkClientChunkDecodeSessionManager<O, S extends SculkClientChunkDecodeSessionManager.ManagedSession<O>> {
    private final Object lifecycleLock = new Object();

    private volatile S current;
    private long nextGeneration;
    private IllegalStateException shutdownFailure;

    public S acquire(final O owner, final LongFunction<S> factory) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(factory, "factory");
        S active = this.current;
        if (active != null && active.belongsTo(owner)) {
            return active;
        }

        synchronized (this.lifecycleLock) {
            this.requireSuccessfulShutdown();
            active = this.current;
            if (active != null && active.belongsTo(owner)) {
                return active;
            }

            this.current = null;
            if (active != null) {
                this.stopSession(active);
            }
            long generation = Math.incrementExact(this.nextGeneration);
            this.nextGeneration = generation;
            S replacement = Objects.requireNonNull(factory.apply(generation), "session factory result");
            if (replacement.generation() != generation) {
                try {
                    this.stopSession(replacement);
                } catch (RuntimeException cleanupFailure) {
                    IllegalStateException failure = new IllegalStateException(
                        "Client chunk decode session factory returned generation "
                            + replacement.generation()
                            + " instead of "
                            + generation
                    );
                    failure.addSuppressed(cleanupFailure);
                    throw failure;
                }
                throw new IllegalStateException(
                    "Client chunk decode session factory returned generation "
                        + replacement.generation()
                        + " instead of "
                        + generation
                );
            }
            this.current = replacement;
            return replacement;
        }
    }

    public S current() {
        return this.current;
    }

    public <T> T withCurrent(
        final S candidate,
        final Supplier<T> operation,
        final T staleResult
    ) {
        Objects.requireNonNull(operation, "operation");
        synchronized (this.lifecycleLock) {
            if (this.current != candidate || !candidate.accepting()) {
                return staleResult;
            }
            return operation.get();
        }
    }

    public boolean commitIfCurrent(final S candidate, final Runnable commit) {
        Objects.requireNonNull(commit, "commit");
        synchronized (this.lifecycleLock) {
            if (this.current != candidate || !candidate.accepting()) {
                return false;
            }
            commit.run();
            return true;
        }
    }

    public void stopCurrent() {
        synchronized (this.lifecycleLock) {
            this.requireSuccessfulShutdown();
            S session = this.current;
            this.current = null;
            if (session != null) {
                this.stopSession(session);
            }
        }
    }

    private void stopSession(final S session) {
        try {
            session.stop();
        } catch (RuntimeException | Error failure) {
            this.shutdownFailure = new IllegalStateException(
                "Client chunk decode shutdown failed; restart the client before opening another session",
                failure
            );
            throw failure;
        }
    }

    private void requireSuccessfulShutdown() {
        if (this.shutdownFailure != null) {
            throw this.shutdownFailure;
        }
    }

    public interface ManagedSession<O> {
        long generation();

        boolean belongsTo(O owner);

        boolean accepting();

        void stop();
    }
}
