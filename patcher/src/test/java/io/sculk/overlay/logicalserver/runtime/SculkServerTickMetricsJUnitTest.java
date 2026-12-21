package io.sculk.overlay.logicalserver.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

final class SculkServerTickMetricsJUnitTest {
    private static final long MS = 1_000_000L;
    private final SculkServerTickMetrics metrics = new SculkServerTickMetrics();

    @Test
    void distinguishesWorkFromElapsedTimeAndCountsStrictBudgetOverruns() {
        assertTrue(this.metrics.summary().contains("averageMspt=n/a"));
        tick(10, 10);
        assertTrue(this.metrics.summary().contains("averageTps=n/a"));
        tick(60, 50);
        tick(160, 60);
        String report = this.metrics.summary();
        assertTrue(report.contains("averageTps=13.333"), report);
        assertTrue(report.contains("averageMspt=40.000"), report);
        assertTrue(report.contains("lastMspt=60.000,minMspt=10.000,maxMspt=60.000,ticksOver50ms=1"), report);
    }

    @Test
    void rollsOffOldSamplesWithoutLosingSessionTotals() {
        tick(100, 100);
        for (int i = 0; i <= 20; i++) {
            tick(200 + i * 50, 5);
        }
        String report = this.metrics.summary();
        assertTrue(report.contains("recentTicks=20,recentIntervals=20,tickIntervals=21"), report);
        assertTrue(report.contains("recentTps=20.000,averageTps=19.091,recentMspt=5.000"), report);
        assertTrue(report.contains("maxMspt=100.000"), report);
    }

    @Test
    void excludesPausedCallsAndTheGapUntilResumption() {
        tick(10, 10);
        tick(60, 10);
        this.metrics.begin(70 * MS);
        this.metrics.pause();
        assertTrue(this.metrics.summary().contains("recentMspt=n/a"));
        tick(30_000, 10);
        assertTrue(this.metrics.summary().contains("recentTps=n/a"));
        tick(30_050, 10);
        String report = this.metrics.summary();
        assertTrue(report.startsWith("ticks=4,pausedCalls=1,recentTicks=2,recentIntervals=1,tickIntervals=2"), report);
        assertTrue(report.contains("recentTps=20.000,averageTps=20.000"), report);
    }

    @Test
    void waitsForEnoughTicksToDistinguishEachPercentileFromTheMaximum() {
        assertTrue(this.metrics.summary().contains("percentileSamples=0,p95Mspt=n/a,p99Mspt=n/a,p999Mspt=n/a"));
        for (int i = 1; i <= 1_000; i++) {
            tick(i * 1_000L, i);
            switch (i) {
                case 19 -> assertTrue(this.metrics.summary().contains("p95Mspt=n/a"));
                case 20 -> assertTrue(this.metrics.summary().contains("p95Mspt=19.000,p99Mspt=n/a"));
                case 99 -> assertTrue(this.metrics.summary().contains("p99Mspt=n/a"));
                case 100 -> assertTrue(this.metrics.summary().contains("p99Mspt=99.000,p999Mspt=n/a"));
                case 999 -> assertTrue(this.metrics.summary().contains("p999Mspt=n/a"));
                case 1_000 -> assertTrue(this.metrics.summary().contains("p999Mspt=999.000"));
            }
        }
    }

    @Test
    void sortsACopyAndEvictsOldestTicksEvenAfterReportingAndPausing() {
        for (int i = 1; i <= 1_200; i++) {
            tick(i * 2_000L, 1_201 - i);
        }
        String report = this.metrics.summary();
        assertTrue(report.contains("percentileSamples=1200,p95Mspt=1140.000,p99Mspt=1188.000,p999Mspt=1199.000"), report);
        this.metrics.begin(2_401_000 * MS);
        this.metrics.pause();
        assertTrue(this.metrics.summary().endsWith(report.substring(report.indexOf("percentileSamples"))));
        tick(2_410_000, 1);
        report = this.metrics.summary();
        assertTrue(report.contains("percentileSamples=1200,p95Mspt=1139.000,p99Mspt=1187.000,p999Mspt=1198.000"), report);
        assertTrue(report.contains("maxMspt=1200.000"), report);
    }

    @Test
    void workerUtilisationUsesAvailableWorkerTime() {
        assertEquals("n/a", SculkLogicalServerParallelRuntime.workerUtilisation(0, 0, 2));
        assertEquals("0.000", SculkLogicalServerParallelRuntime.workerUtilisation(0, 500, 2));
        assertEquals("25.000", SculkLogicalServerParallelRuntime.workerUtilisation(250, 500, 2));
        assertEquals("100.000", SculkLogicalServerParallelRuntime.workerUtilisation(2_000, 500, 4));
    }

    @Test
    void reportsAtMostOncePerMinuteWithNoCatchUpBurst() {
        assertFalse(tick(10, 10));
        assertFalse(tick(59_999, 5));
        assertTrue(tick(60_000, 1));
        assertFalse(tick(60_001, 1));
        assertTrue(tick(190_000, 5));
        assertFalse(tick(190_001, 1));
    }

    @Test
    void reportsOnlyCompletedTicksAndResetsBetweenSessionsForBothTargets() {
        List<String> events = new ArrayList<>();
        SculkLogicalServerDiagnostics.installTestSink((error, line) -> events.add(line));
        try {
            for (String target : List.of("client", "server")) {
                String component = target.equals("client") ? "integrated-logical-server" : "dedicated-logical-server";
                var manager = new SculkLogicalServerParallelRuntimeManager(component, target);
                for (int i = 0; i < 2; i++) {
                    manager.startSession("26.4");
                    try {
                        manager.drainOwnerThreadCommits();
                        manager.finishTick(false);
                        manager.drainOwnerThreadCommits();
                        manager.finishTick(true);
                        manager.drainOwnerThreadCommits();
                    } finally {
                        manager.stopSession();
                    }
                    String report = events.getLast();
                    assertTrue(report.contains("LOGICAL_SERVER_LANE_STOPPED] component=" + component), report);
                    assertTrue(report.contains("target=" + target), report);
                    assertTrue(report.contains(",ticks=1,pausedCalls=1,recentTicks=0,"), report);
                    assertTrue(report.contains("percentileSamples=1,p95Mspt=n/a,p99Mspt=n/a,p999Mspt=n/a"), report);
                    assertTrue(report.contains("workerBusyNanos=0,workerUtilisationPercent=0.000"), report);
                    assertTrue(report.contains("activeWorkers=0,queuedPreparations=0"), report);
                }
            }
        } finally {
            SculkLogicalServerDiagnostics.resetForTesting();
        }
    }

    private boolean tick(final long endMillis, final long workMillis) {
        this.metrics.begin((endMillis - workMillis) * MS);
        return this.metrics.finish(endMillis * MS);
    }
}
