# ADR-0002 · Match patches to one Minecraft version and target

**Status** · Accepted

## Context

Two Minecraft releases can expose the same feature through different method descriptors, invocation sites or nested JAR layouts. A nearby match can modify the wrong operation.

## Decision

Select an exact adapter for the requested version, official source and target. Resolve the component contracts before transforming bytecode. Reject missing or ambiguous matches. Shared feature code asks the adapter for capabilities.

## Consequences

A release with a changed call site needs a reviewed contract for that release. A shared template can reduce repetition when its resolved inputs remain explicit. Cross-version probing would hide an unsupported combination.

## References

- [Patching model](../../internal/PATCHING-MODEL.md)
- [ExactMinecraftAdapterJUnitTest](../../../patcher/src/test/java/io/sculk/patcher/adapter/ExactMinecraftAdapterJUnitTest.java)
