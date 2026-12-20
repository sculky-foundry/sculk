# ADR-0001 · Keep two public runtime targets

**Status** · Accepted

## Context

Singleplayer and LAN hosting need a logical server inside the game client. A separate integrated-server package would let a client installation drift out of step with its server component.

## Decision

Build CLIENT from one verified client JAR. Apply the frontend and integrated server changes together. Build SERVER from its own dedicated server input. Keep separate lifecycle adapters for the two server components.

## Consequences

Installation and version selection expose only CLIENT and SERVER. A successful dedicated server test leaves the integrated lifecycle untested. Exercise singleplayer and LAN hosting as part of CLIENT validation.

## References

- [Runtime architecture](../../internal/RUNTIME-ARCHITECTURE.md)
- [RuntimeTargetCompositionJUnitTest](../../../patcher/src/test/java/io/sculk/patcher/RuntimeTargetCompositionJUnitTest.java)
