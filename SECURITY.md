# Security policy

## Reporting vulnerabilities

Do not publish suspected vulnerabilities, unsafe installer behaviour, world-corruption risks, credentials, or private launcher data in a public issue. Use the repository host's private security-advisory channel when it becomes available.

Include the affected Sculk version, exact Minecraft version, `CLIENT` or `SERVER` target, reproduction steps, and redacted diagnostics. Do not attach Minecraft worlds, account tokens, official or patched Mojang JARs, or launcher-profile files containing private data.

## Supported versions

Machine-readable support and validation state lives in:

- [`supported-versions.json`](manifests/supported-versions.json)
- [`validation-status.json`](manifests/validation-status.json)
- [`manual-smoke-evidence.json`](manifests/manual-smoke-evidence.json)
- [`runtime-safety-policy.json`](manifests/runtime-safety-policy.json)

Build success alone is not runtime support. Evidence must match the source commit when available, dirty/clean state, canonical source SHA-256, exact Minecraft and official-source versions, official-input SHA-256, canonical patch-set and overlay digests, public target, Java vendor/version, resulting runtime SHA-256, automated result, manual result when applicable, and smoke platform.

## Security boundaries

Sculk does not distribute official or patched Minecraft JARs. Downloads, archive extraction, path mutation, patch matching, profile publication, and cleanup are fail-closed. See [the installation contract](docs/public/INSTALLATION-GUIDE.md) and [the legal boundary](docs/internal/LEGAL-BOUNDARY.md).
