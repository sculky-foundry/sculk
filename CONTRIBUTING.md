# Contributing to Sculk

Sculk does not currently accept unsolicited external contributions. The source is available under Apache-2.0, but this document describes the engineering process for owner-authorised work rather than an open pull-request invitation.

## Engineering standard

Read the following before changing source:

- [coding guide](docs/internal/CODING-GUIDE.md)
- [naming rules](docs/development/NAMING.md)
- [commit and branch conventions](docs/development/CHANGE-CONVENTIONS.md)
- [publication policy](docs/development/PUBLICATION-POLICY.md)
- [development workflow](docs/internal/DEVELOPMENT-WORKFLOW.md)
- [runtime architecture](docs/internal/RUNTIME-ARCHITECTURE.md)
- [patching model](docs/internal/PATCHING-MODEL.md)

Changes must remain exact-version, fail-closed, deterministic, and limited to Sculk-owned material. Do not add official or patched Mojang JARs, decompiled source, launcher data, worlds, caches, generated classes, logs, build output, or credentials.

## Development requirements

- JDK 26 for Gradle, the installer, the patcher, and tests
- Node.js 22 or newer for repository policy checks and Release Radar
- the repository's verified Gradle wrapper
- locked Gradle dependencies and strict verification metadata

Node tooling uses the pinned workflow version directly, without a package manager.

## Verification

For an empty build workspace, use the commands below. If requested runtimes are
already retained locally, append
`'-PsculkRetainedRuntimeVersions=26.1,26.1.1,26.1.2,26.2,26.3,26.4'`
to `check` and both hygiene tasks, adjusting the list only to the intended
retention contract. First inspect `workspaceHygiene -PsculkHygieneMode=dry-run`
with the same property; omitting it authorises retention of no generated runtime.

```powershell
.\gradlew.bat --no-daemon --no-parallel --max-workers=1 --console=plain --dependency-verification=strict check
.\gradlew.bat :patcher:lowHeapArchiveTest --no-daemon --no-parallel --max-workers=1 --console=plain --dependency-verification=strict
.\gradlew.bat workspaceHygiene -PsculkHygieneMode=apply verifyNoMinecraftArtifacts --no-daemon --no-parallel --max-workers=1 --console=plain
```

When an intentional dependency change requires new verification metadata, use a controlled network-enabled environment:

```powershell
.\gradlew.bat --write-verification-metadata sha256 :installer:dependencies :patcher:dependencies
```

Review every generated checksum. Never invent metadata or weaken strict verification to make a build pass.

## Runtime and release evidence

Every support claim requires exact-version and exact-public-target evidence. Historical evidence cannot satisfy a rebuilt runtime's release gate. A client record covers both the frontend and integrated logical-server lifecycle; a server record covers the dedicated logical server.

Public release work additionally requires a full source revision, current stable evidence, owner-approved project distribution rights and a green `releaseReadiness` report. Local operability never authorises publication by itself.
