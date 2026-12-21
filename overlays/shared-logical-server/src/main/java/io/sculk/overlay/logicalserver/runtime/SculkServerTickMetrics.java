package io.sculk.overlay.logicalserver.runtime;

import java.util.Arrays;
import java.util.Locale;

/** Owned by one logical server thread. Only reporting allocates. */
final class SculkServerTickMetrics {
    private static final long REPORT_INTERVAL_NANOS = 60_000_000_000L;
    private static final long TICK_BUDGET_NANOS = 50_000_000L;
    private static final int WINDOW = 20;
    private static final int PERCENTILE_WINDOW = 1_200;

    private final long[] samples = new long[PERCENTILE_WINDOW];
    private final long[] durations = new long[WINDOW];
    private final long[] intervals = new long[WINDOW];
    private int index;
    private int recentTicks;
    private int recentIntervals;
    private long recentDuration;
    private long recentElapsed;
    private long previousEnd;
    private long started;
    private long lastReport;
    private long ticks;
    private long totalIntervals;
    private long elapsed;
    private long total;
    private long last;
    private long minimum = Long.MAX_VALUE;
    private long maximum;
    private long overBudget;
    private long pausedCalls;

    void begin(final long now) {
        this.started = now;
    }

    void pause() {
        this.pausedCalls++;
        this.recentTicks = 0;
        this.recentIntervals = 0;
        this.recentDuration = 0;
        this.recentElapsed = 0;
        this.index = 0;
    }

    boolean finish(final long now) {
        if (this.ticks == 0) {
            this.lastReport = this.started;
        }
        this.last = now - this.started;
        this.samples[(int) (this.ticks % PERCENTILE_WINDOW)] = this.last;
        this.ticks++;
        this.total += this.last;
        this.minimum = Math.min(this.minimum, this.last);
        this.maximum = Math.max(this.maximum, this.last);
        if (this.last > TICK_BUDGET_NANOS) {
            this.overBudget++;
        }

        // Completion intervals include scheduler waits. Never bridge a pause.
        if (this.recentTicks > 0) {
            long interval = now - this.previousEnd;
            this.elapsed += interval;
            this.totalIntervals++;
            if (this.recentIntervals == WINDOW) {
                this.recentElapsed -= this.intervals[this.index];
            } else {
                this.recentIntervals++;
            }
            this.intervals[this.index] = interval;
            this.recentElapsed += interval;
        }
        this.previousEnd = now;
        if (this.recentTicks == WINDOW) {
            this.recentDuration -= this.durations[this.index];
        } else {
            this.recentTicks++;
        }
        this.durations[this.index] = this.last;
        this.recentDuration += this.last;
        this.index = (this.index + 1) % WINDOW;
        if (now - this.lastReport < REPORT_INTERVAL_NANOS) {
            return false;
        }
        this.lastReport = now;
        return true;
    }

    String summary() {
        int count = (int) Math.min(this.ticks, PERCENTILE_WINDOW);
        long[] sorted = Arrays.copyOf(this.samples, count);
        Arrays.sort(sorted);
        return "ticks=" + this.ticks
            + ",pausedCalls=" + this.pausedCalls
            + ",recentTicks=" + this.recentTicks
            + ",recentIntervals=" + this.recentIntervals
            + ",tickIntervals=" + this.totalIntervals
            + ",recentTps=" + ratio(this.recentIntervals * 1_000_000_000.0, this.recentElapsed)
            + ",averageTps=" + ratio(this.totalIntervals * 1_000_000_000.0, this.elapsed)
            + ",recentMspt=" + ratio(this.recentDuration / 1_000_000.0, this.recentTicks)
            + ",averageMspt=" + ratio(this.total / 1_000_000.0, this.ticks)
            + ",lastMspt=" + millis(this.last)
            + ",minMspt=" + millis(this.minimum)
            + ",maxMspt=" + millis(this.maximum)
            + ",ticksOver50ms=" + this.overBudget
            + ",percentileSamples=" + count
            + ",p95Mspt=" + percentile(sorted, 950)
            + ",p99Mspt=" + percentile(sorted, 990)
            + ",p999Mspt=" + percentile(sorted, 999);
    }

    private String percentile(final long[] sorted, final int perMille) {
        // Require at least one observation above the nearest rank.
        int rank = Math.ceilDiv(sorted.length * perMille, 1_000);
        return rank == sorted.length ? "n/a" : millis(sorted[rank - 1]);
    }

    private String millis(final long nanos) {
        return this.ticks == 0 ? "n/a" : ratio(nanos, 1_000_000L);
    }

    private static String ratio(final double numerator, final long denominator) {
        return denominator == 0 ? "n/a" : String.format(Locale.ROOT, "%.3f", numerator / denominator);
    }
}
