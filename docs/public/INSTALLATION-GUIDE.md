# Installation

Sculk generates client and server runtimes locally from verified official Minecraft artefacts. Official inputs and intermediate runtime files are removed when an operation finishes.

## Current availability

Installation currently uses the Java installer through the Gradle wrapper. There is no public package-manager installer. Release validation remains required before public distribution.

Use the Java installer from the source checkout. It requires JDK 26, the included Gradle wrapper and network access to official Minecraft metadata and artefacts. On Linux and macOS, use `./gradlew` in place of `.\gradlew.bat`.

For CLIENT, first start the exact official Minecraft version once through Minecraft Launcher. Then close Minecraft and the launcher before running the installer.

## Local source installation

Run a read-only preflight first. It validates the selected exact target, source identity, destination path safety, and available space; it does not create filesystem probe files:

```powershell
.\gradlew.bat :installer:run --args="--preflight --version 26.4 --target all"
```

Install the recommended stable version:

**CLIENT**

```powershell
.\gradlew.bat :installer:run --args="--install-client --version 26.4"
```

**SERVER**

```powershell
.\gradlew.bat :installer:run --args="--install-server --version 26.4 --server-dir D:\Sculk-Server"
```

The installer refuses to replace an existing Sculk client unless `--repair` or `--reinstall` expresses the intended operation. It publishes verified replacements transactionally and does not delete a known-good artefact first.

To reinstall the recommended client, run the following command.

```powershell
.\gradlew.bat :installer:run --args="--install-client --version 26.4 --reinstall"
```

The catalogue recommends Release `26.4` for both targets. See the [source matrix](../internal/MINECRAFT-ADAPTERS.md#current-source-matrix) for the full selection.

## Client destination

The default client destination is the detected vanilla launcher directory:

- Windows: `%APPDATA%\.minecraft`
- macOS: `~/Library/Application Support/minecraft`
- Linux: `~/.minecraft`

A successful installation creates `.minecraft/versions/sculk-<version>/` and one launcher profile named `Sculk <version>`. `--minecraft-dir <path>` selects a different launcher data directory.

When moving from **Sculk 26.4 Preview** to **Sculk 26.4**, `--reinstall` can reuse the verified profile and preserve its JVM settings.

CLIENT `--reinstall` and `--repair`, including their use with `--install-all`, restore newest-first ordering of verified Sculk profiles through the guarded transaction. They back up the previous profile document and preserve vanilla, third-party and unverified profile history. Initial installation does not reorganise other profiles. The launcher's last-played sorting can change again after an older version is launched; JSON property order alone does not control the visible order.

### Shared GUI resource pack

Profiles sharing a game directory also share `resourcepacks/Sculk.zip` and `options.txt`. Each source pack declares the exact resource format of its own Minecraft version as `max_format`. Minecraft 26.4 uses **104.0**. Install and reinstall preserve the combined range in a shared game directory when the texture and icon bytes and the metadata outside the format range match. Changed assets require independent compatibility validation. Use `prepareGuiResourcePacks` and `verifyLocalRuntimeGuiMatrix` from the runtime-smoke guide when preparing updated packs.

The original local ZIP is embedded in the runtime; the installed shared ZIP may have a broader verified metadata range. Mojang's default pack and the relative order of other user packs are preserved. Do not hide a genuine mismatch by marking Sculk as an accepted incompatible pack.

Sculk never sets the profile to JDK 26. Client profiles use the Minecraft Launcher's managed Java 25 runtime.

## Server destination

Without `--server-dir`, the server destination is:

```text
<user home>/.sculk/servers/sculk-<minecraft-version>-server
```

For Minecraft 26.4 on Windows, a new instance contains:

```text
sculk-26.4-server/
├── sculk-26.4-server.jar
├── run-sculk.ps1
├── server-icon.png
├── EULA.md
├── server.properties
├── sculk-26.4-server.build-report.txt
├── SHA256SUMS
└── .sculk/install.json
```

Linux and macOS receive `run-sculk.sh`. A new `server.properties` starts with an empty `motd`, `simulation-distance=12`, and `white-list=false`. The runtime publishes the protocol brand `Sculk`, which connected clients display as `Sculk server` without decorative quotes. Unmodified vanilla servers are labelled `Vanilla server`.

The launch script discovers Java 25, preferring the Minecraft Launcher's managed runtime before `JAVA_HOME` and `PATH`. `--java-home <path>` is a validated server-only override. The script forwards user JVM arguments and does not add synthetic `-Xmx` or `-Xms` values; Sculk's server memory policy derives its limits from the JVM's effective maximum heap.

## Running multiple server versions

Every installed version is process- and directory-isolated, so one server cannot read or overwrite another version's runtime, world, configuration, or logs. Separate versions may run concurrently only when they bind different ports. With the unchanged Minecraft default, both request TCP port `25565`; the second process exits with Minecraft's bind error while the first process continues running. Set a distinct `server-port` in one instance's `server.properties` before starting both. Sculk does not add a race-prone port preflight in front of Minecraft's authoritative socket bind.

## EULA and reinstall behaviour

A new server contains only `EULA.md`, with exactly `EULA=FALSE` unless `--accept-minecraft-eula` is supplied. The `--eula` alias has the same explicit meaning. General confirmation flags never imply EULA acceptance, and Sculk does not create a second EULA file.

A server reinstall updates only files owned by `.sculk/install.json`. It preserves worlds, `server.properties`, allowlists, operator data, logs, backups, unknown files, and an existing `EULA.md`.

The Windows script `tools/Export-SculkServerFolders.ps1` uses the same
installation transaction. It keeps its version selection, per-version folder,
PowerShell launcher name, memory option and output fields. By default it reuses
an exact retained SERVER with a verified build report. Use `-Build` if you need
to generate that runtime first. The compatibility launcher passes the selected
heap limit to the native Java 25 launcher. Re-export updates owned files and
keeps an existing EULA and world data.

The script refuses a non-empty older export without a Sculk install manifest.
Choose a fresh `-OutputRoot` to create a managed export alongside the older one.
Keep the old directory available while you check the new installation and plan
any transfer of server data.

## Verification and combined installation

`verify` and `repair-plan` are read-only. To verify an installed dedicated server rather than only a retained local build output, select its exact destination explicitly:

```powershell
.\gradlew.bat :installer:run --args="verify --version 26.4 --target server --server-dir D:\Sculk-Server"
.\gradlew.bat :installer:run --args="repair-plan --version 26.4 --target server --server-dir D:\Sculk-Server"
```

Installed-server verification distinguishes a missing destination, a directory without Sculk ownership metadata, a stale exact-version manifest, and modified or incompatible managed files. Repair planning never writes and never treats a filename or directory name as proof of ownership.

`--install-all` builds and validates both runtimes before publication, then publishes the client followed by the server. The destinations are independent external locations, so this is coordinated recovery rather than global atomicity: if server publication fails after the client commits, the command fails with `PARTIAL_INSTALL` and identifies the committed client. Retrying the same command recovers each destination transaction before continuing.

To install all configured CLIENT and SERVER versions, including launcher profiles:

```powershell
.\gradlew.bat --console=plain --dependency-verification=strict :installer:run '--args=--install-all --version all --reinstall'
```

For a fresh installation, `--reinstall` may be omitted; use it or `--repair`
to refresh existing installations and organise verified Sculk profiles.

With `--version all`, `--server-dir` is the parent directory for separate
`sculk-<version>-server/` instances, defaulting to `<user home>/.sculk/servers/`.
For one exact version, it remains the server instance directory itself.
Server installations must remain outside the source workspace, including when
an explicit destination is supplied. This keeps installed Minecraft JARs out
of repository discovery and artefact-hygiene failures.
`--minecraft-dir`, `--java-home` and explicit EULA acceptance apply to the whole
selection. EULA acceptance remains off by default.

The batch uses one central artefact session. Each version retains its existing
client/server transactions; the entire batch is not one atomic transaction.
All server destinations are validated before the first publication. A failure
stops later versions, preserves completed installations, reports their artefact
paths and runs central cleanup. Retry with `--repair` or `--reinstall` after
correcting the failure. Retained local build outputs remain untouched.

The supported installation surface is the Java installer documented above.

Installation rechecks the options and resource-pack snapshots immediately before
publication. A concurrent edit aborts the transaction and preserves that edit.
Keep Minecraft and its launcher closed throughout installation to avoid racing
an external writer. Recovery retains diagnostics when a published file has been
changed externally and cannot safely be restored.
