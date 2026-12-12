# Runtime architecture

Sculk exposes two public targets while preserving three internal ownership domains:

```text
client
  client-frontend
  integrated-logical-server

server
  dedicated-logical-server
```

Runtime and feature policy depends on internal stable capabilities, which are
implemented by one selected [Exact Minecraft adapter](MINECRAFT-ADAPTERS.md).
Shared policy must not branch on Minecraft version strings or infer support from
the presence of a Minecraft class. Exact adapter capability absence disables or
rejects a feature before entering Minecraft-facing code.

A client command acquires one verified official client jar, applies both client components atomically, and emits one client artefact. A server command acquires one verified official server jar and emits one server artefact.

Sculk bootstrap classes initialise metadata-backed, session-owned runtime contexts. Duplicate bootstrap with identical metadata is idempotent; conflicting metadata fails clearly. Live Minecraft state is mutated only on its owner thread.

Both logical-server components use the same active `SculkLogicalServerParallelRuntime`. The exact server `initServer` hook creates one session, the exact `tickServer` hook drains prepared commits on the owner thread, and the exact `stopServer` hook rejects new work, invalidates the session, cancels queued preparation, joins workers, and discards uncommitted results. Workers are bounded and may receive only detached preparation inputs. One permit budget bounds running, queued, and prepared-but-uncommitted work. Completion order never controls commit order for admitted work; capacity rejection executes the explicit serial fallback synchronously on the owner thread.

The shared production lanes are stable primitive owner-thread chunk-send ranking and adaptive chunk-section packet encoding. Packet encoding copies sections before dispatch, uses only immediately idle workers, concatenates results in vanilla order, preserves heap headroom, and selects the serial or parallel path using [measured time per byte](PARALLEL-SERVER-RUNTIME.md#production-work). Integrated and dedicated logical servers use the same classes and exact patch contracts.

The shared runtime does not dispatch `ServerLevel.tick()` or any other live-state mutation to workers. Parallel product work must be added as ownership-bounded preparation lanes and must preserve a serial correctness path.

A failed logical-server shutdown retains its manager and owner-thread registration until the owner successfully joins the workers. A replacement session cannot bypass that unfinished cleanup.

The client frontend starts detached section decoding immediately before vanilla transfers a level-chunk packet from the network thread to the render thread. Each worker receives an independent read cursor over the packet's immutable byte array and produces detached `LevelChunkSection` objects. The render thread claims only already-complete, section-count-verified results; late, rejected, failed, cancelled, or over-budget work takes the unchanged vanilla decode path without waiting. Cache publication, heightmaps, lighting, block entities, and chunk-loaded notification remain on the render owner thread. The session is capped at four workers, a bounded task queue, and a transient preparation budget of one 128th of maximum heap clamped to 8-64 MiB. Admission also preserves at least one eighth of maximum heap as free headroom, clamped to 64-512 MiB, so preparation turns itself off before adding pressure near the heap ceiling. Disconnect or level replacement cancels and joins the session workers.

If client decoder shutdown fails, its unpublished session remains a terminal manager failure. Further disconnect and acquisition attempts report that failure; restarting the client is required before another decoder session can start.

Client rendering distinguishes the Mojang renderer API, discoverable backend
identity, shader dialects, and individual Sculk feature states. Supersampling
and distant rendering run only when the selected exact adapter and embedded
runtime metadata expose their capabilities; neither feature assumes an OpenGL
backend or a future renderer timeline.

Runtime telemetry compares only the owner-thread `LevelChunk.replaceWithPacketData` application stage for prepared and vanilla-fallback packets. It is not evidence of total chunk-loading, world-generation, meshing, or frame-time improvement.

Top-level artefact commands run through `WorkspaceCommandRunner`. It recovers interrupted transactions, opens one deduplicating `OfficialArtifactSession`, executes the command, closes leases in `finally`, applies command-owned retention, performs workspace hygiene, and preserves the primary exception when cleanup also fails.

Intermediate files live in bounded transaction directories beneath the repository-root `_` temporary workspace. Recoverable local-runtime publication staging uses the `_` child of `.generated/runtime/` so it remains on the output filesystem.

A command's output policy does not revoke earlier verified runtime outputs. The central runner establishes their ownership from canonical paths, build evidence and JAR hashes under the workspace lock, and protects them on success and failure. An explicit local build may retain its requested canonical output. The runner releases its own inputs and recovers publication journals before cleanup; unrecoverable cleanup failures preserve diagnostic state. Unknown or inconsistent earlier outputs fail closed before the operation starts. Explicit hygiene/purge commands own global removal, take the same workspace lock, and respect explicit retention and active leases.
