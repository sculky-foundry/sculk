# ADR-0007 · Preserve feature parity across stable versions

**Status** · Accepted

## Context

Players selecting a stable version rely on the same features and safety rules for their chosen target. Comparing patch files byte for byte would reject necessary changes in Minecraft interfaces.

## Decision

Compare active capabilities for CLIENT across stable versions, then repeat for SERVER. Resolve and verify every adapter against its own classes, descriptors and hook locations. Record Preview differences explicitly.

## Consequences

A new stable adapter must implement the target’s full baseline. Capability parity alone cannot demonstrate runtime behaviour. Each version and target still needs its own validation evidence.

## References

- [Exact Minecraft adapters](../../internal/MINECRAFT-ADAPTERS.md)
- [TargetParityJUnitTest](../../../patcher/src/test/java/io/sculk/patcher/TargetParityJUnitTest.java)
