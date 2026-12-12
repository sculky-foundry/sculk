# Commit and branch conventions

Describe one coherent change per commit. Review the final staged diff before
choosing its name; do not use a task title as a substitute for that review.
The machine-readable vocabulary is [publication-policy.json](../../manifests/publication-policy.json).

## Commit messages

Use `type(scope): imperative English summary`, at most 72 characters. Start the
summary with a lowercase verb, name the affected behaviour, and omit the final
period. Use printable ASCII in the subject for consistent tooling.

| Type | Use |
| --- | --- |
| `feat` | Add observable functionality |
| `fix` | Correct a demonstrated defect |
| `perf` | Improve performance with supporting evidence |
| `refactor` | Improve structure while preserving behaviour |
| `test` | Add or correct verification |
| `docs` | Change documentation |
| `build` | Change building, dependencies, or packaging |
| `ci` | Change automated workflow configuration |
| `chore` | Maintain repository policy or tooling outside the types above |
| `revert` | Explicitly undo an identified change |

Scopes are `installer`, `launcher`, `server`, `patcher`, `runtime`, `client`,
`assets`, `build`, `ci`, `docs`, `policy`, and `release`. Choose the responsibility
that owns the change. Add a scope only when an actual new responsibility needs it.

Examples:

```text
fix(runtime): preserve retained outputs during verification
feat(installer): install all versions with launcher profiles
docs(policy): define publication boundaries and file dates
```

Write a concise body separated by a blank line. Explain the problem, the
observable change and any compatibility impact. State which checks ran and
identify any material gaps. Match the subject and body to the final staged
diff. A breaking public
contract uses `!`, for example `feat(installer)!: change server destinations`,
and requires a `BREAKING CHANGE: ...` explanation and migration guidance.
Do not describe a behaviour change as a refactor. Avoid `update files`, `fix bugs`,
`WIP`, incidental dates, and unrelated changes grouped solely for convenience.

Validate an existing UTF-8 message file without creating a commit:

```powershell
node scripts/git-workflow.mjs validate-message path/to/commit-message.txt
```

Validation checks the grammar and vocabulary. Review still establishes whether
the English imperative and claimed behaviour accurately describe the diff.
Existing history is not renamed to fit this convention.

## Branch names and promotion

`main` and `develop` are branches of one repository. `main` is the stable state;
`develop` is the integration state. A temporary work branch describes a bounded
outcome using `codex/<verb>-<object>[-<qualifier>]`:

```text
codex/preserve-runtime-retention
codex/install-all-versions
codex/enforce-publication-boundary
```

Use 2–8 lowercase alphanumeric words separated by single hyphens, starting with
a letter, and at most 70 characters including `codex/`. Choose the verb from the
intended action, the object from the owning responsibility, and a qualifier only
to distinguish a real scope. Avoid personal names, dates, sequence numbers,
`feature-name`, `misc`, and implementation details that do not explain the result.
When a name already exists, inspect its purpose and select a meaningful qualifier;
never replace an existing branch or add an arbitrary counter.

```powershell
node scripts/git-workflow.mjs validate-branch codex/preserve-runtime-retention
node scripts/git-workflow.mjs validate-promotion codex/preserve-runtime-retention develop
```

The promotion path is `codex/<description> -> develop -> main -> X.Y.Z`.
Creating branches, commits, merges, tags, or pushes requires an explicit owner
request. The historical local main-only state does not require an automatic
migration and is not permission to create or publish branches.

See [publication policy](PUBLICATION-POLICY.md) for the boundary and timestamp
requirements that apply before an authorised push.
