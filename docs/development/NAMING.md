# Sculk naming

This page covers source identifiers. Commit messages and work branches follow
the separate [change conventions](CHANGE-CONVENTIONS.md).

Sculk-owned Java identifiers preserve established initialisms. Type names use uppercase initialisms, such as `SculkCLI`, `HTTPResourceClient`, `JSONParser`, `SHA256Hasher`, and `UserID`.

Lower-camel identifiers lowercase an initialism at the beginning (`jsonParser`, `httpRequest`, `id`) and preserve it after another word (`runtimeJSON`, `requestURL`). Public wire formats are not renamed to follow Java source style.

Accepted initialisms include `ABI`, `API`, `CLI`, `CPU`, `GPU`, `HTTP`, `HTTPS`, `ICO`, `ID`, `IO`, `JDK`, `JSON`, `JVM`, `PNG`, `SHA`, `TCP`, `UDP`, `UI`, `URI`, `URL`, `UUID`, and `XML`.

The convention applies to Sculk-owned source and tests. It does not rename Mojang or Java members, third-party APIs, serialised JSON keys, command-line flags, system properties, environment variables, patch identifiers, launcher fields, or compatibility-sensitive report fields.
