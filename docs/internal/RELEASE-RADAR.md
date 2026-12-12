# Sculk Release Radar

`sculk-release-radar` is Sculk's first-party update, lifecycle, supply-chain,
and Minecraft compatibility intelligence tool. It is a manual release
maintenance command, not a generic dependency bot. It does not add Dependabot,
Renovate, an update SaaS, or a scheduled update workflow.

## Commands and mutation boundary

The primary command is dry/read-only by default:

```powershell
.\gradlew.bat releaseRadar
```

The only mutation selector is explicit:

```powershell
.\gradlew.bat releaseRadar -PsculkReleaseRadarMode=apply
```

The supported scopes all delegate to the same Node ESM engine:

```text
releaseRadar
releaseRadarToolchain
releaseRadarDependencies
releaseRadarActions
releaseRadarMinecraft
releaseRadarMinecraftStable
releaseRadarMinecraftPreview
```

`releaseRadarTest` is the fixture-only, no-network regression suite. It is part
of `check`. The live tasks are deliberately not dependencies of `build`,
`check`, `releaseReadiness`, installer commands or deferred installation tooling.

Dry mode computes the complete mutation plan but writes only ignored reports:

```text
build/reports/sculk/release-radar.json
build/reports/sculk/release-radar.md
build/reports/sculk/release-radar-<scope>.json
build/reports/sculk/release-radar-<scope>.md
```

Apply mode permits only policy-classified changes and only paths matching the
tracked allowlist. It prepares every text or binary result before writing,
rejects changed preconditions and linked paths immediately before each write,
and rolls back only bytes still owned by the transaction if a later write
fails. Report paths are contained across filesystem volumes and reject linked
existing parents or destinations. If any selected official upstream is
unavailable or invalid, the complete apply is blocked; it never treats an
outage as `CURRENT` and never performs a partial apply around an unavailable
source.

When a Maven declaration changes, Gradle remains the authority for its
generated lock and verification state. Regenerate both after the controlled
pin change, using only the affected projects, and inspect the diff:

```powershell
.\gradlew.bat `
  --no-daemon `
  --no-parallel `
  --max-workers=1 `
  --console=plain `
  --write-locks `
  --write-verification-metadata sha256 `
  :patcher:dependencies `
  :installer:dependencies
```

This is a required continuation of a Maven apply, not permission to hand-edit
dependency locks or fabricate artefact hashes.

## Architecture

The implementation is dependency-free Node ESM under
`tools/release-radar/`:

```text
cli.mjs
  -> engine.mjs
       -> repository-state.mjs
       -> policy.mjs
       -> sources/*
       -> analyzers/*
       -> apply.mjs
       -> output/*
```

`repository-state.mjs` uses Git-aware discovery and reads current pins from the
authoritative Gradle, workflow, manifest, patch-set, runtime, and licence
files. `manifests/release-radar-policy.json` contains rules and review/apply
classes; it does not duplicate the repository's current exact versions.

Every versioned result uses three distinct values:

```text
CURRENT PINNED
LATEST ALLOWED BY POLICY
LATEST UPSTREAM
```

A disallowed major or feature line is retained as an upstream review and does
not make the current allowed line look outdated.

## Status model

The machine report uses these stable statuses:

```text
CURRENT
UPDATE_AVAILABLE
SECURITY_UPDATE
EOL
EOL_APPROACHING
POLICY_VIOLATION
MAJOR_POLICY_REVIEW
RUNTIME_COMPATIBILITY_REVIEW
ADAPTER_REBASE_REQUIRED
PREVIEW_REBASE_AVAILABLE
PREVIEW_STAGE_ADVANCE
NEW_DEVELOPMENT_LINE
STABLE_PROMOTION_REVIEW
UPSTREAM_UNAVAILABLE
UPSTREAM_INVALID
UNVERIFIED
APPLY_BLOCKED
```

Review reasons and blockers are separate fields. No confidence percentage is
used.

## Official upstreams

The source adapters use only policy-allowlisted HTTPS origins:

- Eclipse Adoptium's official API for Temurin GA release and archive metadata;
- Gradle's official version/distribution metadata, distribution SHA-256, and
  wrapper SHA-256;
- Node.js's official distribution index and the official `nodejs/Release`
  lifecycle schedule;
- Maven Central metadata for dependencies discovered from tracked Gradle
  source;
- GitHub's official HTTPS Git smart-reference advertisement for action release
  tags and their exact peeled commit SHAs;
- the official `actions/runner-images` tag stream for report-only runner image
  observations;
- Mojang's official launcher version manifest and exact version metadata.

Node.js is used only for dependency-free developer tooling.

## Network and supply-chain rules

The shared network client enforces HTTPS, exact origin allowlisting, manual
redirect handling with every hop revalidated, bounded redirect count, bounded
timeout, bounded response bytes, strict UTF-8, and strict JSON parsing that
rejects duplicate keys and trailing data. Source adapters reject duplicate or
conflicting identities and malformed checksums. Downloaded content is never
executed, and upstream-derived strings are never interpolated into shell
commands.

Failures remain distinguishable as network unavailability, schema failure,
integrity failure, or upstream ambiguity. Release Radar has no tracked cache.

GitHub Actions remain pinned to complete 40-character commit SHAs. A selected
stable release is resolved to its exact peeled commit, including repositories
used through an action subpath; apply never emits a mutable `@vN` reference.
The current pin must itself be an advertised stable release, replacement
selection cannot downgrade it, and an adjacent version comment is synchronised
with the exact selected release tag when the SHA advances. Runner aliases such
as `ubuntu-latest` and matrix-selected images are report-only in the MVP.

## Toolchain, lifecycle, dependencies, and licensing

Temurin policy permits only Eclipse Temurin GA in Java feature line 26. A newer
feature line is a review, not an allowed update. Exact build-toolchain changes require owner review; no Java runtime redistribution is part of the current installer.

Gradle prereleases, milestones, RCs, and nightlies are excluded. The current
distribution URL, distribution digest, and wrapper JAR digest must first match
official metadata. A same-major stable update may then be applied with the
official distribution and wrapper digests; a major change remains a review.

Node Current never supersedes a supported LTS line. An allowed line must have
official LTS metadata on its latest release and be Active LTS or Maintenance
LTS in the official lifecycle schedule, which also distinguishes approaching
EOL and EOL. An EOL support floor may be advanced to the oldest
policy-supported LTS line. Node prereleases are excluded.

Maven dependencies are discovered from tracked Gradle Kotlin DSL source.
Snapshots, alpha, beta, milestone, and RC versions are filtered. Patch and
minor changes may be applied; major versions remain policy reviews. Strict
Gradle locks and verification metadata must be regenerated and validated after
an applied dependency change.

## Minecraft channels and candidate selection

Release Radar checks stable versions against the official Minecraft manifest.
When the catalogue has a Preview target, it also compares that target against
three maturity stages within the same release line. Precedence runs from
release candidate to pre-release to snapshot.

```text
RELEASE_CANDIDATE
    >
PRE_RELEASE
    >
SNAPSHOT
```

Candidate selection is deterministic:

1. group non-stable upstream versions by target release line;
2. choose the highest maturity stage present within one line;
3. only within that stage, choose the newest authoritative upstream version;
4. compare that candidate with the tracked exact PREVIEW;
5. ignore a same-line lower-stage candidate as a regression;
6. report a newer release line separately as `NEW_DEVELOPMENT_LINE`.

Stage precedence never compares unrelated lines. An RC for the tracked line is
not displaced by a snapshot for another line. The exact transition is retained
as one of:

```text
SNAPSHOT_ADVANCE
SNAPSHOT_TO_PRE_RELEASE
PRE_RELEASE_ADVANCE
PRE_RELEASE_TO_RELEASE_CANDIDATE
RELEASE_CANDIDATE_ADVANCE
RELEASE_CANDIDATE_TO_STABLE
```

Direct snapshot-to-RC and snapshot/pre-release-to-stable observations are also
kept explicit when upstream skips an intermediate stage.

Stable releases are separate from PREVIEW maturity. Existing stable support is
preserved. A final stable matching the tracked PREVIEW line enters the stable
promotion pipeline and is never assumed byte- or behaviour-identical to its RC
or pre-release.

## Minecraft compatibility and apply

Release Radar derives the comparison scope from the resolved Sculk patch
contracts. It records touched classes, methods, descriptors, opcodes, invoke
owners/names/descriptors/offsets, resources, shaders, component identity,
Mojang side, expected official SHA-1/size, overlay ABI inputs, and Minecraft's
required Java major.

Compatibility is reported independently for:

```text
client frontend
integrated logical server
dedicated logical server
```

The classifications are:

```text
EXACT_COMPATIBLE
METADATA_ONLY_DELTA
PATCH_CONTEXT_DELTA
ABI_DELTA
RESOURCE_DELTA
JAVA_RUNTIME_DELTA
SEMANTIC_REVIEW_REQUIRED
UNSUPPORTED
```

An unchanged verified artefact is exact. A changed artefact is never called
compatible merely because its version is newer: without exact touched-surface
proof it is `SEMANTIC_REVIEW_REQUIRED`, with a precise inspection/rebase plan.
Only exact or metadata-only current-line PREVIEW changes are mechanically
applyable. Patch-context changes require a separately proven bounded rebase;
ABI, resource, Java-runtime, semantic, and unsupported results are blocked.

Release Radar verifies each exact Mojang version-metadata document against the
launcher manifest SHA-1 and requires its type and identity to agree with that
manifest. It validates all three logical component families for every current
stable version as well as the tracked PREVIEW, reads metadata only, and never
stores Minecraft JARs. Any follow-up compatibility inspection must use Sculk's
central artefact session, ephemeral lease, retention policy, and
workspace-hygiene closeout.

## Source identity and evidence

Every applied tracked mutation changes canonical source identity and
invalidates source-bound automated and manual evidence. Release Radar never
creates a source-freeze commit, validation evidence, manual smoke PASS, tag,
publication, or legal approval.

After a Release Radar update, the release sequence is:

```text
independent Release Radar audit
-> new source freeze
-> new canonical identity
-> automated stable validation
-> owner manual smoke
-> evidence-only commit
-> final releaseReadiness
-> separate tag authorisation
```
