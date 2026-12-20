# ADR-0003 · Keep live world changes on the owner thread

**Status** · Accepted

## Context

A server tick can update entities, scheduled blocks and chunk tickets together. Moving an entire level tick to a worker would expose shared objects to concurrent mutation.

## Decision

Keep live simulation on the server owner thread. Capture detached inputs there before submitting work. On CLIENT, the render thread publishes prepared chunk sections and handles lighting and block entities.

## Consequences

Every proposed worker task needs a precise description of its inputs, who can change them and where its result becomes visible. A copied container that still refers to mutable live sections does not satisfy this rule.

## References

- [Runtime architecture](../../internal/RUNTIME-ARCHITECTURE.md)
- [SculkLogicalServerParallelRuntimeJUnitTest](../../../patcher/src/test/java/io/sculk/overlay/logicalserver/runtime/SculkLogicalServerParallelRuntimeJUnitTest.java)
