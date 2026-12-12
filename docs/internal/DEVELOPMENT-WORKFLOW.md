# Development workflow

This document covers repository-local build, validation, and release automation. Version-control publication remains an explicit owner action; repository tooling does not configure a personal identity, create work branches, commit changes, fetch remote refs, or push revisions.

## Repository workflow

Sculk has two explicit repository phases. Moving from one phase to the other is
an owner-authorised publication decision; repository automation never creates,
updates, or deletes branches or tags.

### Phase 1: private pre-publication development

Before the first public Sculk 1.0.0 repository and release are created, the
local repository may remain main-only. The local `main` branch may contain the
unfinished development state. Building from source requires no additional branches.

The pre-publication exception changes only which local branches must already
exist. It does not weaken the public ruleset template or authorise a public
release before every release-readiness gate passes.

### Phase 2: public GitHub development

Public development begins when the first public Sculk 1.0.0 repository and
release are created. Its permanent branches are:

```text
develop               normal integration and development state
main                  stable and release state
```

When the owner explicitly authorises a temporary work branch, its name describes
the intended result using the [change conventions](../development/CHANGE-CONVENTIONS.md):

```text
codex/<verb>-<object>[-<qualifier>]
```

Use 2–8 words and at most 70 characters including the prefix. Dates and daily
counters are retired. The canonical public promotion path is:

```text
codex/<description> -> develop -> main -> X.Y.Z
```

Only `codex/*` branches matching the exact grammar may promote to `develop`, and
only `develop` may promote to `main`. Direct `codex/* -> main` promotion and
normal backward `main -> develop` promotion are invalid. The historical
`work/YYYY-MM-DD-workname` namespace is not accepted, and the MVP workflow has
no `release/<version>` branch lane.

The tracked public ruleset template protects both `develop` and `main` from
deletion and non-fast-forward updates. It requires the strict aggregate
`Required verification` status on both branches. The template remains valid
before the local `develop` branch exists and takes effect as part of the public
GitHub transition.

## Local validation

The [current source matrix](MINECRAFT-ADAPTERS.md#current-source-matrix)
maps the configured releases to their exact CLIENT and SERVER
inputs. Installation examples live in [the public guide](../public/INSTALLATION-GUIDE.md).
Local runtime assembly and launcher installation are separate operations.

Use the verified wrapper and strict dependency verification:

```powershell
.\gradlew.bat --dependency-verification=strict check
```

Run focused module tests first while iterating. With no retained runtimes,
artefact-producing commands use the central workspace lifecycle, followed by:

```powershell
.\gradlew.bat workspaceHygiene -PsculkHygieneMode=apply verifyNoMinecraftArtifacts
```

The only committed build-bootstrap binary is `gradle/wrapper/gradle-wrapper.jar`. Its checksum and the Gradle distribution checksum are verified by repository tasks and CI.

Build both targets for all six releases in one artefact session:

```powershell
.\gradlew.bat --console=plain --dependency-verification=strict :installer:run '--args=--build-local-runtime --version all --target all'
.\gradlew.bat --console=plain workspaceHygiene -PsculkHygieneMode=apply verifyNoMinecraftArtifacts '-PsculkRetainedRuntimeVersions=26.1,26.1.1,26.1.2,26.2,26.3,26.4'
```

Without `--experimental`, `--version all` selects stable releases only. Outputs
and source-bound build reports remain under `.generated/runtime/<version>/<target>/`.
`--minecraft-dir` may select an isolated directory containing the exact version
JSON metadata for client JVM verification; missing verification libraries are
verified session leases. This build mode does not install launcher profiles.
Omitting `sculkRetainedRuntimeVersions` from hygiene retains no generated runtime.

When a change affects Release or Preview, update the relevant Sculk date in the
README Versions section. Write dates as day, month name and year. List the
Mojang publication date separately when the Minecraft source changes.

To build and install every configured CLIENT and SERVER with launcher profiles,
use the public installer rather than local runtime assembly:

```powershell
.\gradlew.bat --console=plain --dependency-verification=strict :installer:run '--args=--install-all --version all --reinstall'
```

This keeps existing local runtime outputs, publishes each version transactionally,
and cleans its leased inputs. For all-version installation, `--server-dir` selects
the parent of the versioned server directories. See the public installation guide
for partial-failure recovery and the distinction from an exact-version destination.

When existing requested runtimes must remain during `check`, pass that same
retention property: `check` includes `verifyNoMinecraftArtifacts`. Inspect the
actual retained JARs and their reports as well as the hygiene allowlist.

Launcher profile organisation may update verified Sculk profiles' `lastUsed`
under the root instructions. This is an ordering action, not proof that the
game was launched. Keep the previous profile snapshot and vanilla history.
The shared GUI-pack transaction preserves existing format declarations only
for byte-identical assets and matching non-range metadata, so stable reinstalls
do not discard PREVIEW compatibility.

For exact shader compatibility inspection, use the read-only leased-resource
entrypoint instead of extracting Minecraft assets into the repository:

```powershell
.\gradlew.bat --console=plain inspectShaderResource '-PsculkInspectVersion=26.1' '-PsculkInspectShader=assets/minecraft/shaders/core/terrain.fsh'
```

It prints the selected shader and its SHA-256 (or sorted entry names for a
shader directory ending in `/`). Official inputs use the central artefact
lifecycle and are removed on success and failure; no extracted assets remain.

## Source timestamps and publication boundary

Follow the [publication policy](../development/PUBLICATION-POLICY.md). File
modification dates follow the last relevant commit and creation dates follow
the first commit of the current file lineage. A push does not transfer these
filesystem dates. The previous uniform workspace timestamp utility is retired;
never normalise `.git` timestamps or rewrite archive entries for this purpose.

Only the root `.github/` directory is public among dot directories. Check the
complete index and outgoing history before publishing. Ignore rules apply only
to untracked files.

## Release validation

Release identifiers remain immutable unprefixed X.Y.Z tags from canonical main.
The manual workflow checks the tag, origin/main and Gradle product version,
then evaluates source, installer, checksum, hygiene and runtime-evidence gates.
It performs no publication or artefact upload. Local output consists of the
source-audit ZIP, installer ZIP and release-artefacts.sha256. No Java runtime
is redistributed. Actual publishing remains an explicit later owner operation.

The existing scripts/github-release.mjs helper restricts owner-operated release
commands to sculk-dot-io/sculk and never configures a personal account. Tests
invoke it only with a fake process runner.

## Manual owner decisions

Release readiness remains blocked when exact smoke evidence, artefact hashes, source hygiene, or licensing state is incomplete. Automated tooling must not fabricate these decisions or promote static build evidence to runtime validation.
