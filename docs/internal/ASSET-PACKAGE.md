# Owned asset package

`assets.sculk` is a deterministic ZIP containing the former root `assets/`
contents, with paths such as `brand/sculk-logo.svg` and
`icons/launcher/sculk-launcher-icon.png`. It also supplies the required CLIENT
font and GUI packs. Its bytes participate in source and release identity.
Changing media invalidates earlier build evidence.

`.assets/` is exclusively the author's private local input. It is ignored by
Git and omitted from source and installer archives. Builds,
tests and the installer neither read nor create that directory. There is no
unpack task, extraction stage or expanded cache. Assets are validated and read
from the package into bounded memory. No Node ZIP dependency is required.

## Author workflow

Keep editable media in the local `.assets/` directory, the font at
`.assets/client/font/MinecraftFive-Regular.ttf`, and each exact GUI ZIP at
`.assets/client/<version>/Sculk.zip`. After editing these inputs, use JDK 26
and the wrapper.

```powershell
.\gradlew.bat packAssets
```

Only this explicit command reads local inputs and atomically updates the
package. It never edits or removes originals. A clean source checkout or
installer works with the package alone. Fixtures verify consumers in a
workspace without `.assets/`, including when local inputs differ or are linked.

Use `verifyAssetsPackage` for a read-only integrity check. Source archives,
installer ZIPs and bootstrap patch bundles require this check through their
Gradle task dependencies. It reads only `assets.sculk`, never `.assets/`.

## Format and safety

- PNG, SVG and ICO media, plus the required TrueType font at
  `client/font/MinecraftFive-Regular.ttf` and the bounded GUI ZIP for each
  exact version at `client/<version>/Sculk.zip`. The client patch plan requires
  both entries and the launcher installer validates the embedded GUI ZIP.
  The package excludes executables, credentials and Minecraft runtime JARs.
- Relative ASCII paths, slash separators, no traversal, Windows device names,
  case collisions or duplicate names. Packing rejects links. Reading rejects
  linked archives and never follows local author inputs.
- At most 4096 entries and 32 MiB expanded media, with bounded archive size,
  checked sizes and CRC32. Source/release integrity covers the full package's
  SHA-256; CRC32 alone is not authentication.
- Sorted file entries, fixed timestamps and STORED encoding give stable bytes.
- Profile icons are encoded from memory. The server's required final
  `server-icon.png` remains an installation output; source media are never
  unpacked or cached beside the installer.

ZIP is packaging, not encryption. External archive tools can inspect it.
Markdown cannot display a member directly; your original logo remains at
`.assets/brand/sculk-logo.svg` locally.

The local package includes third-party material. Review the font and GUI
redistribution rights before uploading a copy of the package.

## Runtime branding

Client window icons are read from `icons/minecraft-client/` or
`icons/minecraft-client-preview/` inside the package. The startup splash uses
`brand/sculk-atlas.png`, a 2048 x 2048 atlas; `brand/sculk.png` is not its source.
Release runtimes embed the atlas bytes unchanged. Preview runtimes derive the
same exact RGB inverse in memory, preserving every alpha value. Background and
progress-bar channel colours retain their existing source-channel rules.

The existing `copyOwnedFile` patch operation accepts an exclusive `asset`
package-member source instead of a loose `source` file. Package members are
mandatory. `invertRgbForPreview` applies only to packaged PNGs and selects
inversion from the exact official source channel. It does not extract media,
modify `.assets/` or create a persistent expanded package. Runtime JAR entries
are the requested build output. Changing this declaration requires refreshing
the affected adapters' resolved contract hashes.

PNG validation checks role dimensions before decoding pixels. Server icons must
be 64 x 64, launcher icons must be square and at least 256 x 256, and the startup
atlas must be 2048 x 2048. Decoded images are limited to 4,194,304 pixels and
encoded PNG inputs to 32 MiB. The normal check includes a separate 64 MiB JVM
regression for oversized image headers.
