# Product overview

Sculk implements exact-version local Minecraft runtime assembly from verified official inputs. It applies Sculk-owned patches without publishing Mojang binaries, patched Minecraft JARs, or decompiled source.

## Runtime targets

```text
CLIENT
```

Client frontend and integrated logical server, published as one guarded Minecraft Launcher runtime.

```text
SERVER
```

Dedicated logical server, published as one versioned server directory.

Internal components describe ownership and lifecycle boundaries. They are not additional CLI targets, artefacts, or release identities.

## Version model

Stable versions `26.1`, `26.1.1`, `26.1.2`, `26.2`, `26.3` and `26.4` share one authoritative capability baseline. Version-specific patch sets vary only where exact Minecraft bytecode requires different classes, descriptors, offsets, or adapters. Version `26.4` is the current `recommended` installer selection.

Version `26.4` uses the final Minecraft 26.4 release and its own exact adapters. World supersampling and distant-edge filtering are experimental on all supported clients. Hover over Supersampling, Brightness, Render Distance or Simulation Distance in Video Settings for a short description.

The [source matrix](../internal/MINECRAFT-ADAPTERS.md#current-source-matrix)
identifies the exact patch roots and the adjacent adapter files that select
overlay sources. Profiles sharing a game directory use one installed GUI pack.
Compatibility declarations are combined for matching assets and non-range
metadata. The exact resource format for 26.4 is 104.0.

## Evidence and availability

The Sculk 1.0.0 MVP implementation is present in source. That implementation state does not establish a current build, passing automated tests, manual runtime validation, publication, or public usability.

Every declared client and server target is conservatively recorded as `inspected` in the source catalogue. Exact local build reports record assembly, ABI, JVM, and source identities independently; they do not establish boot or manual behavioural validation. The manual smoke evidence catalogue is empty. Any historical result with a different or incomplete identity is stale.

Installation uses the Java installer through Gradle. Public distribution remains subject to release-readiness evidence.

See [the main README](../../README.md) for features and status, [installation](INSTALLATION-GUIDE.md) for current usage, and [validation](RELEASE-VALIDATION.md) for evidence rules.
