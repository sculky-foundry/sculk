# ADR-0005 · Select packet encoding from measured cost

**Status** · Accepted

## Context

Copying and scheduling section ranges costs time and memory. Even a large packet can be cheaper to encode serially when workers are busy.

## Decision

Check packet size, heap headroom and immediately available workers first. For eligible packets, sample both paths and compare time per byte within the session. Use different thresholds to enter and leave parallel mode and periodically sample the other path.

## Consequences

Both paths must emit identical bytes in vanilla section order. The selected path may change during play. Encoding timings describe only that operation and cannot establish a tick rate or frame rate improvement.

## References

- [Logical server parallel runtime](../../internal/PARALLEL-SERVER-RUNTIME.md)
- [SculkAdaptiveParallelPolicyJUnitTest](../../../patcher/src/test/java/io/sculk/overlay/logicalserver/runtime/SculkAdaptiveParallelPolicyJUnitTest.java)
