<div align="center">

# <img src="docs/images/sculk-logo.svg" alt="Sculk" width="256">

Sculk is a custom client and dedicated server for **Minecraft Java Edition**. It gives you finer control over how the world looks and how far it stays active, while keeping the familiar launcher, world saves and server layout.

| Version | Channel | Targets |
| --- | --- | --- |
| **26.4** | Release · Recommended | CLIENT, SERVER |
| 26.3 | Release | CLIENT, SERVER |
| 26.2 | Release | CLIENT, SERVER |
| 26.1.2 | Release | CLIENT, SERVER |
| 26.1.1 | Release | CLIENT, SERVER |
| 26.1 | Release | CLIENT, SERVER |

**Latest update** · 21 December 2026

**Latest change** · Singleplayer worlds, LAN hosts and dedicated servers now log [TPS, MSPT, tick duration percentiles and worker utilisation](docs/internal/PARALLEL-SERVER-RUNTIME.md#tick-metrics) every minute and at shutdown. CLIENT 26.4 fixes rendering issues with supersampling, block outlines and distant edge smoothing.

**Testing** · LAN tests with a second player were skipped.

**Availability** · You can build Sculk from source for any version in the table. Local builds do not establish gameplay validation. See [validation status](docs/public/RELEASE-VALIDATION.md) for platform coverage and remaining checks.

[Install the client](#install-the-client) · [Run a server](#run-a-server) · [Roadmap](#development-roadmap) · [Documentation](docs/README.md)

</div>

## Sculk client features

- **View distance.** Set render and simulation distances independently, up to 64 chunks. On multiplayer servers, the server also determines how much of the world you receive.
- **Image quality.** Use up to 16× anisotropic filtering for sharper textures at an angle. Experimental supersampling renders the world at a higher resolution to smooth edges. Start at 125% and check your frame rate before going higher.
- **Visibility and controls.** Choose **Maximum** brightness beyond the normal slider range, adjust volume in whole percentages and hover over the new video settings for guidance.
- **Chunk loading.** Sculk prepares incoming chunk sections in the background. If a result is late, the game can read the original data immediately. Nearby terrain takes priority when the client rebuilds its geometry.

## Sculk server features

- **World distances.** The server can send terrain up to 64 chunks away. Simulation distance controls the area where the game updates entities and blocks. Increase each setting gradually and watch memory use and tick times.
- **Chunk delivery.** Sculk prioritises chunks for each player and measures the time it takes to encode larger packets. It can split that work across idle CPU cores while preserving section order. World updates stay on the server thread.
- **Instance management.** Each installation includes a launch script, checksums and a record of the files Sculk manages. Reinstalling preserves the world, server properties, operators and allowlist.

Singleplayer and LAN games already include the server-side chunk improvements. Install SERVER only to host a separate instance.

## Development roadmap

| Level | Focus | Scope |
|:---:|---|---|
| 00 | Project foundations | Architecture diagrams, public roadmap, issue templates and architecture decision records |
| 01 | Runtime metrics | TPS, MSPT, tick duration percentiles and worker utilisation |
| 02 | Performance profiling | Custom Java Flight Recorder events and automated flame graphs |
| 03 | Benchmark suite | Reproducible client and server benchmarks, regression testing and public performance comparisons |
| 04 | JVM optimisation | Generational ZGC evaluation, AppCDS and startup optimisation |
| 05 | Concurrency safety | Concurrency stress testing, systematic fuzzing and static ownership analysis |
| 06 | Deterministic simulation | World state hashing, cross-thread determinism testing, simulation recording and replay |
| 07 | Adaptive parallel runtime | Dynamic worker scaling, work-stealing, lock-free queues, cache efficiency and vectorisation |
| 08 | World storage | Batched region file writes, incremental world snapshots and recovery verification |
| 09 | Runtime diagnostics | Diagnostic dashboard, spatial performance monitoring and world activity heatmaps |
| 10 | World simulation | Entity packet optimisation, regional entity tracking, parallel world generation, lighting improvements and lag isolation |

## Getting started

### Prerequisites

- A copy of the Sculk source, including the Gradle wrapper, and **JDK 26** with `JAVA_HOME` set to its installation directory.
- Internet access for the build tools and official Minecraft files. The installer verifies the files and builds the selected version locally.
- For CLIENT, Minecraft Launcher and an account with access to Minecraft Java Edition. The launcher supplies **Java 25** for the game.
- For SERVER, a **Java 25** runtime available to the launch script.

Run the commands below from the source directory in PowerShell. On Linux and macOS, use `./gradlew` in place of `.\gradlew.bat`. To use another supported version, replace `26.4` throughout the steps.

### Install the client

1. Launch the official Minecraft **26.4** installation once. Close the game and Minecraft Launcher.
2. Install the Sculk profile.

   ```powershell
   .\gradlew.bat :installer:run --args="--install-client --version 26.4"
   ```

3. Reopen Minecraft Launcher, select **Sculk 26.4** and click **Play**. Open **Options → Video Settings** to try the new controls.

To update an existing profile, add `--reinstall` inside the quoted arguments. Profiles that use the same game directory share saves, options and resource packs. Back up important worlds before opening them in a newer version.

Keep `assets.sculk` in the source or installer directory. CLIENT requires its menu font and the GUI pack for the selected Minecraft version.

### Run a server

Install a dedicated instance outside the source directory. The default location is `~/.sculk/servers/sculk-26.4-server/`.

```powershell
.\gradlew.bat :installer:run --args="--install-server --version 26.4"
```

Open the instance directory, review the Minecraft EULA and set `EULA=TRUE` in `EULA.md` only if you agree. Check `server.properties` before inviting players. Run `.\run-sculk.ps1` on Windows or `./run-sculk.sh` on Linux and macOS.

See the [installation guide](docs/public/INSTALLATION-GUIDE.md) for a custom server directory, Java selection, multiple instances and recovery.

## Project resources

- [Documentation](docs/README.md) covers the runtime, version-specific patches and validation process.
- [Contributing](CONTRIBUTING.md) explains the development workflow and current contribution policy.
- [Security](SECURITY.md) explains how to report a problem privately.

## Licence

Sculk is an independent project. It is not affiliated with Mojang Studios or Microsoft. Sculk-owned material is licensed under [Apache-2.0](LICENSE). Minecraft and other third-party materials retain their own terms. See [Third-party notices](THIRD-PARTY-NOTICES.md).

Sculk distributes its code and patch instructions. Official and modified Minecraft JARs stay on your machine.
