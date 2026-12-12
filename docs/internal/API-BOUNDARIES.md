# Public API and extension boundaries

This document is the canonical Sculk policy for Java API support and future
extension surfaces. It freezes the boundary for the 1.0.0 source release; it
does not create an extension system.

## Sculk 1.0.0 decision

Sculk 1.0.0 uses strategy B: `io.sculk.api` is reserved for a possible future
stable Java API, but 1.0.0 ships no supported Java API artefact, package, or
type. The set of `SUPPORTED_PUBLIC_API` Java packages and types is empty.

The patcher and installer JARs are executable product tooling, not libraries.
The injected overlay classes are runtime implementation, not an SDK. Java
language `public` visibility, inclusion in a JAR, reflection reachability,
constructability from tests, or use across Sculk packages does not establish a
supported API or compatibility promise.

A future Java package becomes supported only through one deliberate change
that does all of the following:

1. places it in a separately identified supported API artefact under
   `io.sculk.api`;
2. adds its exact package to the architecture-test allowlist;
3. documents its source, binary, behavioural, lifecycle, and versioning
   guarantees;
4. verifies the Minecraft ABI firewall and supported dependency direction;
5. includes compatibility tests and an explicit first API artefact version.

Failing any item leaves the type internal, regardless of Java visibility.

## Classification vocabulary

Every externally reachable Sculk-owned Java type has one primary
classification:

| Classification | Meaning |
| --- | --- |
| `INTERNAL_IMPLEMENTATION` | Product code with no external source, binary, behavioural, or reflective compatibility guarantee. |
| `INTERNAL_SPI` | A Sculk-owned cross-component, injected-hook, or exact-adapter seam. It is not a third-party service-provider interface. |
| `SERIALIZED_CONTRACT` | A Java model whose encoded file, report, or schema has its own compatibility rules. Only the encoded contract is versioned; the Java type remains non-API. |
| `TOOLING_BOUNDARY` | A command entry point invoked by owned Gradle, distribution, or bootstrap tooling. Compatibility belongs to the documented command, not its Java class ABI. |
| `PROCESS_PROTOCOL` | A versioned wire boundary between processes. Compatibility belongs to the serialised messages and exit behaviour, not producer implementation classes. |
| `FUTURE_API_CANDIDATE` | A reviewed design candidate carrying no present compatibility promise. |
| `SUPPORTED_PUBLIC_API` | A type in an explicitly designated supported API artefact and allowlisted package. No current type has this classification. |

`SERIALIZED_CONTRACT`, `TOOLING_BOUNDARY`, and `PROCESS_PROTOCOL` do not imply
`SUPPORTED_PUBLIC_API`. Where a Java type participates in one of those
boundaries, callers must use the encoded or command contract rather than link
to the implementation type.

## Current Java surface inventory

The following inventory classifies the current source surface without changing
visibility. Rules are applied in table order: an exact named-type rule wins over
a package rule, and the final default covers every remaining public top-level
or nested type. Repeated exact overlay types for different Minecraft versions
receive the same classification.

### Installer

| Types | Classification | Boundary |
| --- | --- | --- |
| `io.sculk.installer.SculkInstaller` | `TOOLING_BOUNDARY` | Distribution main class. Its supported interaction is the documented CLI, exit codes, and paired JSONL process protocol. |
| `io.sculk.installer.MinecraftInstallationDirectoryResolver` | `INTERNAL_IMPLEMENTATION` | Public only for construction and cross-package use. |
| All other `io.sculk.installer` types, including command parsing, services, events, results, recovery coordination, and diagnostics | `INTERNAL_IMPLEMENTATION` | Most are already package-private; none is a programmatic installer API. |

The JSONL event stream itself is `PROCESS_PROTOCOL`. `InstallerEvent` and
`InstallerExecutionResult` are implementation types and do not acquire that
classification merely by producing the stream.

### Patcher and owned tooling

| Types | Classification | Boundary |
| --- | --- | --- |
| `ResolvedPatchContractHashMain`, `WorkspaceHygieneMain`, `TargetParityMain`, `RepositoryReleaseReadinessMain` | `TOOLING_BOUNDARY` | Owned Gradle/developer command entry points; their Java class ABI is not supported. |
| `CapabilityState`, `ExactMinecraftAdapter`, `ExactMinecraftAdapterArtifact`, `ExactMinecraftAdapterIdentity`, `OverlayABI`, `RenderCapabilities`, `RenderFeature`, `RendererAPI`, `RendererBackendIdentity`, `ResolvedPatchContractSummary`, `ShaderDialect` in `io.sculk.patcher.adapter` | `SERIALIZED_CONTRACT` | Models for exact adapter declarations and derived compatibility output. Schema compatibility does not expose exact adapter Java ABI. |
| Remaining public types in `io.sculk.patcher.adapter` | `INTERNAL_SPI` | Exact-version adapter loading, verification, cataloguing, fingerprinting, and report production. |
| `WorkspaceHygieneReport` | `SERIALIZED_CONTRACT` | Structured hygiene report. |
| `TargetCapabilityCatalog`, `TargetParityResult` | `SERIALIZED_CONTRACT` | Capability/parity manifest and derived report models. Their capability IDs are current product metadata, not automatically future API constants. |
| `TargetInspectionResult` | `SERIALIZED_CONTRACT` | Inspection output model; exact class/member identities remain internal. |
| `InstallerStatus`, `SupportedVersion`, `SupportedVersions` | `SERIALIZED_CONTRACT` | Supported-version manifest model. The Java loader and exceptions remain implementation. |
| `PatchSetHeader`, `PatchSetManifest`, `PatchStep`, `PatchStepType`, `PatchDryRunResult`, `LocalRuntimeBuildResult`, `PrivateRuntimeBuildResult`, `LauncherClientRuntimeBuildResult`, `AssembledRuntimeJVMVerificationResult`, `OverlayABIVerificationResult`, `RuntimeClassFileVersionVerificationResult` | `SERIALIZED_CONTRACT` | Patch declarations and structured build/verification results. Exact patch operations are not extension points. |
| `ManualSmokeEvidence`, `ManualSmokeEvidenceCatalog`, `ReleaseStatus`, `ReleaseStatusResult`, `RepositoryReleaseReadinessResult` | `SERIALIZED_CONTRACT` | Evidence and release-report models. No signing or release service is exposed. |
| `ServerInstallManifest` | `SERIALIZED_CONTRACT` | Sculk-owned installed-server manifest; transaction services remain implementation. |
| `RuntimeBuildEvidenceLoader.RuntimeBuildEvidence`, `SourceTreeIdentity`, `ValidationIdentity` | `SERIALIZED_CONTRACT` | Source and validation evidence models. |
| `SculkRemovePlanResult`, `SculkRepairPlanResult`, `SculkVerifyResult`, `ValidationStatusCatalog`, `ValidationStatusEntry`, `VerificationFinding`, `VerificationSeverity` | `SERIALIZED_CONTRACT` | Structured verification/planning output. The corresponding planners, loaders, and verifier remain implementation. |
| Every other public type under `io.sculk.patcher` | `INTERNAL_IMPLEMENTATION` | Includes runtime-target enums, patcher exceptions, artefact lifecycle, assets, bytecode transformers, inspection requests, install planning, network/JSON helpers, launcher operations, Mojang clients, overlay compilation, patch execution, release/signing gates, server transactions, diagnostics, and verification services. |

The encoded contracts above retain their existing individual schema rules.
Their Java record component order, constructors, class names, and package names
are not compatibility surfaces.

### Runtime overlays

The default for every public type under `io.sculk.overlay` is
`INTERNAL_IMPLEMENTATION`. This includes concurrency policies, queues, circuit
breakers, diagnostics, render helpers, and runtime state records made public
for construction, testing, or cross-package use.

The following narrower integration surfaces are `INTERNAL_SPI`:

- all public Sculk-owned types located in an exact-version overlay root or
  `overlays/adapters`;
- `SculkRuntimeBootstrap`, `SculkRuntimeContext`,
  `SculkClientRuntimeBootstrap`, `SculkClientRuntimeContext`,
  `SculkIntegratedServerRuntimeBootstrap`,
  `SculkIntegratedServerRuntimeContext`, and
  `SculkServerStartupBootstrap`;
- `SculkClientCapabilities`, `SculkRenderCapabilitySet`,
  `SculkRenderFeature`, `SculkRenderFeatureDecision`, and
  `SculkRenderFeatureState`;
- the Minecraft-facing `SculkClientChunkDecodePipeline`, `SculkMouseFocus`,
  `SculkServerBrandDisplay`, `SculkChunkPacketEncodingPipeline`, and
  `SculkPlayerChunkSendPipeline` bridges.

Classes injected under `net.minecraft` are exact adapter implementation even
when Sculk authored them. They are outside the `io.sculk` inventory and are
never supported Sculk API.

### Empty classifications

There are no current `FUTURE_API_CANDIDATE` Java types. Design concepts may be
candidates without making their present implementation classes candidates.
There are no current `SUPPORTED_PUBLIC_API` Java packages or types.

## Namespace ownership

| Root | Owner and status |
| --- | --- |
| `io.sculk.patcher` | Internal build, exact-patching, verification, installation support, release, and artefact-lifecycle implementation. Never a supported API root. |
| `io.sculk.installer` | Internal CLI/process host. Never a supported programmatic installer root. |
| `io.sculk.overlay` | Injected runtime implementation and internal SPI, including exact Minecraft-facing bridges. Never a supported API root. |
| `io.sculk.api` | Reserved for a future stable Java API. Empty and unshipped as an API in 1.0.0. |
| `io.sculk.api.runtime` | Reserved conceptually for lifecycle/session abstractions if a future API needs them. No package or type is created now. |
| `io.sculk.api.capability` | Reserved conceptually for stable capability discovery if a future API needs it. Current internal capability types do not move here. |
| `io.sculk.kotlin` | Reserved for a future Kotlin wrapper artefact. No Kotlin source, plugin, dependency, or package is created now. |
| `io.sculk.script` | Reserved name only. Sculk Script is deferred and no source, package, interpreter, or loader is created now. |

Reservation prevents conflicting ownership; it is not a promise that an
artefact or feature will be delivered. New roots require architecture review.

## Minecraft ABI firewall

A supported consumer must depend only on Sculk-owned stable abstractions. The
permitted future dependency direction is:

```text
consumer
  -> supported io.sculk.api abstraction
    <- internal runtime implementation
      -> internal capability dispatch
        -> exact adapter / patch contract
          -> exact Minecraft ABI
```

A supported API signature, annotation, generic bound, exception, callback, or
serialised public value must not expose or require:

- `net.minecraft`, Mojang renderer implementation, or obfuscated/exact member
  identities;
- `io.sculk.patcher.adapter`, patch steps, class hashes, bytecode offsets, or
  overlay ABI selectors;
- `io.sculk.overlay` classes or PREVIEW renderer implementations;
- patcher, installer, release/signing, or internal diagnostic types.

Minecraft-dependent behaviour must be implemented behind a Sculk-owned
capability or service abstraction. The API side defines stable Sculk values;
the internal side translates them through the selected exact adapter on the
owner thread.

The current architecture can support this direction without exposing an
adapter type: exact Minecraft facts live in adapter manifests and
`io.sculk.patcher.adapter`, runtime behaviour is selected through explicit
capability metadata, and every Minecraft-importing overlay remains outside the
reserved API root. This is architectural capacity, not an implemented public
extension API.

## Future capability discovery contract

A future supported API must expose discovery through stable Sculk-owned
capability identities and descriptors. Consumers must not parse Minecraft
version strings, use `instanceof` against exact implementations, probe for
classes, or infer support from renderer/backend details.

Discovery must distinguish at least:

- `SUPPORTED`: stable capability semantics are supported in the current API
  line and selected runtime;
- `UNSUPPORTED`: the capability is known but not provided by the selected
  runtime;
- `EXPERIMENTAL`: available only under explicit PREVIEW/experimental policy,
  with no stable compatibility implication;
- `UNAVAILABLE_CONTEXT`: the capability may be supported but cannot be used in
  the current public target, lifecycle phase, session, permissions, or runtime
  context.

Current `target-capabilities.json`, exact adapter feature states, and injected
runtime metadata are suitable internal inputs to that future abstraction. They
are not themselves the public discovery API. In particular, an experimental
capability identity is not a stable API promise; promotion requires an
explicit stable identity and compatibility decision.

## Runtime ownership contract

Any future public runtime API must preserve the current ownership model:

- live mutable Minecraft state remains owned by its documented owner thread;
- off-thread work receives only immutable, copied, detached, or explicitly
  worker-owned inputs;
- commits to live state cross an explicit deterministic owner-thread boundary;
- every runtime object belongs to an explicit session/lifecycle and becomes
  unusable after that session closes;
- cancellation, queueing, preparation, commit work, and shutdown are bounded;
- callers cannot create uncontrolled Sculk threads or receive an internal
  executor, queue, worker, or thread-pool handle;
- no implicit process-wide mutable singleton stores session state;
- callbacks and events declare their execution context, ordering, reentrancy,
  cancellation, and post-close behaviour.

A future API may offer bounded submission or scheduling abstractions, but the
implementation owns executors and lifecycle enforcement. There is no public
callback or event API in 1.0.0.

## Installer and process boundary

The 1.0.0 installer boundary consists of the implemented command-line
arguments, exit codes, console output, and the bounded JSONL stream used by the
Java installer tooling. This bounded JSONL contract remains separate from
in-process Java API compatibility.

That wire contract is `PROCESS_PROTOCOL`; `SculkInstaller` is a
`TOOLING_BOUNDARY`; installer services, command records, event records,
transaction coordinators, recovery classes, and diagnostics are
`INTERNAL_IMPLEMENTATION`. None may be linked as a supported Java installation
API.

No `io.sculk.api.install` namespace is reserved in 1.0.0. If programmatic
installation is later justified, it must be a deliberately versioned API
artefact that exposes stable Sculk requests/results and delegates to the
transactional implementation without weakening its security, ownership,
recovery, or process guarantees.

## Version domains

The following versions are independent and must not be inferred from one
another:

| Domain | Rule |
| --- | --- |
| Sculk product version | Versions the complete product and release, such as `1.0.0`. It does not confer compatibility on internal Java classes. |
| Supported Java API artefact version | Does not exist for 1.0.0. A future artefact declares its own compatibility version and support policy. |
| Sculk-owned schema/format version | Each manifest, metadata, journal, report, or other encoded contract owns its `schemaVersion` independently and begins at `1`. |
| Exact Minecraft target/source version | Selects one exact adapter and verified Mojang artefact. It is neither a Sculk API nor product version. |
| Installer process-protocol version | The installer owns its bounded event schema independently of product, schema, and Minecraft versions. |

This boundary freeze increments none of them.

## Kotlin SDK

The Kotlin SDK is architecture-only and deferred. If introduced, it must be a
thin, separately versioned wrapper over the stable Java API. It may add
idiomatic Kotlin types or builders but must not fork capability semantics,
lifecycle ownership, threading, cancellation, error handling, or Minecraft ABI
translation. Sculk 1.0.0 adds no Kotlin compilation, Gradle plugin, coroutine
dependency, DSL, source tree, or artefact.

## Sculk Script

Sculk Script is explicitly deferred because no current MVP requirement defines
a safe language or host contract. A future design must:

- cross stable supported Sculk APIs rather than Minecraft or internal Java ABI;
- use bounded execution, memory, scheduling, cancellation, and recursion;
- require explicit permissions and capability grants;
- deny release/signing secrets and arbitrary internal class access;
- avoid unrestricted dynamic classloading;
- use deterministic, independently versioned serialised contracts where state
  or messages cross a boundary, with the first public schema numbered `1`.

No interpreter, parser, VM, scripting engine, loader, or script package ships
in 1.0.0.

## Compatibility and extension policy

Sculk 1.0.0 does not guarantee compatibility for:

- internal Java class, package, constructor, method, field, annotation, record,
  enum, exception, or reflective names;
- patcher implementation ABI, patch operations, bytecode transformers, or
  inspection helpers;
- exact adapter Java types, manifest implementation models, overlay ABI
  selectors, class hashes, descriptors, or offsets;
- overlay package/class layout, injected hook signatures, runtime bootstrap
  classes, Minecraft ABI wrappers, or PREVIEW renderer implementation;
- internal capability constants, diagnostics representations, telemetry, or
  report implementation classes;
- installer service, transaction, recovery, command, result, or event classes;
- release/signing implementation, origin validation implementation, or
  security-gate class layout.

Compatibility is promised only for an explicitly documented public product,
CLI, serialised, or process boundary according to that boundary's own version
and policy. No broad third-party extension API, Java SPI, plugin loader, Kotlin
SDK, or Sculk Script environment exists in 1.0.0.
