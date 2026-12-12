# Logical-server parallel runtime

Sculk uses one internal concurrency model for the integrated logical server inside `CLIENT` and the dedicated logical server inside `SERVER`. It is an active baseline capability, not a third public target and not an experimental whole-level tick mode.

## Lifecycle

```text
initServer owner-thread hook
  create one session runtime

tickServer owner-thread hook
  drain contiguous prepared results by submission sequence

stopServer owner-thread hook
  reject work, invalidate generation, cancel queued preparation,
  clear uncommitted results, join workers, then continue vanilla shutdown
```

The lifecycle state is `NEW -> RUNNING -> STOPPING -> STOPPED`. A wrong-thread operation, detached-preparation defect, owner-commit defect, or worker shutdown leak enters terminal `FAILED` state and preserves the first failure.
An explicit cooperative cancellation observed after session invalidation is cancellation during shutdown, not a new runtime defect; other worker failures, including fatal errors, remain runtime defects.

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
