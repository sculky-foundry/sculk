package io.sculk.overlay.client.chunk;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;

public final class SculkBoundedPreparationRegistry<K, V> implements AutoCloseable {
    private final int maximumEntries;
    private final long byteBudget;
    private final Map<K, Admission<K, V>> entries = new IdentityHashMap<>();

    private boolean closed;
    private long reservedBytes;
    private long peakReservedBytes;
    private long admitted;
    private long completed;
    private long claimed;
    private long abandoned;
    private long duplicateAdmissions;
    private long capacityRejections;
    private long budgetRejections;
    private long notReadyClaims;
    private long failedClaims;

    public SculkBoundedPreparationRegistry(final int maximumEntries, final long byteBudget) {
        if (maximumEntries <= 0) {
            throw new IllegalArgumentException("Maximum entry count must be positive");
        }
        if (byteBudget <= 0L) {
            throw new IllegalArgumentException("Byte budget must be positive");
        }
        this.maximumEntries = maximumEntries;
        this.byteBudget = byteBudget;
    }

    public synchronized Admission<K, V> tryAdmit(final K key, final long reservationBytes) {
        Objects.requireNonNull(key, "key");
        if (reservationBytes <= 0L) {
            throw new IllegalArgumentException("Reservation must be positive");
        }
        if (this.closed) {
            return null;
        }
        if (this.entries.containsKey(key)) {
            this.duplicateAdmissions++;
            return null;
        }
        if (this.entries.size() >= this.maximumEntries) {
            this.capacityRejections++;
            return null;
        }
        if (reservationBytes > this.byteBudget - this.reservedBytes) {
            this.budgetRejections++;
            return null;
        }

        Admission<K, V> admission = new Admission<>(this, key, reservationBytes);
        this.entries.put(key, admission);
        this.reservedBytes += reservationBytes;
        this.peakReservedBytes = Math.max(this.peakReservedBytes, this.reservedBytes);
        this.admitted++;
        return admission;
    }

    public synchronized boolean complete(final Admission<K, V> admission, final V value) {
        Admission<K, V> checked = this.requireOwned(admission);
        Objects.requireNonNull(value, "value");
        if (checked.state == EntryState.ABANDONED || this.closed) {
            checked.state = EntryState.ABANDONED;
            this.releaseReservation(checked);
            return false;
        }
        if (checked.state != EntryState.RUNNING) {
            throw new IllegalStateException("Preparation may only complete once");
        }
        checked.value = value;
        checked.state = EntryState.READY;
        this.completed++;
        return true;
    }

    public synchronized void fail(final Admission<K, V> admission, final Throwable failure) {
        Admission<K, V> checked = this.requireOwned(admission);
        Objects.requireNonNull(failure, "failure");
        if (checked.state == EntryState.ABANDONED || this.closed) {
            checked.state = EntryState.ABANDONED;
            this.releaseReservation(checked);
            return;
        }
        if (checked.state != EntryState.RUNNING) {
            throw new IllegalStateException("Preparation may only fail once");
        }
        checked.failure = failure;
        checked.state = EntryState.FAILED;
        this.releaseReservation(checked);
    }

    public synchronized void abandon(final Admission<K, V> admission) {
        Admission<K, V> checked = this.requireOwned(admission);
        if (checked.state == EntryState.CLAIMED) {
            throw new IllegalStateException("Claimed preparation must be released by its claim");
        }
        if (this.entries.get(checked.key) == checked) {
            this.entries.remove(checked.key);
        }
        if (checked.state != EntryState.ABANDONED) {
            checked.state = EntryState.ABANDONED;
            this.abandoned++;
        }
        this.releaseReservation(checked);
    }

    public synchronized Claim<V> claim(final K key) {
        Objects.requireNonNull(key, "key");
        Admission<K, V> admission = this.entries.remove(key);
        if (admission == null) {
            return null;
        }
        if (admission.state == EntryState.READY) {
            admission.state = EntryState.CLAIMED;
            this.claimed++;
            return new Claim<>(this, admission, admission.value);
        }
        if (admission.state == EntryState.RUNNING) {
            admission.state = EntryState.ABANDONED;
            this.abandoned++;
            this.notReadyClaims++;
            return null;
        }
        if (admission.state == EntryState.FAILED) {
            admission.state = EntryState.ABANDONED;
            this.abandoned++;
            this.failedClaims++;
            this.releaseReservation(admission);
            return null;
        }
        if (admission.state == EntryState.CLAIMED) {
            throw new IllegalStateException("Preparation was already claimed");
        }
        return null;
    }

    public synchronized Snapshot snapshot() {
        return new Snapshot(
            this.closed,
            this.entries.size(),
            this.reservedBytes,
            this.peakReservedBytes,
            this.admitted,
            this.completed,
            this.claimed,
            this.abandoned,
            this.duplicateAdmissions,
            this.capacityRejections,
            this.budgetRejections,
            this.notReadyClaims,
            this.failedClaims
        );
    }

    @Override
    public synchronized void close() {
        if (this.closed) {
            return;
        }
        this.closed = true;
        for (Admission<K, V> admission : this.entries.values()) {
            if (admission.state != EntryState.ABANDONED) {
                admission.state = EntryState.ABANDONED;
                this.abandoned++;
            }
            this.releaseReservation(admission);
        }
        this.entries.clear();
    }

    private synchronized void releaseClaim(final Claim<V> claim) {
        if (claim.owner != this) {
            throw new IllegalArgumentException("Claim belongs to a different preparation registry");
        }
        if (claim.released) {
            return;
        }
        claim.released = true;
        Admission<K, V> admission = this.castAdmission(claim.admission);
        this.releaseReservation(admission);
    }

    private Admission<K, V> requireOwned(final Admission<K, V> admission) {
        Objects.requireNonNull(admission, "admission");
        if (admission.owner != this) {
            throw new IllegalArgumentException("Admission belongs to a different preparation registry");
        }
        return admission;
    }

    @SuppressWarnings("unchecked")
    private Admission<K, V> castAdmission(final Admission<?, V> admission) {
        return (Admission<K, V>) admission;
    }

    private void releaseReservation(final Admission<K, V> admission) {
        if (admission.reservationReleased) {
            return;
        }
        admission.reservationReleased = true;
        this.reservedBytes -= admission.reservationBytes;
        if (this.reservedBytes < 0L) {
            throw new IllegalStateException("Preparation byte accounting became negative");
        }
    }

    public static final class Admission<K, V> {
        private final SculkBoundedPreparationRegistry<K, V> owner;
        private final K key;
        private final long reservationBytes;
        private EntryState state = EntryState.RUNNING;
        private V value;
        private Throwable failure;
        private boolean reservationReleased;

        private Admission(
            final SculkBoundedPreparationRegistry<K, V> owner,
            final K key,
            final long reservationBytes
        ) {
            this.owner = owner;
            this.key = key;
            this.reservationBytes = reservationBytes;
        }

        public Throwable failure() {
            return this.failure;
        }
    }

    public static final class Claim<V> implements AutoCloseable {
        private final SculkBoundedPreparationRegistry<?, V> owner;
        private final Admission<?, V> admission;
        private final V value;
        private boolean released;

        private Claim(
            final SculkBoundedPreparationRegistry<?, V> owner,
            final Admission<?, V> admission,
            final V value
        ) {
            this.owner = owner;
            this.admission = admission;
            this.value = value;
        }

        public V value() {
            return this.value;
        }

        @Override
        public void close() {
            this.owner.releaseClaimUnchecked(this);
        }
    }

    public record Snapshot(
        boolean closed,
        int entries,
        long reservedBytes,
        long peakReservedBytes,
        long admitted,
        long completed,
        long claimed,
        long abandoned,
        long duplicateAdmissions,
        long capacityRejections,
        long budgetRejections,
        long notReadyClaims,
        long failedClaims
    ) {
    }

    private enum EntryState {
        RUNNING,
        READY,
        CLAIMED,
        FAILED,
        ABANDONED
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private void releaseClaimUnchecked(final Claim<?> claim) {
        this.releaseClaim((Claim) claim);
    }
}
