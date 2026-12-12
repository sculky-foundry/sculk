# Release hygiene

A public upload must contain Sculk-owned source, tools, patch manifests, validation manifests, documentation, and checksums for Sculk-owned release binaries only.

Status:

```text
Mojang binaries: not redistributed
generated Minecraft jars: not shipped
generated patched Minecraft jars: local-only
installer ZIP: Sculk Java tooling, without a bundled Java runtime
source/installer payload: Sculk-owned sources, assets.sculk and manifests
```

Never include:

```text
official Minecraft JARs
patched Minecraft JARs
generated runtime JARs
extracted Mojang classes
decompiled Minecraft source
.minecraft runtime folders
launcher_profiles.json
EULA.md from a local server instance
logs or crash reports
smoke worlds
build/cache/generated output
private paths, tokens, or session files
release signing private keys
.assets/ and other loose private author inputs
local font binaries, menu-theme/ and resource-pack/ inputs under patches/client/
.agents/, .codex/, .obsidian/ and other local editor state
```

Forbidden artefact roots after hygiene:

```text
_/
.cache/mojang/
.cache/smoke/
.cache/gradle/
.generated/
```

The hidden cache and old build paths are legacy cleanup inputs. New Sculk-owned
temporary work uses `_` exclusively. Explicit local runtime output remains under
`.generated/runtime/` only when that output is the command's declared result.

Ordinary Gradle build output and Sculk reports may remain locally, but the
allowlist-based source archive excludes all build and Gradle state.

The deterministic source-audit archive is allowlist-based and includes Sculk-owned source roots only. Do not zip the working directory manually.

Installer manifests, patches and overlays use that same canonical, unlinked source inventory. Installer verification compares the complete input payload with the inventory, so private filenames, ignored files and missing inputs cannot pass merely because a few required entries exist.

Audit commands:

```powershell
.\gradlew.bat --console=plain --dependency-verification=strict check :patcher:lowHeapArchiveTest verifyReleaseArtifactChecksums --rerun-tasks '-PsculkRetainedRuntimeVersions=26.1,26.1.1,26.1.2,26.2,26.3,26.4'
.\gradlew.bat --console=plain --dependency-verification=strict verifyAssetsPackage verifySourceAuditArchive
.\gradlew.bat --console=plain --dependency-verification=strict workspaceHygiene -PsculkHygieneMode=apply verifyNoMinecraftArtifacts '-PsculkRetainedRuntimeVersions=26.1,26.1.1,26.1.2,26.2,26.3,26.4'
```

The retention argument lists all currently retained local runtimes. Adjust it
only when the intended retained set changes; omitting it authorises global
runtime cleanup. Ordinary verification must not rebuild or replace that set.

## Before the owner uploads

1. Review the intended Git changes, including new source files and `assets.sculk`.
   Keep local originals and editor state excluded. Source packaging uses its own
   allowlist; `.gitignore` alone is not a distribution boundary.
2. Use `sourceAuditArchive` to prepare the source candidate and
   `verifySourceAuditArchive` to check its exact manifest and hashes. Do not zip
   the whole workspace. The ZIP is under `build/distributions/` and contains no
   loose `.assets/` directory or Minecraft runtime JARs.
3. Check the installer ZIP and source ZIP with the commands above. Installer
   packaging excludes local font/UI inputs and hidden author state and verifies
   the completed archive. No package-manager or self-contained runner artefacts
   belong to the current release surface.
4. Follow the [runtime smoke procedure](RUNTIME-SMOKE-TESTS.md) using a source freeze
   and isolated worlds/launcher state. Unit tests and local tool packages do not
   establish gameplay, LAN, graphics, or cross-platform validation.
5. Run `releaseReadiness` with the documented retention list and
   `-PsculkHygieneMode=apply`. A source candidate does not authorise a binary
   release. Missing clean-source or runtime evidence remains a blocking result.
6. Only the owner may commit, tag, sign, upload, or publish. Local preparation
   does none of these and does not read private signing keys.
