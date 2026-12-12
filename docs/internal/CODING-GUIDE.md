# Coding guide

Keep changes small, exact, and verified. Do not change runtime behaviour unless the task requires it.

Use British English (UK) for authored documentation, comments, explanatory
metadata and user-facing prose: `authorised`, `colour`, `behaviour`, `catalogue`,
`centre`, `normalise` and `serialise`. Prefer `-ise` forms consistently. Use
`licence` as a noun and `license` as a verb. Preserve existing API identifiers,
CLI flags, serialised keys, exact patch strings, paths, third-party quotations
and canonical licence text; translating those requires a separate compatibility
change. Historical logs and captured evidence retain their original bytes.

```text
public product: Sculk
public targets: CLIENT, SERVER
stable versions: 26.1, 26.1.1, 26.1.2, 26.2, 26.3, 26.4
recommended version: 26.4
```

`recommended` is an installer-selection property only: it identifies the semantically newest stable, supported Minecraft release that the installer proposes by default. The supported-version manifest must contain exactly one `recommended` entry; it must use a stable release source and `releaseOnly=true`. Older stable entries may remain `supported`, while PREVIEW and snapshot entries must never be `recommended`. Recommendation is deliberately independent of validation level, manual smoke evidence, licence approval, and release-readiness results; those are separate publication gates.

The client target composes `client-frontend` and `integrated-logical-server`; the server target composes `dedicated-logical-server`. Components are internal implementation identities and never produce additional public targets.

Use the [current source matrix](MINECRAFT-ADAPTERS.md#current-source-matrix)
and each adjacent `adapter.json` to identify the actual patch and overlay inputs.
Do not describe a newer upstream snapshot as implemented merely because it exists.

Requested launcher organisation may update `lastUsed` for verified Sculk-owned
profiles through the guarded transaction, with the previous profile document
backed up. Preserve vanilla and unverified profiles. Last-played sorting can
change again after a user launches an older version.

Each source GUI pack uses the exact resource format of its own client as
`max_format`. The shared installed GUI pack preserves both format ranges when
its asset bytes and all non-range metadata match. Exact
26.4 uses resource format 104.0. Do not suppress incompatibility
warnings or extend claims to changed assets.

Do not guess hook points, silently reuse another release's patch set, promote build success into runtime readiness, add broad transforms where exact matching is available, or mutate user files from read-only commands. Official inputs must be acquired through the central artefact session.

Logical-server parallel work is default-active infrastructure shared by the integrated and dedicated components. Submit only immutable, copied, detached, or worker-owned inputs. Keep one bounded session worker budget, preserve stable submission-order commits, mutate live Minecraft state only in the exact owner-thread drain, and join workers before server shutdown continues. Queue pressure may select an explicit serial fallback; wrong-thread access and internal preparation or commit defects fail the runtime. Never dispatch whole-level ticking to workers.

Client window icons are source-channel driven. `officialSourceVersion` selects release artwork for stable inputs and PREVIEW artwork for snapshots, pre-releases, and release candidates; verified Mojang metadata must agree with that classification before the source jar is accepted. The shared client template owns the private icon resources and the `Window.setIcon` adapter semantics, while every exact client version must override `client-window-icon-apply.expectedInvokeOffset` with the inspected invocation offset. Never copy an older offset without verifying it against the newly leased official jar: the exact invoke replacement must fail closed when Mojang moves or changes the call.

Startup branding preserves the complete vanilla `LoadingOverlay` lifecycle, geometry, progress, alpha, and fade timing. `officialSourceVersion` selects an owned release or PREVIEW Sculk resource: stable inputs add `textures/gui/title/sculk.png` with `#081820` background and `#20F8FF` progress; snapshots, pre-releases, and release candidates add `textures/gui/title/sculk-preview.png` with the exact RGB inverse of the atlas and colours while preserving atlas alpha. Retarget the exact static logo identifier to the selected owned resource, leave Mojang's `mojangstudios.png` resource untouched, and replace only the exact RGB constants used to initialise both vanilla background variants and draw the progress bar. Both exact logo draw sites select the owned `SCULK_LOGO` field, which selects Minecraft's standard textured alpha pipeline (`GUI_TEXTURED` on older adapters and `GuiPipeline.TEXTURED` on the newer GUI ABI). Mojang's `SRC_ALPHA, ONE` logo blend clips PREVIEW artwork against its pale background. Do not inject startup timers, texture loaders, crossfades, or draw-call hooks. Every version must provide its inspected logo-field offsets and the matching pipeline descriptor and fail closed when either moves.

The workspace threat model protects Sculk-owned mutations from path traversal, linked roots, link-bearing parent paths, interrupted Sculk transactions, and concurrent cooperating Sculk commands. Artefact-producing commands acquire the non-blocking lock at `build/locks/sculk/workspace-artifacts.lock`; contention fails closed instead of waiting. Revalidate paths with `NOFOLLOW_LINKS` immediately before mutation. Tree deletion is descriptor-relative when the filesystem provider supplies `SecureDirectoryStream`; the fallback revalidates every deletion and never follows a final link. This substantially narrows TOCTOU exposure, but it is not a claim of complete protection against a privileged or uncooperative process racing filesystem replacements on providers—especially Windows providers—that do not expose secure directory handles.

Use the focused checks below; `clean` is unnecessary for normal verification.
When requested runtimes already exist, pass their exact
`sculkRetainedRuntimeVersions` list to `check` and hygiene as described in the
[development workflow](DEVELOPMENT-WORKFLOW.md#local-validation). Inspect the
same retention policy in a dry run before applying workspace cleanup.

```powershell
.\gradlew.bat --console=plain --dependency-verification=strict check
.\gradlew.bat --console=plain :patcher:runTests
.\gradlew.bat --console=plain workspaceHygiene -PsculkHygieneMode=apply verifyNoMinecraftArtifacts
```
## Mouse navigation focus

The client focus patch belongs at the focus owner in the exact vanilla `ContainerEventHandler.mouseClicked(MouseButtonEvent, boolean)` path. Vanilla first dispatches the child click, then queries `shouldTakeFocusAfterInteraction()`, then writes the child into the container through `setFocused(GuiEventListener)`. A navigation button can therefore replace the active screen during its click callback before vanilla writes focus back into the old parent.

Replace only that exact post-callback `setFocused` invocation with the Sculk adapter. The adapter skips the write when the container is a `Screen` that is no longer active and otherwise delegates to vanilla `setFocused`. Keep active-screen mouse focus, child focus policy, Tab and directional traversal, keyboard/controller activation, hover, and narration unchanged. Each version must compile its own proven active-screen accessor and pin the exact event method, invocation owner, descriptor, opcode, and offset. Do not subclass buttons, track navigation epochs, hook screen setters, or retain per-widget suppression state.
