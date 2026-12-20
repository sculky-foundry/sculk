# Architecture decision records

These records explain the decisions behind the current [runtime architecture](../../internal/RUNTIME-ARCHITECTURE.md).
Each record links to the relevant contract and a test that exercises part of it.

| Record | Decision |
| --- | --- |
| [ADR-0001](0001-runtime-targets.md) | Keep two public runtime targets |
| [ADR-0002](0002-exact-patching.md) | Match patches to one Minecraft version and target |
| [ADR-0003](0003-world-ownership.md) | Keep live world changes on the owner thread |
| [ADR-0004](0004-ordered-preparation.md) | Commit prepared results in submission order |
| [ADR-0005](0005-adaptive-encoding.md) | Select packet encoding from measured cost |
| [ADR-0006](0006-artefact-lifecycle.md) | Scope official inputs to a command |
| [ADR-0007](0007-stable-parity.md) | Preserve feature parity across stable versions |

The earlier [Messages, Atlas and Diagnostics decision](../../internal/MESSAGES-ATLAS-DIAGNOSTICS.md)
covers the scope of diagnostics and the alternatives considered for internal component communication.
