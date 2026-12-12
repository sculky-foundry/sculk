# Project licence decision

## Decision

The repository owner approved **Apache License 2.0** (`Apache-2.0`) on
2026-08-01 for source code, tests, manifests, documentation, and original
assets owned by the Sculk project, including their public distribution.

This is a good fit for a local patcher and installer: it permits use,
modification, and redistribution, includes an explicit patent grant, and does
not require applications or independently licensed Minecraft mods to adopt the
same licence. Fabric Loader and Fabric Installer use the same licence; Forge's
LGPL model is a valid alternative when reciprocal library changes are a product
goal, but Sculk currently benefits more from a simple permissive boundary.

## Boundary

Apache-2.0 covers only Sculk-owned material. It does not grant rights to:

- Minecraft, Mojang binaries, assets, trademarks, or patched runtime JARs;
- a Java runtime redistributed with a future installer;
- third-party libraries, fonts, icons, or other dependencies;
- user worlds or launcher data.

Generated patched Minecraft JARs remain local and must not be published. Each
third-party component keeps its own licence and must be represented in the
release notices and SBOM.

## Recorded state

`LICENSE` contains the canonical Apache-2.0 text.
`manifests/release-license-state.json` records the exact SHA-256 and owner
approvals. The current installer does not redistribute a Java runtime; any
future bundled runtime requires its own licensing decision.
