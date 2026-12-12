# Validation and release readiness

Implementation readiness, build success, automated verification, manual runtime validation, publication, and public usability are separate states. No state inherits success from another state.

The canonical meanings are:

- `implementation ready`: the requested Sculk 1.0.0 MVP implementation is present in source;
- `builds`: runtime assembly and required structural verification passed for one exact content-addressed validation identity;
- `automated tests passed`: the declared automated suite passed for that exact source identity;
- `validated`: the same exact runtime also passed the required manual behavioural smoke checks;
- `published`: verified Java/source artefacts were published through an owner-approved release process;
- `publicly usable`: published artefacts were retrieved and verified through the documented installation path.

Installer `supported` and `recommended` values are selection metadata, not runtime-evidence or availability claims. A readiness result is meaningful only with its named dimension; there is no unqualified standing `READY` state.

## Repository verification

Run the locked test and packaging suite from the repository root:

```powershell
.\gradlew.bat --no-daemon --no-parallel --max-workers=1 --console=plain --dependency-verification=strict check
.\gradlew.bat :patcher:lowHeapArchiveTest --no-daemon --no-parallel --max-workers=1 --console=plain --dependency-verification=strict
.\gradlew.bat verifySourceAuditArchive --no-daemon --no-parallel --max-workers=1 --console=plain --dependency-verification=strict
```

The examples above and below assume no retained runtime outputs. When keeping
existing requested runtimes, append
`'-PsculkRetainedRuntimeVersions=26.1,26.1.1,26.1.2,26.2,26.3,26.4'`
to `check` and hygiene, using the exact intended retention list. Inspect a hygiene
dry run with that same property before applying cleanup.

Finish artefact-producing work with:

```powershell
.\gradlew.bat workspaceHygiene -PsculkHygieneMode=apply verifyNoMinecraftArtifacts --no-daemon --no-parallel --max-workers=1 --console=plain
```

The final verifier rejects official or generated Minecraft artefacts in the repository workspace. A requested local runtime may be retained only when the command declares that output through its retention policy.

## Runtime evidence

The [runtime smoke procedure](../internal/RUNTIME-SMOKE-TESTS.md) provides the exact host matrix, diagnostic SERVER commands, isolated CLIENT/LAN/graphics checklist, and the distinction between diagnostic results and publication evidence.

Runtime evidence follows `unsupported`, `discovered`, `downloaded`, `inspected`, `builds`, `boots`, and `validated`. Client evidence covers both the client frontend and integrated logical-server lifecycle within the `CLIENT` target. Dedicated logical-server evidence belongs to the `SERVER` target.

Behavioural evidence is applicable only when its content-addressed identity matches the exact current source state, Minecraft input, resolved patch set, overlays and runtime-affecting resources, target, Java runtime, automated result, and resulting runtime SHA-256. A mismatch makes the evidence stale instead of preserving a pass.

The authoritative source identity is the canonical digest of the clean source-freeze commit's runtime-affecting Git content. `validation-status.json` and `manual-smoke-evidence.json` are deliberately excluded from that digest, and Git commit/working-tree fields are provenance rather than inputs to the evidence hash. This avoids asking a tracked evidence file to predict the commit that will contain itself.

The final tracked-evidence lifecycle is:

1. Commit the clean source freeze and calculate its canonical source digest.
2. Build, verify, and manually observe the exact runtime while recording that clean source-freeze commit as provenance.
3. Store the resulting records in the two tracked evidence manifests and commit them.
4. Evaluate readiness from the later clean release commit. Readiness recomputes both commits' canonical digests, requires the source-freeze commit to be an ancestor of the release commit, and requires the digests to remain identical.

An evidence-only commit can therefore preserve the identity it proves. A changed runtime-affecting source file, a non-ancestor provenance commit, a dirty final tree, or a different Minecraft target/input, Java identity, or runtime identity still makes the record stale. A passing manual record and its template both require that evidence generation began from a clean committed source freeze.

Machine-readable state lives in:

- [`validation-status.json`](../../manifests/validation-status.json)
- [`manual-smoke-evidence.json`](../../manifests/manual-smoke-evidence.json)

The current manifest conservatively records every declared client and server target as `inspected`. It records no content-addressed build, boot, or validation identity, and the manual smoke evidence catalogue is empty. Historical results that are not bound to the exact current identity cannot satisfy a current claim.

## Readiness gates

`localOperabilityReadiness` checks local build, tests, packaging, deterministic output, classfile compatibility, and workspace hygiene for its current invocation. It is not a persistent publication or runtime-validation result.

`releaseReadiness` additionally requires:

- an exact full source revision;
- current validation for every stable client and server target;
- current manual smoke evidence for every stable client and server target;
- the approved Apache-2.0 project licence state;
- verified release artefact checksums and the allowlist-only source archive.

No source-bound local-operability success is recorded as standing evidence for the current source state. Public distribution remains blocked until current validation evidence and every other publication prerequisite pass together. Until the owner publishes verified Java/source artefacts, publication remains `not published` and public usability remains `unavailable`.

The gate requires each stable version and target on every host declared by
`SmokeExecutionIdentity.REQUIRED_PLATFORMS`: Windows x64, Linux x64/ARM64 and
macOS x64/ARM64. Each record binds its platform and actual game JVM to the
existing build identity through `executionIdentitySha256`. The build JVM remains
provenance; it is not substituted for the JVM used to execute Minecraft.
Passing legacy records without this execution identity are rejected. Pending
legacy templates remain readable but cannot establish a pass.
The `release-status` command applies the same host-coverage requirement to the
selected target and checks the installed runtime's checksum. Running a check
under a different build JDK does not relabel the recorded game JVM.
