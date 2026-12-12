# Reproducible runtime validation

This procedure separates diagnostic execution from source-bound release evidence. Unit fixtures and headless execution never certify CLIENT graphics, LAN, or gameplay. The diagnostic task never edits `manual-smoke-evidence.json` or `validation-status.json`.

## Prerequisites and matrix

Build tooling requires JDK 26, Node.js 22+, the verified wrapper, and network access for tooling dependencies. CI builds use the pinned JDK 26; the installer does not bundle a runtime. Games use Java 25. A human must sign into a licensed account through the official launcher for graphical CLIENT tests; tools must not inspect credentials.

The source catalogue defines six stable versions (26.1, 26.1.1, 26.1.2, 26.2, 26.3 and 26.4). Each requires a CLIENT record covering the frontend and integrated logical server, plus a SERVER record.

Runtime validation must distinguish these target hosts (installer ZIPs do not bundle platform runners):

| Platform | Required validation host | Wrapper |
| --- | --- | --- |
| win32-x64 | Windows x64 | `.\gradlew.bat` |
| linux-x64 | Linux x64 | `./gradlew` |
| linux-arm64 | Linux ARM64 | `./gradlew` |
| darwin-x64 | macOS Intel | `./gradlew` |
| darwin-arm64 | macOS Apple Silicon | `./gradlew` |

Run the commands below on the matching host with the named toolchain. Windows results do not establish coverage for the other rows. CI runs tool checks on Windows/Linux/macOS and dependency-free Node tooling checks; inspect actual CI results rather than assuming the configured matrix passed. Do not trigger publishing workflows during validation.

## Diagnostic SERVER automation

### Whole-version matrices

Run the same checks across all configured versions with Node.js 22+ and `JAVA_HOME` set to JDK 26:

```text
node tools/validation/runtime-matrix.mjs server
node tools/validation/runtime-matrix.mjs client
```

Add `--version 26.3` to select one exact version. Repeat the option for a subset. The runner verifies the source ZIP, unpacks it into a disposable workspace outside the repository, and keeps a separate report for every selected version. It continues after an individual failure. Build and test logs are under `build/reports/sculk/runtime-matrix/<run>/<version>/`; `matrix.json` records the source archive hash, exact source version, runtime hash, adapter counts and result. The console prints the same verified/total adapter count for each version and for the selected target overall. Adapters count after successful exact-source assembly and, for CLIENT, installation verification. Gameplay is reported separately. An isolated clean-up removes temporary runtimes without touching existing retained runtimes.

SERVER builds each exact version. After the operator explicitly accepts Minecraft's EULA for the selected disposable test instances, use `--accept-eula` or store `{"acceptServerEula":true}` in the ignored local file `.agents/runtime-test.json`. The matrix then runs the full start, save, stop and reopen diagnostic. Use `--preflight-only` to override the stored acceptance for a licence-gate test. Without local or explicit acceptance, only the preflight runs. Exit zero means the selected mode passed for all versions.

CLIENT builds, installs and verifies each version with its own isolated launcher metadata and directory. With no graphical driver its gameplay results are `pending`. The matrix exits 2 when one or more results are pending and exits 1 for any failure. The installer uses the required font and GUI pack from the tested source archive's `assets.sculk`.

### Optional CLIENT driver

The repository's observation driver tracks the game log and saved world during a graphical session:

```text
node tools/validation/runtime-matrix.mjs client --version 26.3 --client-driver tools/validation/client-driver.mjs
```

Use a compatible official launcher in a dedicated account or VM, directed at the exact workspace in the generated `client-handoff.json`. Sign in interactively in that launcher. Select the indicated Sculk installation, open one new disposable world, save and quit, and reopen the same world in the same game process. After the second save and quit, close the game and the test launcher. A GUI controller can signal confirmed closure by writing exactly `closed` followed by a newline to the handoff's `closeMarker`. The driver records matching bootstrap and integrated-server events, observes `level.dat` between sessions, and saves only recognised event names in `client-events.log`. It leaves LAN and visual renderer checks pending. It does not launch a launcher, sign in or simulate GUI actions.

The driver waits up to five minutes per version. Set `SCULK_CLIENT_DRIVER_SECONDS` from 1 to 900 to change that limit. When the driver cannot confirm closure, the matrix stops before the next version and retains the isolated launcher workspace for inspection. Close the test processes before removing that workspace.

### Third-party CLIENT driver contract

Use `--client-driver <path-to-trusted-node-script>` on a host with an authenticated, isolated official launcher session. Authentication and the graphics or LAN environment must be set up before the matrix run. The driver receives the absolute path to `client-request.json` as its first argument. Use its `minecraftDirectory` and `installedId` for that run. The request lists the checks and the version and runtime hash the result must echo. The temporary client directories are removed when the matrix finishes.

The driver writes a JSON object to the request's `resultPath`. Include `version`, `runtimeSha256` and a `checks` object with `startup`, `saveAndReopen`, `integratedShutdown`, `lan` and `renderer`. Report actual observations as `pass`, `fail` or `pending`. Close the game and launcher before exiting, or set `keepWorkspace` to true if closure cannot be confirmed. Exit 0 after recording the observed checks. Use a non-zero exit for a driver failure. Save relevant log excerpts in the requested `reportDirectory`. Avoid credential or personal account data in logs. The matrix saves driver output as `test.log` and verifies the installed JAR still has the same SHA-256 after the driver exits. Driver results remain diagnostic.

### Single-version SERVER probe

Use an existing requested runtime and its adjacent build report. The task verifies its hash, discovers a complete Java 25 installation through the existing locator, records the executable's reported identity, and uses a centrally owned disposable session. It does not download Minecraft inputs or change the retained JAR.

Without EULA acceptance, it can run only the actual SERVER's licence preflight. This produces `pending` with a `BLOCKED` reason, not a passing gameplay result:

```powershell
.\gradlew.bat --console=plain --dependency-verification=strict serverSmoke '-PsculkSmokeVersion=26.3'
```

Only after an operator has reviewed and accepted Minecraft's EULA for this disposable test instance:

```powershell
.\gradlew.bat --console=plain --dependency-verification=strict serverSmoke '-PsculkSmokeVersion=26.3' -PsculkSmokeAcceptEula=true
```

On POSIX hosts, the equivalent command is:

```sh
./gradlew --console=plain --dependency-verification=strict serverSmoke -PsculkSmokeVersion=26.3 -PsculkSmokeAcceptEula=true
```

Repeat for each stable version. The task writes the same explicit choice to Sculk's `EULA.md` and Minecraft's `eula.txt` in the disposable server directory. With acceptance, it binds an ephemeral port on loopback, uses an offline-only test server, starts the real runtime, waits for readiness, sends `save-all flush` and `stop`, checks a saved `level.dat`, reopens that same temporary world, and stops again. Startup, shutdown, log size and process termination are bounded. Session cleanup runs after success and failure. Only this task's child processes are eligible for termination.

Results and logs remain under `build/reports/sculk/smoke/<version>/`. `pass` means this limited diagnostic passed; it is never a complete release smoke record. `pending` means not run or blocked (see reason), `failed` means execution failed, and `retest-required` is the existing catalogue state for invalidated evidence. The report records current and build-source digests, runtime checksum and host; `releaseEvidence=false` is unconditional. Previous builds with a different source identity cannot certify the new source tree.

## CLIENT, integrated server, LAN, and graphics

Use a disposable VM or validation OS account with an isolated home directory and official launcher state. Do not point these tests at an existing personal launcher directory or copy personal worlds. Authenticate interactively. Record the OS/architecture, actual game Java runtime, graphics device/driver, exact source and adapter identity, runtime SHA-256, and logs.

In that isolated validation environment, after building the frozen sources:

**CLIENT**

```powershell
.\gradlew.bat --console=plain --dependency-verification=strict :installer:run '--args=--install-client --version 26.3'
```

**SERVER**

```powershell
.\gradlew.bat --console=plain --dependency-verification=strict :installer:run '--args=--install-server --version 26.3 --server-dir C:\Sculk-Smoke\server-26.3'
```

On Linux/macOS replace `.\gradlew.bat` with `./gradlew`, use an absolute disposable server directory under the isolated account, and retain the same flags. Repeat the exact versions in the matrix.

Perform and record each result separately:

1. Start CLIENT and verify the selected version, branding, pack compatibility, menu and default settings.
2. Create a new disposable world. Confirm integrated-server startup, movement/chunk loading, block interaction and saving.
3. Save and quit, reopen the same world and verify the saved changes. Disconnect/re-enter and inspect owned worker shutdown/restart diagnostics; exiting a process alone is insufficient proof of each internal lifecycle hook.
4. Open that world to LAN and connect a second licensed test client. Check changes from both clients and clean disconnect/shutdown. Headless SERVER results do not substitute for this test.
5. On real supported graphics hardware, test anisotropic filtering, brightness and each optional supersampling/filter setting selected for release claims. Record failures and unsupported configurations; do not infer GPU success from compilation.
6. Close the launcher; run the documented `--reinstall`, then `--repair` in this isolated environment. Check newest-first eligible Sculk ordering, unchanged foreign profile attributes and no duplicate profiles. Automated synthetic crash-recovery tests cover injected persistence interruptions; do not corrupt a real personal installation for this purpose.

## Source-bound evidence and release gate

An owner-authorised clean source-freeze commit is a prerequisite for release evidence. The diagnostic probe does not create it. Build from that freeze, record actual observations and bind them to the build identity. Use the existing `ManualSmokeEvidenceTemplateWriter` only with a clean build identity; its output is `pending` and never a pass. Review and store real observations through the established evidence workflow. An operator's manual attestation remains necessary; a checksum alone cannot prove that a human actually observed gameplay.

The loader requires exact hashes, a clean source identity, matching content-addressed evidence identity, observations, report reference, and CLIENT integrated-server evidence. The release gate recomputes source provenance/ancestry and rejects stale identity, wrong official source, failed/retest-required or missing results. Future-dated passing observations are rejected. Preserve failed and blocked outcomes; do not edit statuses merely to clear the gate.

After implementation, genuine smoke execution and the evidence-only commit made by the owner, run:

```powershell
.\gradlew.bat --console=plain --dependency-verification=strict check :patcher:lowHeapArchiveTest verifyReleaseArtifactChecksums --rerun-tasks '-PsculkRetainedRuntimeVersions=26.1,26.1.1,26.1.2,26.2,26.3,26.4'
.\gradlew.bat --console=plain --dependency-verification=strict releaseReadiness -PsculkHygieneMode=apply '-PsculkRetainedRuntimeVersions=26.1,26.1.1,26.1.2,26.2,26.3,26.4'
```

Use `./gradlew` on POSIX. Retention must name every requested local runtime. Explicit hygiene/purge is globally mutating and must not be run against valuable outputs without that retention list. Public distribution remains blocked until every actual prerequisite passes; no command in this document publishes a release.

## Exact execution identity

Before and after real execution, capture the exact Java 25 installation used to
launch the game. Use its full runtime build from `release`, not an inferred
version from PATH or the Gradle JVM. This read-only task hashes both `release`
and `bin/java` (or `bin/java.exe`) and rejects missing, duplicate, conflicting
or unsupported metadata:

```powershell
.\gradlew.bat --console=plain --dependency-verification=strict captureSmokeRuntime '-PsculkSmokeJavaHome=C:\path\to\game-java-25' '-PsculkSmokeEvidenceSHA256=<evidenceIdentitySha256>'
```

Use `./gradlew` on POSIX. The supplied digest must be the exact evidence identity
for the recorded smoke outcome; changing `manualSmoke` from not-run to passed
changes that digest and requires rebinding. Copy the emitted `gameJavaVendor`,
`gameJavaVersion`, `gameJavaReleaseSha256`, `gameJavaExecutableSha256` and
`executionIdentitySha256` into the corresponding record. The emitted platform
must match the actual validation host. Recheck that these values have not changed
during execution. Capturing metadata does not execute or certify a smoke test.

Build Java fields retain their original meaning. Passing records require this
separate execution identity, including Java 25's exact build number. Platform
is part of the execution digest and duplicate/lookup keys. The five-platform
matrix must be complete for every stable CLIENT/SERVER pair; a Windows record
cannot stand in for a Linux or macOS record. Multiple ambiguous records do not
satisfy readiness. Records without actual execution observations remain pending.

## Isolated validation workspace

Run the offline regression laboratory with the retained-runtime list appropriate
to your workspace. It includes the public installer transaction regressions,
synthetic publication-history repositories and hard heap limits for archive and
PNG validation:

```powershell
.\gradlew.bat --console=plain --dependency-verification=strict isolatedValidation '-PsculkRetainedRuntimeVersions=26.1,26.1.1,26.1.2,26.2,26.3,26.4'
```

Prepare a separate manual CLIENT/SERVER workspace in the operating system's
temporary directory:

```powershell
.\gradlew.bat --console=plain --dependency-verification=strict prepareValidationEnvironment '-PsculkValidationVersion=26.4'
```

Preparation fetches the official exact-version JSON over HTTPS, verifies its
manifest SHA-1 and installs that JSON in the isolated launcher directory. Tooling
dependencies and metadata preparation require network access.

Omit the version property to select the recommended Release. Read the generated
README.md and workspace.json for isolated installation destinations and commands.
Point the official launcher's working directory at the generated minecraft
directory before graphical validation. Use disposable worlds, close the game
before reinstalling and review the SERVER EULA separately. Each preparation
creates a new workspace. Actual observations must follow the exact source,
artefact and game-JVM evidence procedure above before satisfying release gates.

## Exact GUI resource formats

After building the local CLIENT runtimes, prepare each GUI ZIP with its own
exact `max_format`. Preparation preserves its minimum and assets. For an
all-version run, it checks that the assets and metadata outside the format range
match before replacing any ZIPs:

```powershell
.\gradlew.bat --console=plain --dependency-verification=strict prepareGuiResourcePacks
.\gradlew.bat --console=plain --dependency-verification=strict packAssets verifyGuiResourcePacks
```

Preparation updates the ignored `.assets/client/<version>/Sculk.zip` inputs.
Verification reads the packaged entries. Add `-PsculkGuiPackVersion=26.4`
to select only 26.4. The operation fails
if an input is missing, metadata is invalid, or a runtime embeds a different
official Minecraft version. Atomic per-file replacements are retryable and
recheck the source before replacement.

After rebuilding the affected CLIENT runtimes, verify each embedded pack
against its exact runtime format:

```powershell
.\gradlew.bat --console=plain --dependency-verification=strict verifyLocalRuntimeGuiMatrix
```

The six-version matrix covers 84.0, 88.0, 97.1 and 104.0. This validates
metadata acceptance. Graphical appearance and
resource loading still require the actual CLIENT observations above. On POSIX,
use ./gradlew for all commands.
