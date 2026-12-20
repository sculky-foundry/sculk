# ADR-0006 · Scope official inputs to a command

**Status** · Accepted

## Context

Multiple components can require the same official JAR. Independent download and cleanup routines could remove a file while another component still needs it or leave it behind after failure.

## Decision

Run artefact operations through `WorkspaceCommandRunner`. Use one `OfficialArtifactSession` to lease verified inputs by exact source version and Mojang side. Close leases on every exit and apply the command’s retention policy.

## Consequences

Both CLIENT components share one input. Recovery must protect active leases and pre-existing retained outputs. Preserve the primary exception when cleanup also fails so the cause remains diagnosable.

## References

- [Release hygiene](../../internal/RELEASE-HYGIENE.md)
- [WorkspaceArtifactLifecycleJUnitTest](../../../patcher/src/test/java/io/sculk/patcher/artifact/WorkspaceArtifactLifecycleJUnitTest.java)
