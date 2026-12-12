# Exact Minecraft adapters

This document defines Sculk's internal boundary for Minecraft release churn. It
is architecture for the Sculk 1.0.0 runtime and patcher, not a public modding or
extension API. Adapter manifests, capability names, overlay classes, and patch
contracts remain private implementation details.

## Dependency direction

Minecraft knowledge must flow in one direction:

```text
Sculk feature and runtime policy
  -> internal stable capability
       -> exact Minecraft adapter
            -> one exact Minecraft artefact and implementation
```

Feature policy asks whether a selected adapter supplies a capability. It does
not inspect Minecraft version strings, probe for classes, guess a renderer, or
catch a linkage failure and try another implementation. Stable capability code
must not import Minecraft classes. Minecraft-facing code belongs to source roots
explicitly owned by an exact adapter.

An adapter is selected before patch planning, overlay compilation, or runtime
assembly. There is no nearest-version match, release-line fallback, prefix
match, or inference that an ABI observed in 26.1 is valid in 26.2. Generic
reflection-based discovery and fuzzy bytecode matching are not compatibility
mechanisms.

## Current source matrix

The authoritative selection is `manifests/supported-versions.json`. All rows
provide both `CLIENT` and `SERVER`; the client includes its integrated logical
server. These are exact configured sources, not automatically updated upstream
channels.

| Sculk Minecraft target | Exact official client/server source | Selection |
| --- | --- | --- |
| 26.4 | 26.4 | Recommended stable |
| 26.3 | 26.3 | Stable |
| 26.2 | 26.2 | Stable |
| 26.1.2 | 26.1.2 | Stable |
| 26.1.1 | 26.1.1 | Stable |
| 26.1 | 26.1 | Stable |

For each target row `<version>`, the owned patch sources are
`patches/client/<version>/`,
`patches/components/integrated-logical-server/<version>/`, and
`patches/server/<version>/`. Their adjacent `adapter.json` files enumerate the
actual shared and exact overlay source files. Templates are resolved into each
version's pinned contract; they are not substitutes for those exact sources.
The matrix contains 18 component adapters and 20 distinct baseline capabilities.

The 26.4 adapter targets RenderPearl's Minecraft pipeline wrapper and boolean
mesh-task cancellation. In 26.4, the splash uses `GuiPipeline.TEXTURED`
and the optional graphics passes compile their pipelines for the active
RenderPearl subpass. Item tooltip styling hooks the shared component conversion
method. Its resource pack must accept exact format `104.0`.
The installed shared GUI pack may retain the stable pack's declared range only
when all assets and non-range metadata are identical; this does not broaden
Minecraft bytecode or adapter compatibility.

## Identity and layout

Each component patch-set directory is also one exact adapter directory:

```text
patches/client/<minecraft-version>/
  adapter.json
  patch-set.json
  runtime.properties

patches/components/integrated-logical-server/<minecraft-version>/
  adapter.json
  patch-set.json
  runtime.properties

patches/server/<minecraft-version>/
  adapter.json
  patch-set.json
  runtime.properties
```

The exact adapter key is the complete tuple:

```text
(
  minecraftVersion,
  officialSourceVersion,
  target,
  component,
  side
)
```

`target` is only `CLIENT` or `SERVER`. `component` distinguishes
`client-frontend`, `integrated-logical-server`, and
`dedicated-logical-server`. `side` is the Mojang artefact side, so both client
components bind to the one verified client artefact while the dedicated
component binds to the verified server artefact. Matching class names or patch
steps cannot substitute for a mismatched tuple.

The resolved adapter also binds these derived facts:

- the release or PREVIEW source channel derived from `officialSourceVersion`
  and confirmed against verified Mojang metadata;
- the exact Mojang artefact identity, including side, expected SHA-1, and size;
- the target composition declared by `manifests/supported-versions.json`;
- the adjacent patch-set identity and runtime metadata;
- the ordered `overlaySourceRoots` used to compile that component;
- the adapter's render and overlay-ABI declarations.

These are consistency constraints, not alternative sources of truth. A
disagreement among `adapter.json`, `patch-set.json`, `runtime.properties`, the
supported-version composition, or verified Mojang metadata fails adapter
resolution before mutation.

### Responsibilities of the adjacent files

`adapter.json` locates the bounded adaptation surface. It binds the derived
exact key, the expected resolved patch contract, ordered overlay inputs,
explicit render capabilities, and named overlay ABI variants.

`patch-set.json` owns the ordered, exact transformations and the verified
official input identity. Templates may reduce repetition, but they do not make
their Minecraft ABI portable.

`runtime.properties` owns the capability metadata embedded for that exact
component. It must agree with the adapter and with target-specific runtime
metadata rules.

Every source root that contains Minecraft-facing code must appear in the
adapter's ordered `overlaySourceRoots`. This includes roots whose path contains
`shared`. Sharing a source file is permitted only when every consuming adapter
explicitly lists it and thereby acknowledges the same source as an input to its
own exact ABI contract. Directory placement, successful compilation for one
release, or a shared class hash never implies compatibility with another
release or target.

An ordered overlay input may also name one exact `.java` file. The 26.4 adapter
uses explicit shared files plus its own typography implementation because the
old `Tab.getTabTitle()` API is absent. Its `renderpearl-minecraft-pipeline`
profile binds Minecraft's pipeline wrapper to the RenderPearl device API, and
`section-task-boolean-cancellation-queue` binds the inspected boolean field.
Neither profile selects or implements a graphics backend.

`removedSteps` removes explicitly named inherited steps before overrides. A
missing, repeated, or subsequently overridden removed identifier fails closed.
PREVIEW deltas and exact feature implementation groups must account for the
resolved changes; removing a patch operation cannot silently remove a capability.

## Resolved patch contract

Patch inheritance is a source-authoring convenience. Before a patch can run,
Sculk resolves template inheritance, exact-version overrides, substitutions,
and locally declared steps into one ordered concrete patch-step contract. The
adapter's `expectedResolvedPatchContractSha256` is the SHA-256 of the canonical
fully resolved patch-step contract.

The hash has two purposes:

1. a shared template cannot silently change an exact adapter; and
2. reviewing an adapter requires acknowledging the concrete contract that will
   execute, rather than only its small override file.

Any mismatch fails closed before patch transformation. Updating the expected
hash is a review decision after inspecting the resolved change; it is not an
automatic recovery action.

This hash covers the resolved patch-step contract only. The generated adapter
fingerprint and compatibility matrix separately bind adapter identity, official
artefact facts, runtime capabilities, render declarations, overlay ABI facts,
and overlay source roots. Neither hash proves that Mojang's bytes contain the
declared ABI. Exact class hashes, member descriptors, opcodes, instruction
offsets, transformation counts, and overlay ABI verification against the
verified official artefact remain required.

## Capability parity and ABI variation

Stable feature parity and exact ABI parity are different rules:

- all supported stable versions expose the same active Sculk feature set for a
  given public target;
- each version and component resolves its own concrete Minecraft ABI contract;
- exact class names, descriptors, offsets, nested-jar locations, and adapter
  source roots may differ where Minecraft requires it;
- no stable adapter inherits ABI evidence from another stable adapter;
- a PREVIEW adapter inherits the stable product baseline only where its
  explicit capability declaration says so, and may declare reviewed deltas.

Consequently, equality of stable capabilities does not require equality of
patch steps, and equality of patch-step IDs does not establish ABI
compatibility. PREVIEW-only capabilities must remain in PREVIEW adapter and
matrix rows; a global union must never make them visible to stable targets.

Every adapter declares capabilities honestly. `unsupported` is a valid and
useful result; it is safer than installing code that assumes an unverified ABI.

## Render capability model

Client adapters describe rendering with four independent fields:

```text
render.rendererApi
render.backendIdentity
render.shaderDialects
render.features
```

`rendererApi` identifies the Minecraft/Mojang API contract used by the exact
adapter, such as the relevant Blaze3D or RenderPearl surface. It is not the same
thing as the GPU backend.

`backendIdentity` records the active backend only when it is discoverable from
reliable runtime or inspected-artefact evidence. When it is not discoverable,
the value must remain explicitly unknown rather than being inferred from API
packages, operating system, shader syntax, or historical behaviour.

`shaderDialects` identifies the source/resource languages and conventions the
adapter consumes. A GLSL resource is evidence of a GLSL-facing resource
contract; it is not by itself evidence that the runtime backend is OpenGL.

`features` maps kebab-case feature IDs to one of these states:

- `supported`: the exact adapter contract and required runtime path are active;
- `experimental`: the exact adapter supplies the path, but use requires the
  explicit experimental/PREVIEW policy for that selected version;
- `unsupported`: the adapter does not supply the feature and callers must not
  enter its Minecraft-facing path.

The initial render feature IDs include:

- `world-supersampling`;
- `distant-rendering`;
- `terrain-texture-sampling`;
- `extended-distance-section-fade`.

No document, adapter, or test should predict that OpenGL will disappear in a
particular Minecraft release. A future renderer change is recorded only after
inspection of that exact artefact. The current source tree has GLSL shader
resources and Mojang render-API dependencies, but no direct production-overlay
dependency on `org.lwjgl.opengl`; that observation is not a claim about the
backend beneath Mojang's API.

### Feature gating

Supersampling and distant rendering are capability consumers, not renderer
detectors.

For `world-supersampling`, the client policy may expose or enable the option
only when the exact adapter's feature state permits it and the embedded runtime
contains `client.rendering.world-supersampling`. An `unsupported` state omits or
rejects the option deterministically and never calls the supersampling render
adapter. A runtime rendering failure may still disable an otherwise supported
feature for that session, but it cannot promote an unsupported feature.

For `distant-rendering`, hooks and runtime dispatch require the exact adapter's
feature state and `client.rendering.distant-rendering`. Absence disables or
rejects the feature with a stable reason before renderer calls. It must not fall
back to an OpenGL-specific path, infer support from render distance, or use the
presence of RenderTarget-like classes as proof.

`experimental` is never treated as `supported` by default. It becomes usable
only through the explicit experimental/PREVIEW selection policy for the same
adapter key. This prevents PREVIEW-only render work from leaking into stable
client rows or runtimes.

## Overlay ABI declarations

The `overlayAbi` object names recurring source-shape decisions that otherwise
become hidden version checks:

- `screenAccess` selects the exact active-screen ownership/access contract;
- `chunkPacketAccessor` selects the exact client packet-buffer access shape;
- `windowIconResources` selects the exact resource interface used by the
  window-icon adapter;
- `meshQueue` selects the exact Minecraft mesh-queue integration shape.

These names select exact, maintained implementations. They are not fuzzy
profiles that probe until something compiles. Unsupported values fail before
stub generation or overlay compilation.

Synthetic compiler stubs are a compile-time aid, not ABI evidence. The stub
catalogue must be selected from the resolved adapter and must model only the
declared exact overlay ABI. Final verification still resolves every owned
Minecraft/Mojang class, method, and field reference against the verified
official runtime bytes.

## Compatibility matrix

Verification generates:

```text
build/reports/sculk/minecraft-compatibility-matrix.json
```

The matrix is derived from the supported-version catalogue, exact adapters,
resolved patch manifests, and adjacent runtime metadata. It is build output,
not a hand-maintained authority. Its rows expose enough information to audit
each exact adapter: identity and source channel, Mojang side and artefact
identity, patch-set identity and resolved-contract hash, runtime capabilities,
render API/backend/dialects/features, overlay ABI choices, ordered source roots,
and an adapter fingerprint over those facts.

Generation uses canonical field and row ordering, so identical inputs produce
byte-identical output. Verification rejects missing, duplicate, mismatched, or
orphan adapters; unacknowledged source roots; capability disagreements; and
PREVIEW deltas that appear in stable rows. Matrix generation is part of normal
repository verification.

The matrix describes declared and structurally verified compatibility. It does
not promote `inspected` or `builds` evidence to `boots` or `validated`, and it
does not replace exact manual smoke evidence.

## Audit inventory and bounded ownership

The following inventory records where Minecraft assumptions exist and the
boundary that owns them. It is a routing map for future audits, not permission
to broaden patch matching.

| Assumption | Current locations and examples | Exact adapter boundary |
| --- | --- | --- |
| Exact Minecraft classes and nested jars | `patches/templates/*.json` and every exact `patch-set.json` declare `targetClass`, copied class targets, and `containerJar` paths. | The resolved patch contract binds every class and container path for one adapter key; transformation rejects missing entries. |
| Methods and descriptors | Patch steps declare `methodName`, `methodDescriptor`, invoked owner/name/descriptor, hook owner/name/descriptor, and replacement stack shape. | Exact patch decoding and transformation require one compatible match. No descriptor fallback crosses adapters. |
| Fields and descriptors | Exact field-access steps name opcode, owner, field, descriptor, replacement method, and offset. Startup render pipelines and render-target selection are examples. | The concrete resolved contract and class hash bind the field use; the transformer rejects missing, moved, or ambiguous accesses. |
| Bytecode offsets and instruction sequences | Per-version steps and overrides contain expected offsets, opcodes, constants, nearby structural context, and class SHA-256 values. | `expectedResolvedPatchContractSha256` acknowledges the complete resolved step set; bytecode verification still checks the exact official class and exactly one transformation. |
| Client screen implementation | Focus ownership uses `ContainerEventHandler`, `Screen`, and per-version `SculkActiveScreenAccess`; options and startup branding touch `VideoSettingsScreen`, `LoadingOverlay`, and active-screen owners. | The client-frontend adapter declares `overlayAbi.screenAccess`, exact screen hooks, and ordered source roots. A screen ABI from another version cannot satisfy it. |
| Client packet and mesh implementation | Per-version `SculkClientChunkPacketAccess`, shared chunk decode code, Minecraft mesh queue adapters, and their exact hooks depend on packet and renderer class shapes. | `overlayAbi.chunkPacketAccessor` and `overlayAbi.meshQueue`, plus exact patch steps and actual-byte overlay ABI verification, own the variation. |
| Window icons and resource interfaces | The two exact icon adapters differ between `PackResources` and `PackMetadataResources`; exact invocation offsets remain version-specific. | `overlayAbi.windowIconResources`, source-channel facts, exact descriptors, and per-adapter offsets bind the selected implementation. |
| Integrated server implementation | `patches/templates/integrated-logical-server-foundation.json`, exact component manifests, `overlays/shared-integrated-server`, and `overlays/components/integrated-logical-server/<version>` own integrated lifecycle hooks. | A distinct `(client, integrated-logical-server, client side)` adapter owns the hooks even though it shares the official client artefact and logical-server policy. |
| Dedicated server implementation | `patches/templates/server-bootstrap.json`, exact server manifests, `overlays/shared-server`, and `overlays/server/<version>` own dedicated startup/lifecycle hooks and nested-server-jar paths. | A distinct `(server, dedicated-logical-server, server side)` adapter prevents integrated or client ABI evidence from satisfying the dedicated target. |
| Shared logical-server Minecraft code | `overlays/shared-logical-server-minecraft` imports Minecraft packet, chunk, and server classes for both logical-server compositions. | This remains an intentional sharing seam. Each integrated and dedicated adapter must list the root in `overlaySourceRoots`, resolve its own patch contract, and pass ABI verification independently. Sharing is explicit acknowledgement, never inferred ABI. |
| Rendering internals | Per-version `SculkRenderPipelines`, the exact 26.3 render facade/runtime classes, RenderTarget/RenderSystem/RenderPearl references, loading-overlay pipeline fields, and render hooks. | `render.rendererApi`, explicit feature states, exact render patch steps, overlay source roots, and ABI verification localise the dependency to the client adapter. |
| Shader and OpenGL assumptions | `patches/client/26.3/shaders/**/*.fsh` and `*.glsl` encode shader dialect/resource expectations. There are no direct production-overlay `org.lwjgl.opengl` calls in the current tracked source. | `render.shaderDialects` records the shader contract; `backendIdentity` remains separately evidence-based. Raw backend calls introduced later must be adapter-owned or rejected from stable policy. |
| Target-specific overlay selection | `OverlayCompiler`, versioned overlay roots, shared component roots, and exact component roots determine which sources compile together. | The adapter's ordered `overlaySourceRoots` is the selection authority. A hard-coded compiler version/component switch is a migration seam and must not become a second catalogue. |
| Synthetic Minecraft stub profiles | `MinecraftOverlayStubCatalog` currently models differences such as Blaze3D versus RenderPearl packages and active-screen ownership. | Stub generation consumes the exact adapter's render and `overlayAbi` declarations. Remaining shared stub text is acceptable only when selected and acknowledged by every adapter that uses it. |
| Specialised policy verification | `ClientIconPatchPolicyVerifier`, target parity checks, patch contract verification, runtime metadata verification, and overlay ABI verification encode cross-file invariants. | These verifiers validate adapter facts; they must not maintain an independent version-to-ABI lookup or infer future compatibility. |
| Runtime capability metadata | Per-component `runtime.properties`, shared bootstrap classes, and `manifests/target-capabilities.json` describe active runtime behaviour. | Adapter resolution requires exact agreement. Stable parity compares capabilities; PREVIEW differences remain explicit per adapter and matrix row. |
| Public composition and support evidence | `manifests/supported-versions.json`, validation status, and manual smoke evidence select components and record evidence. | Composition selects exact adapter keys. Capability/ABI verification does not raise runtime support status without exact target evidence. |

Some Minecraft-facing Java remains under shared overlay roots, and some exact
patch steps remain authored in shared templates. Those are deliberate migration
seams, not stable Minecraft abstractions. They are allowed only because every
adapter explicitly acknowledges the source roots and the fully resolved patch
contract. If a new release cannot make that acknowledgement truthfully, fork
the Minecraft-facing source or patch step into its exact adapter rather than
adding conditional version logic to shared feature policy.

## Adding a newer exact Minecraft source

Use this checklist for every public target and internal component required by
the supported-version composition:

1. Add the release as `discovered`; do not copy an existing support level or
   smoke evidence.
2. Acquire and inspect the exact official artefact through the central artefact
   lifecycle. Record the exact official source version, Mojang side, SHA-1, and
   size, and confirm the release/PREVIEW source channel from Mojang metadata.
3. Create one adjacent `adapter.json`, `patch-set.json`, and
   `runtime.properties` for each required component. Never point the new
   supported-version entry at another release's adapter directory.
4. Inspect every required class, method, descriptor, field, opcode, constant,
   offset, nested-jar path, and class hash. Copying an older value is not
   inspection.
5. Choose every `overlayAbi` value explicitly. List all `overlaySourceRoots` in
   compilation order, including shared roots. Fork a Minecraft-facing shared
   source when the new ABI cannot satisfy it exactly.
6. Record `render.rendererApi`, an evidence-based or unknown
   `render.backendIdentity`, the observed `render.shaderDialects`, and an
   explicit state for every known render feature. Do not extrapolate a backend
   roadmap from the version number.
7. Align runtime capabilities with the adapter. Preserve stable feature parity
   for a stable release, or record reviewed PREVIEW deltas without changing
   stable rows.
8. Resolve inheritance and overrides, inspect the concrete ordered patch plan,
   and set `expectedResolvedPatchContractSha256` to the reviewed canonical
   contract.
9. Compile only the adapter-declared overlay roots, then verify owned class,
   method, and field references against the verified official bytes. A
   successful synthetic-stub compile is insufficient.
10. Run negative tests for a missing required ABI, cross-target/component
    isolation, deterministic feature rejection when a capability is absent,
    and PREVIEW-only capability isolation.
11. Generate and inspect
    `build/reports/sculk/minecraft-compatibility-matrix.json`; confirm that the
    new rows are complete, deterministic, and contain no orphaned adapter.
12. Run targeted tests, normal repository verification, exact target-parity
    validation, packaging checks, workspace hygiene, and
    `verifyNoMinecraftArtifacts`. Promote support status only to the level
    demonstrated by exact build, boot, and smoke evidence.
