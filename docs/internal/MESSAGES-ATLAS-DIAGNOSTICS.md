# Architecture decision: Messages, Atlas, and Diagnostics

**Status:** accepted for the Sculk 1.0.0 source release (Prompt 9). This is an internal architecture decision, not a public API or serialised-contract change.

## Decision

| Concept | Decision | One-sentence definition |
| --- | --- | --- |
| Messages | `RESERVE_FOR_FUTURE` | Messages may later mean a narrow, versioned internal handoff record for a demonstrated new boundary; no such boundary exists in 1.0.0. |
| Atlas | `REJECT` | Atlas has no distinct Sculk domain: its proposed identity, capability, compatibility, evidence, and release uses already belong to named catalogues and manifests. |
| Diagnostics | `ADOPT_NOW_MINIMALLY` | Diagnostics are bounded, Sculk-owned runtime/operator observations emitted from an explicit component and session scope; they are not evidence, readiness, telemetry, or a general event framework. |

No new production type, package, schema, registry, service, callback, or public API is introduced by this decision.

## Current-state inventory and ownership

| Existing structure | Current owner and responsibility | Duplication risk if renamed or wrapped |
| --- | --- | --- |
| `ExactMinecraftAdapterCatalog` and exact adapter declarations | Exact Minecraft-version, source-version, target, component, and Mojang-side identity; exact patch/overlay ABI and capability facts | An Atlas identity catalogue would duplicate exact-adapter selection and verification. |
| `supported-versions.json` and `SupportedVersions` | Supported release IDs, public targets, source versions, and client/server component composition | A version Atlas would become a second supported-version manifest. |
| `target-capabilities.json`, `TargetCapabilityCatalog`, and adapter capabilities | Internal component capability metadata, semantics, stable parity, and declared PREVIEW deltas | An Atlas capability directory would be a second capability system. |
| `MinecraftCompatibilityMatrixWriter` output | Read-only derived compatibility projection from the exact adapter catalogue | An Atlas compatibility view would only rename this projection. |
| `validation-status.json`, `ValidationStatusCatalog`, `ValidationIdentity`, and `ManualSmokeEvidence` | Exact target validation state and content-addressed provenance, including exact manual-smoke evidence | Diagnostics or Atlas must not become alternate validation provenance. |
| `ReleaseStatusService`, `RepositoryReleaseReadinessService`, verification findings, repair/remove plans, and their reports | Release and operator readiness decisions derived from verification, evidence, source identity, licence, and hygiene gates | A diagnostic success signal cannot replace any of these gates. |
| `InstallerEvent`, `InstallerExecutionResult`, `InstallerConsoleRenderer`, and the Node runner | Typed installer execution state and the bounded JSONL process protocol with one final result | A generic Messages layer would duplicate a deployed process boundary and obscure its wire rules. |
| `SculkClientDiagnostics` and `SculkLogicalServerDiagnostics` | Component-local structured runtime/operator output with severity, context, newline-safe fields, and repeated-event suppression | They have deliberately similar output semantics, but no current shared transport, listener, or serialised observation contract. |
| `WorkspaceHygieneReport` | Deterministic structured cleanup/retention result | It is a command report, not a runtime diagnostic stream. |
| Release/channel manifests, patch-set declarations, adapter metadata, and injected `runtime.properties` | Release selection, patch contracts, exact runtime identity, and bootstrap metadata | These are authoritative metadata contracts, not a general identity database. |

Performance benchmarks are separately scoped test evidence. They measure a defined workload and do not report runtime health. Ordinary console/log output is an output medium, not an additional architectural state store.

## Messages: reserved, not implemented

There is no current correctness failure caused by the absence of a common message envelope. Installer execution has a typed process protocol, runtime code has direct component-local observations, and owner-thread commits are explicit runtime operations rather than messages. Unifying them would add an abstraction without removing a present ambiguity or unsafe contract.

The installer JSONL stream remains its own `PROCESS_PROTOCOL`. Its protocol version remains `1`; this document makes no wire-format change. `InstallerEvent` and `InstallerExecutionResult` remain internal implementation types. A future Messages concept may describe a different internal boundary in the same broad sense, but it must not wrap, replace, or silently version the installer protocol.

If a future serialised Messages schema is justified by a concrete boundary, its proposal must define all of the following before implementation:

- a Sculk-owned identity/type and schema version (its first schema is `1`);
- deterministic encoding where the receiving boundary requires it;
- bounded payload size and allowed field types;
- producer/consumer ordering semantics;
- explicit session/lifecycle ownership and post-close behaviour; and
- fail-closed handling for unknown, malformed, oversized, or out-of-order input.

Messages must not be a global event bus, Minecraft packet wrapper, generic `Object` payload carrier, mutable service locator, cross-thread live-state channel, listener escape hatch, or implicit public API.

## Atlas: rejected

No precise domain remains after assigning the suggested Atlas responsibilities to their current owners. Exact adapters answer exact runtime identity and compatibility; capability catalogues answer feature discovery; manifests answer support/channel/release metadata; validation and smoke catalogues answer provenance; readiness services answer release eligibility.

Therefore Sculk 1.0.0 has no Atlas concept. It must not add `Atlas.java`, an `AtlasRegistry`, global singleton, generic key/value catalogue, or Atlas schema. A later proposal may use the name only if it first proves a read-only, Sculk-owned domain that is neither a wrapper over those sources nor a second capability system. In particular, a future stable capability-discovery API would expose stable capability descriptors; it would not be Atlas.

## Diagnostics: adopted minimal internal policy

Diagnostics are runtime/operator observations. The existing client and logical-server diagnostics emit context-bearing `INFO`, `WARN`, or `ERROR` lines and rate-limit repeated warnings/errors. This decision standardises their meaning without creating a universal diagnostics framework or changing their implementation.

Where an observation is produced, it must be Sculk-owned and identify its component, target where applicable, session/lifecycle scope, severity, and bounded event code/message/fields. It must describe a detached immutable snapshot or local failure condition; it must not retain or expose live Minecraft references. The existing suppression maps are implementation-local short-term rate-limit state, not a diagnostic history, session registry, or evidence store. Any future retained observation collection requires explicit capacity and expiry bounds.

The following categories are deliberately distinct:

| Category | Canonical purpose | Not Diagnostics because |
| --- | --- | --- |
| Runtime/operator diagnostics | Bounded observations useful while operating an owned runtime | They do not assert validation or release eligibility. |
| Machine-readable process status | Installer JSONL event/result protocol and exit behaviour | It is a versioned inter-process wire boundary. |
| Validation evidence | Content-addressed exact-source/runtime provenance | It is security and release provenance, not a health observation. |
| Manual smoke evidence | Exact target behavioural observation under the evidence model | It is separately recorded and governed validation evidence. |
| Readiness reports | Gate decisions joining verification, evidence, source identity, licence, and hygiene | A log line or diagnostic success never satisfies a gate. |
| Performance/benchmark evidence | Controlled measurement of a named workload | It must not be represented as live runtime health. |
| Logs | Human-readable output medium | A log can carry a diagnostic but does not define a durable model. |
| Telemetry | Collection or export of usage/operational data | No telemetry collection, transport, or retention is introduced. |

This is a validation/evidence firewall: a diagnostic `INFO`, `WARN`, `ERROR`, or absence of diagnostics never changes `validation-status.json`, creates manual-smoke evidence, changes compatibility, or promotes readiness. Only the existing validation and readiness architecture may make those decisions.

## Ownership, privacy, and threading rules

Diagnostics and any future Messages design remain subject to the runtime ownership model:

- Worker code may observe only detached, immutable, copied, or worker-owned data. It may emit a bounded observation, but it may not use diagnostics or messages to mutate live Minecraft state.
- Live-state mutation remains on the documented owner thread through the existing deterministic commit paths. No diagnostic/message API exposes an executor, mutable queue/collection, owner-thread Minecraft reference, or implicit cross-thread callback.
- A future listener or callback must explicitly state execution context, ordering, reentrancy, cancellation, lifecycle ownership, and post-close failure behaviour. None exists in 1.0.0.
- Observations and future messages must exclude signing private keys, environment secrets, launcher credentials, arbitrary filesystem/config contents, worlds/saves, raw downloaded artefacts, arbitrary personal environment data, and unbounded exception or log history. Throwable data, if reported, is bounded to a safe classification and sanitised summary; no stack-trace retention is implied.

## Public API and versioning boundaries

Nothing in this decision is a supported Java API. The following reserved roots remain empty in 1.0.0 and `PublicAPIBoundaryJUnitTest` remains authoritative:

- `io.sculk.api.*`
- `io.sculk.kotlin.*`
- `io.sculk.script.*`

The existing `io.sculk.patcher.*`, `io.sculk.installer.*`, and `io.sculk.overlay.*` namespaces remain internal under the Prompt 8 policy. A future supported Diagnostics or Messages API requires the separate stable API process; this decision neither reserves a package below `io.sculk.api` nor grants compatibility to an internal class.

Version domains stay independent. This decision does not change the product version, installer process-protocol version, validation/evidence schema, readiness-report schemas, capability/adapter schemas, or runtime metadata. No Messages or Diagnostics schema is introduced. If one is later warranted, it begins at schema version `1` and does not derive its version from any other domain.

## Alternatives considered and rejected

- **Adopt a global Messages bus:** rejected because it would hide ordering, ownership, and failure semantics and could become a cross-thread mutation route.
- **Normalise installer JSONL under Messages:** rejected because the existing typed, bounded, independently versioned process protocol already owns this boundary.
- **Create Atlas as a global registry or discoverable metadata database:** rejected because it duplicates exact adapters, capability catalogues, manifests, and evidence/readiness sources.
- **Create a universal Diagnostics framework:** rejected because the present runtime/operator need is bounded output, not a new storage, transport, listener, telemetry, or schema framework.
- **Treat diagnostics as validation, readiness, or benchmark proof:** rejected because those have different security, provenance, and release governance.

## Explicit non-goals

This decision does not change Prompt 5 concurrency/ownership behaviour, Prompt 6 release/security/origin/Git behaviour, Prompt 7 installer transaction semantics, Prompt 8 public API boundaries, exact adapters, patch contracts, capabilities, validation/manual-smoke evidence, release-readiness state, or the installer wire format. It adds no telemetry, no Minecraft manual smoke, no final exact validation evidence, and no framework infrastructure.
