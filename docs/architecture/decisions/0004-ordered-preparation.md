# ADR-0004 · Commit prepared results in submission order

**Status** · Accepted

## Context

Workers can finish in a different order on every run. Publishing whichever result arrives first would make worker timing observable to the simulation.

## Decision

Assign a sequence to each admitted task. Drain only the contiguous ready results on the owner thread. Count running, queued and ready work against one limit. When admission fails for lack of capacity, run the caller’s serial fallback on the owner thread.

## Consequences

A slow task can hold up later results. The shared limit bounds the backlog. Ordering covers admitted work only. The immediate fallback does not join that sequence. Detached packet batches return their ranges in input order.

## References

- [Logical server parallel runtime](../../internal/PARALLEL-SERVER-RUNTIME.md)
- [SculkLogicalServerParallelRuntimeJUnitTest](../../../patcher/src/test/java/io/sculk/overlay/logicalserver/runtime/SculkLogicalServerParallelRuntimeJUnitTest.java)
