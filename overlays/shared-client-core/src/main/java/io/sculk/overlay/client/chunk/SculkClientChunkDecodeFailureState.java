package io.sculk.overlay.client.chunk;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

final class SculkClientChunkDecodeFailureState {
    private final AtomicReference<State> state = new AtomicReference<>(State.RUNNING);
    private final AtomicReference<Throwable> firstFailure = new AtomicReference<>();
    private final AtomicReference<Error> firstFatalFailure = new AtomicReference<>();
    private final AtomicBoolean stopStarted = new AtomicBoolean();

    State state() {
        return this.state.get();
    }

    boolean accepting() {
        return this.state.get() == State.RUNNING;
    }

    boolean record(final Throwable failure, final boolean terminal) {
        Objects.requireNonNull(failure, "failure");
        this.firstFailure.compareAndSet(null, failure);
        Error fatalFailure = failure instanceof Error error ? error : null;
        if (fatalFailure != null) {
            this.firstFatalFailure.compareAndSet(null, fatalFailure);
        }

        while (true) {
            State previous = this.state.get();
            State next = previous;
            if (fatalFailure != null) {
                next = State.FAILED;
            } else if (terminal && previous == State.RUNNING) {
                next = State.CIRCUIT_OPEN;
            }
            if (next == previous) {
                return false;
            }
            if (this.state.compareAndSet(previous, next)) {
                return previous == State.RUNNING;
            }
        }
    }

    boolean beginStop() {
        if (!this.stopStarted.compareAndSet(false, true)) {
            return false;
        }
        this.state.updateAndGet(current -> current == State.FAILED ? State.FAILED : State.STOPPING);
        return true;
    }

    void completeStop(final Throwable shutdownFailure) {
        if (shutdownFailure != null) {
            this.firstFailure.compareAndSet(null, shutdownFailure);
            if (shutdownFailure instanceof Error error) {
                this.firstFatalFailure.compareAndSet(null, error);
            }
        }
        this.state.updateAndGet(current ->
            current == State.FAILED || this.firstFatalFailure.get() != null || shutdownFailure != null
                ? State.FAILED
                : State.STOPPED
        );
    }

    Throwable firstFailure() {
        return this.firstFailure.get();
    }

    Error fatalFailure() {
        return this.firstFatalFailure.get();
    }

    enum State {
        RUNNING,
        CIRCUIT_OPEN,
        STOPPING,
        STOPPED,
        FAILED
    }
}
