# Glob patterns

Every setting that selects repository files by pattern uses the same rules:

- the PR Review **Excluded file patterns**
- the README Sync and i18n Coverage **included file patterns**
- the `paths:` line of a [lesson](WORKFLOW_LESSONS.md)
- the [file-transfer](FILE_TRANSFER.md) allowed paths
- the agent's `find` tool and the `-g` filter of its `rg` tool

The rules are those of `.gitignore` (see `man gitignore`, *PATTERN FORMAT*), plus `{a,b}`
alternatives as in ripgrep. If you know how `.gitignore` or `rg -g` treat a pattern, you know
how the bot treats it.

Branch filters are different: they match branch names, not file paths, and follow Gitea's
syntax. See [PR Workflows](PR_WORKFLOWS.md).

## Syntax

| Pattern | Matches | Does not match |
|---|---|---|
| `*.lock` | `yarn.lock`, `web/yarn.lock` (no `/` → any depth) | |
| `/README.md` | `README.md` (leading `/` → only at the root) | `doc/README.md` |
| `doc/*.md` | `doc/intro.md` (inner `/` → from the root) | `doc/sub/a.md`, `x/doc/a.md` |
| `doc/**/*.md` | `doc/intro.md`, `doc/a/b/c.md` | `README.md` |
| `**/generated/**` | `generated/A.java`, `src/generated/B.java` | `src/generator/C.java` |
| `build/` | everything below any `build` directory | a file named `build` |
| `src/**` | everything below `src/` | |
| `**` | every path | |
| `messages_??.properties` | `messages_de.properties` | `messages_de_CH.properties` |
| `[abc].txt`, `[a-z].txt`, `[!0-9].txt` | one character of / not of the class | |
| `*.{java,kt}` | `App.java`, `App.kt` | `App.md` |
| `\*.txt` | a file literally named `*.txt` | `a.txt` |

- `*` and `?` never match `/`. Only `**` as a whole path segment (`**/x`, `x/**`, `a/**/b`)
  spans directories, and `a/**/b` also matches `a/b`.
- Matching is **case-sensitive**: `README.md` does not match `readme.md`.
- Patterns use `/` between directories. `\` escapes the next character.

## Lists and `!`

When a setting takes several patterns, a pattern starting with `!` removes paths again, and
the **last** pattern that matches decides:

```text
doc/**/*.md, !doc/adr/**        # all docs except architecture decision records
*.json, !package.json           # exclude every JSON file except package.json
```

As in `.gitignore`, a path that no pattern matches is not selected. A `!` pattern only takes out
paths that an earlier pattern selected, so a list made up only of `!` patterns selects nothing.
The agent's `find --include` is the one exception: like `rg -g`, a list of only `!` patterns
there selects every file except the excluded ones.

In a comma-separated setting, a comma inside `{…}` belongs to the pattern, so
`*.{java,kt}, docs/**` is two patterns. Write `\,` for a comma in a file name.

## Invalid patterns

An unclosed `[` or `{`, a `}` without a `{`, nested `{…}` and POSIX classes such as
`[[:alpha:]]` are invalid:

- A lesson with an invalid `paths:` pattern is refused when it is written.
- The agent's `find` and `rg` tools fail the call and give the reason.
- In workflow settings and the file-transfer allowlist, the pattern is ignored and a
  warning is logged.
