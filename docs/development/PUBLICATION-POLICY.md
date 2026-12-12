# Publication policy

Publication is owner-operated. Preparing source, checking a message, or producing
an audit is not authorisation to commit, push, rewrite history, or publish a release.
Use the [change conventions](CHANGE-CONVENTIONS.md) before preparing a commit.
The shared vocabulary and path boundary live in
[publication-policy.json](../../manifests/publication-policy.json).

## Public source boundary

All directories beginning with a dot are local at every depth. The only exception
is the root `.github/` directory, which contains CI and protection templates;
dot directories nested inside it remain private. Dot files such as `.gitignore`
are not directories and may be deliberate source inputs.

Keep working notes and local reports outside the source distribution. Loose
asset inputs belong in `.assets/`. Builds read the deterministic `assets.sculk`
package without extracting it.
Generated runtimes, Mojang inputs, worlds, launcher state, keys, and build outputs
are never source publication inputs. The verified Gradle wrapper is the sole
approved JAR in source. Runtime retention is independent of source publication.

Ignore rules prevent accidental discovery; they do not remove tracked files or
old history. Review the exact staged paths and use both independent guards:

```powershell
node scripts/git-workflow.mjs verify-index
node scripts/git-workflow.mjs verify-history
```

`verify-index` inspects the complete index, including already tracked ignored
paths. `verify-history` inspects every tree reachable from the pinned local HEAD,
so adding a private file and later deleting it still fails. Neither command
contacts a remote or changes the index. They reject symlinks and submodules.
They check paths and entry types, not arbitrary sensitive text inside an otherwise
allowed source file; a content review remains necessary.

For a subsequent push, `verify-history <full-base-commit>` reviews `base..HEAD`.
The base must be the independently verified destination commit, present locally
and ancestral to HEAD. Do not select a convenient base to hide private history.
For first publication, review the complete history with no base. A failure requires
an owner decision about preserving private history and preparing public history;
the tool never rewrites it. A clean exported source archive is a different artefact
from a push of the existing repository.

The source-audit archive uses an allowlist and independently excludes local dot
directories, including those accidentally tracked. This does not certify the
repository's history. Public CI checks the committed index boundary. Branch and
tag protection files are templates until applied and verified on the actual host.

## Commit and push times

Schedule maintainer commits and pushes separately at five-minute boundaries
in Europe/Warsaw. The minute must be divisible by five and the second must
be zero. Complete the checks first. If a slot is missed, wait for the next one.
Use the same slot for the author and committer timestamps of a new commit.
Record the actual local push start and completion times. GitHub records the
remote event on its own clock after receiving the update.

## Commit-derived local file dates

The maintainer records local file dates from complete Git history after a
commit. This step requires a clean working tree and index. Checking
both creation and modification dates requires a compatible Windows file system.

For each selected tracked regular file:

- Creation and last modification times both use the committer timestamp of the last commit changing its
  path's blob or mode against that commit's first parent. A merge that introduces
  a change records the integration commit.
- A rename uses the commit that introduced the new path. Ambiguous renames
  or conflicting merge origins require review.
- Default scope covers present files changed by HEAD. The explicit `all` scope
  covers every present public tracked file, including after checkout or merge.
- Filesystem timestamps are a local projection of recorded history, not proof of
  physical creation. Preserve file bytes, archive contents, access
  times, commit dates, and `.git` metadata.

Apply only after a successful authorised commit. Do not fabricate author or
committer dates to fit a schedule. Record previous dates and hashes
in a local journal and inspect any interrupted operation before retrying.
Never roll dates back over a concurrent content edit. Links, junctions, multiple
hard links, dirty tracked files, custom content filters, and shallow history block
application.

Git pushes transmit objects and refs, not Windows creation or modification times.
Before an authorised push, verify the selected source and the dates of the
changed files. Preserve those dates during the push. Record actual dispatch
and completion separately. After a clone, the same local policy and complete
history are needed to reconstruct file dates. A remote receive timestamp cannot
be inferred from a local completion time.

These semantics follow Git's recorded
[commit dates and parent relationships](https://git-scm.com/docs/git-log) and
Windows' separate [file timestamp fields](https://learn.microsoft.com/en-us/windows/win32/api/fileapi/setfiletime).

## Authorised publication sequence

1. Review the exact diff and scope, then validate the commit and branch names.
2. Check the index boundary, relevant tests, strict dependency verification,
   artefact checksums, and source/asset provenance. Retain declared local runtimes.
3. Create only the explicitly authorised commit using the owner's identity.
   Apply and verify the corresponding local dates.
4. Review the exact outgoing history, destination, pinned HEAD, and release gates.
   Recheck HEAD, branch, and index immediately before dispatch. Push only the
   approved commit to the approved branch; no force, mirror, blanket tag push,
   or delayed retry with a different HEAD.
5. Preserve observed results in local reports. Do not print credential-bearing
   remote URLs or raw authentication output. A source push is not a product
   release; public distribution requires an independently green release gate.

No automated hook, global Git setting, scheduled push, or account identity is
installed by this policy. npm/npx distribution remains deferred.
