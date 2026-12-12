# Legal boundary

Sculk may contain Sculk-owned source, patch recipes, manifests, tests, tools, and documentation. It must not distribute Mojang-owned binaries or generated patched Minecraft artefacts.

Sculk does not redistribute Mojang binaries.

Users must use official Minecraft artefacts.

Do not commit or release:

```text
official Minecraft JARs
patched Minecraft JARs
generated runtime JARs
decompiled Minecraft source
extracted Mojang classes
generated overlay .class files
smoke worlds
logs or crash reports
launcher profiles or user data
```

Local generation may lease official Mojang artefacts on the user's machine, verify them, inspect metadata, and generate requested local runtimes. Official inputs and intermediate outputs are removed when the command ends.

Generated patched Minecraft artefacts remain local-only.

Each Minecraft version id is a separate patch target. There is no silent fallback between the configured exact sources in the [current matrix](MINECRAFT-ADAPTERS.md#current-source-matrix), including the final `26.4` release.

Minecraft EULA acceptance remains explicit and separate.
