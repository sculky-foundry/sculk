# Commit and branch conventions

Describe one coherent change per commit. Review the final staged diff before
choosing its name; do not use a task title as a substitute for that review.
The machine-readable vocabulary is [publication-policy.json](../../manifests/publication-policy.json).

## Commit messages

Use a short English title in the imperative. Start with a capitalised verb,
describe the specific change and omit the final full stop. Use printable ASCII
and keep the title within 72 characters.

```text
Release batch permits before returning results
Resolve test paths and retry transient Gradle downloads
```

A single line is enough when the title explains the change. For extra context,
leave a blank line before the body and explain the problem, compatibility
impact, checks performed and any material gaps. Avoid vague titles such as
`Update files`, `Fix bugs` and `WIP`.

### Scoped alternative

The validator also accepts `type(scope): imperative English summary`. Start the
summary after the prefix with a lowercase verb. The same length limit applies
to the entire title.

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

For a breaking public contract, use `!` in the scoped form, for example
`feat(installer)!: change server destinations`, and include a
`BREAKING CHANGE: ...` explanation and migration guidance in the body.

### Validation

Validate an existing UTF-8 message file without creating a commit:

```powershell
node scripts/git-workflow.mjs validate-message path/to/commit-message.txt
```

Validation checks the title format and any type and scope. Review the opening
verb for imperative mood and check that the title accurately describes the diff.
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
