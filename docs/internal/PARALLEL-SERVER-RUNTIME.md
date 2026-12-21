# Logical-server parallel runtime

Sculk uses one internal concurrency model for the integrated logical server inside `CLIENT` and the dedicated logical server inside `SERVER`. It is an active baseline capability, not a third public target and not an experimental whole-level tick mode.

## Lifecycle

```text
initServer owner-thread hook
  create one session runtime

tickServer owner-thread hook
  start timing, then drain contiguous prepared results by submission sequence
  record a completed tick or exclude the paused return

stopServer owner-thread hook
  reject work, invalidate generation, cancel queued preparation,
  clear uncommitted results, join workers, then continue vanilla shutdown
```

The lifecycle state is `NEW -> RUNNING -> STOPPING -> STOPPED`. A wrong-thread operation, detached-preparation defect, owner-commit defect, or worker shutdown leak enters terminal `FAILED` state and preserves the first failure.
An explicit cooperative cancellation observed after session invalidation is cancellation during shutdown, not a new runtime defect; other worker failures, including fatal errors, remain runtime defects.

## Tick metrics

CLIENT measures the integrated server for singleplayer and LAN hosting.
SERVER measures the dedicated server. Joining a remote world as a client
does not provide measurements for its server.

The owner thread samples a monotonic clock at the entry and normal return of
`tickServer`. The two exact return hooks are applied in descending bytecode
offset order before the entry hook so each offset refers to the original code.
The early pause return clears the recent window and breaks the interval chain.
An exception that leaves the method contributes no completed sample.

| Metric | Interpretation |
| --- | --- |
| `recentTps`, `averageTps` | Completed tick intervals per second over the last 20 intervals and the whole session. Includes time between calls. Rates are uncapped. |
| `recentMspt`, `averageMspt` | Mean time inside the last 20 completed ticks and all completed ticks, in milliseconds. Includes the commit drain and excludes waits between calls. |
| `lastMspt`, `minMspt`, `maxMspt` | Last, shortest and longest completed tick in this session. |
| `ticksOver50ms` | Number of ticks strictly longer than the 50 ms reference budget for 20 TPS. |
| `ticks`, `pausedCalls`, `tickIntervals` | Session counts of completed ticks, paused calls and measured intervals. |
| `recentTicks`, `recentIntervals` | Sample counts for the two recent means. Windows use available samples during warm-up. |
| `p95Mspt`, `p99Mspt`, `p999Mspt` | 95th, 99th and 99.9th percentiles of completed tick durations in milliseconds. |
| `percentileSamples` | Number of ticks in the percentile window, up to 1,200. |
| `workerBusyNanos`, `workerUtilisationPercent` | Cumulative worker task time and its percentage of total available worker time since session creation. |
| `activeWorkers`, `queuedPreparations` | Approximate active worker count and queue depth at reporting time. Both normally reach zero at clean shutdown. |

TPS needs two consecutive completions. A missing measurement appears as
`n/a` in the log and `null` in JSON. The first completed tick after a pause
starts a new interval chain without charging the pause to session TPS.

Percentiles use the last 1,200 completed ticks, about a minute at 20 TPS.
Paused calls add no samples and leave the earlier durations in place.
At report time the owner sorts a copy and selects the nearest rank, rounding
the product of sample count and percentile upwards. P95, P99 and P99.9 first
appear at 20, 100 and 1,000 samples respectively. Before those thresholds
the selected rank would simply be the maximum. A new session starts empty.

Worker utilisation divides the elapsed time spent in finished worker tasks
by session wall time multiplied by the configured worker count. It includes
time spent waiting inside tasks and excludes owner-thread fallbacks. A task
in progress contributes when it exits. A pause increases elapsed session time.
Use this measure to assess pool occupancy. For CPU use, profile the process.

Look for `LOGICAL_SERVER_TICK_METRICS` on the first completed tick after
each minute of elapsed time and `LOGICAL_SERVER_LANE_STOPPED` at clean shutdown.
To read the final `TickMetrics` object, supply a log containing the session's
start and stop markers. For an integrated server use `integrated-logical-server`.

```powershell
.\tools\Test-SculkLogicalServerTelemetry.ps1 -LogPath .\server.log -Component dedicated-logical-server -AsJson
```

## Ownership

The owner thread captures or constructs detached input and submits it with a stable task identity. A worker may only prepare a result from immutable, copied, detached, or explicitly worker-owned state. The result is queued without touching Minecraft live state. The owner thread commits contiguous results in submission order within a bounded per-tick time budget.

Worker completion order is never commit order for admitted work. One permit budget spans running, queued, and prepared-but-uncommitted tasks, so completed results cannot grow without bound. When that total budget is full, admission is rejected explicitly and the caller-provided serial fallback runs synchronously on the owner thread. Internal defects are not reported as ordinary capacity pressure.

## Budget

The runtime reserves two processors for the server owner and surrounding client/runtime work, caps logical-server workers at eight, allocates eight queue slots per worker with a minimum of eight, and limits each owner-thread commit drain to two milliseconds after allowing at least one ready commit. Worker threads are daemon threads as a final process-exit safeguard, but clean shutdown still requires every worker to terminate within five seconds.

## Production work

`PlayerChunkSender` ranks an owner-filtered position snapshot with stable primitive arrays on the owner thread. Minecraft's live feedback quota is at most 64 chunks; synthetic worker partitioning was slower at that quota and has been removed. The isolated production-quota benchmark compares this primitive selection stage with a conservative boxed stable-order reference. It does not measure total tick time, generation, packet delivery, or networking.

Eligible level-chunk packets copy their `LevelChunkSection` values on the owner thread, partition the copies into contiguous ranges, serialise those ranges only on immediately idle workers, and concatenate the byte-identical results in vanilla section order. Packets below 64 KiB, low heap headroom, a busy worker queue, or capacity pressure use the exact serial section loop. Each session alternates serial and parallel attempts until each mode has at least six usable samples. The moving average tracks time per byte. Parallel encoding starts when it takes at most 82% of the serial time and stays selected while it takes at most 97%. Every 128th eligible decision probes the other path once sampling is complete.

`tools/Test-SculkLogicalServerTelemetry.ps1` verifies clean shutdown and reports the packet encoder's final `PROBING`, `SERIAL`, or `PARALLEL` mode plus cumulative normalised stage timings. Those values cover chunk-section packet encoding only.

## Exclusions

Sculk does not run `ServerLevel.tick()`, entities, redstone, networking, saves, commands, scoreboards, chunk tickets, or other general live server state on these workers. New parallel lanes require an explicit ownership contract, deterministic serial fallback, integrated/dedicated conformance, and measured runtime evidence before performance claims are made.
