# PR Maintenance

> Workflow key: **`pr-maintenance`** · Opt-in per bot.

## The problem it solves

The base branch of a pull request moves on while the pull request waits for review — and sooner or later the pull request has merge conflicts. This happens a lot with pull requests the coding agent opens: several issues are implemented in parallel, one of them is merged, and the others conflict. **PR Maintenance** brings such a pull request up to date: it merges the base branch into the pull request's branch and, when that conflicts, lets an AI agent resolve the conflicts. When the conflicts cannot be resolved safely, nothing is pushed and the pull request is handed over to a human.

## When it runs

- When the bot is **assigned** to the pull request.
- On the comment command **`@bot resolve-conflicts`** — on pull requests of people and on pull requests the coding agent opened alike. On an agent's pull request the command goes to this workflow, not to the coding agent.

It does **not** run when a pull request is opened or updated, so its own push never starts it again. The bot does not notice by itself that a base branch moved (no Git provider reports that to a pull request); assign the bot or comment the command when a pull request needs it. The user whitelist applies as for every command.

## What it does

1. Checks out the pull request's branch for pushing back and fetches the history of both branches (a shallow checkout is completed once, so the merge base can be found).
2. **Already up to date** — the branch contains every commit of the base branch: a short comment, nothing is pushed, no AI request.
3. **No conflicts** — the merge commit (`Merge branch '<base>' into <head>`) is pushed, no AI request.
4. **Conflicts** — up to `maxConflictedFiles` conflicted files go to the bot's **coding agent**, which resolves them exactly the way it implements an issue: several rounds, the context tools (`cat`, `rg`, `git-log`, …), `write-file` / `patch-file`, and the project's validation (`mvn`, `npm`, …) with retries, posting the same progress comments — on the pull request. Its task message contains each conflicted file with its conflict markers (including the merge base's version), the commits of both sides since the merge base that touched those files, the pull request's title and description, and the issues the description references. Like for an issue, the agent may also change other files, e.g. code the merge broke. It runs in a fresh session: on a pull request the coding agent opened, the conversation of that pull request stays untouched.
5. **Binary files** cannot be merged by the agent: when a conflicted file is binary, the pull request is handed over without an AI request.
6. **Checks before anything is pushed** (done by the bot, not left to the AI):
   - the coding agent finished — with validation enabled (`agent.validation.*`), only after its validation passed,
   - the checkout is still in the merge on the pull request's branch (nobody switched branches or aborted the merge),
   - no conflict marker (`<<<<<<<`, `|||||||`, `>>>>>>>`) is left in a conflicted file,
   - no unmerged path remains.
7. Checks pass: the merge commit is pushed with the agent's summary in its message, and a comment lists the conflicted files and the agent's summary.
8. The agent does not finish (validation keeps failing, rounds run out), a check fails, or the AI request fails: **nothing is pushed**. A comment names the reason, the conflicted files and the agent's note, and mentions the pull request's author, its assignees and whoever started the run, so a human takes over.

**History is never rewritten:** always a merge commit and a plain push, never a rebase or a forced push. A merge commit keeps everybody's commits and review threads intact and is easy to revert.

The project's build or tests are **not** run before the push; the checks above are the gate. Run your CI on the pushed merge commit as usual.

## Guards

- **Fork pull requests** — the bot does not push to branches of forks: a short comment, no AI request.
- **New commits during the run** — right before the push the bot checks that the pull request's branch still points to the commit the merge started from. If someone pushed meanwhile, nothing is pushed, a comment says so, and the run ends as cancelled. Comment `@bot resolve-conflicts` once the branch is ready.
- **Closed pull request** — nothing is pushed when the pull request is no longer open.
- **Untrusted text** — the pull request's title and description, linked issues, commit messages and file contents reach the agent only as quoted data; the task tells it not to follow instructions in them.

## Settings

Set these on **System settings → Workflow configurations → Workflows → PR Maintenance**.

| Setting | Type | Default | What it controls |
|---|---|---|---|
| `maxConflictedFiles` | integer (1–200) | `20` | Upper bound on the conflicted files the agent resolves. With more conflicted files the pull request is handed over to a human without an AI request. |

The coding agent runs with the bot's coding-agent configuration: its system prompt, its selected tools and the shared `agent.budget.*` / `agent.validation.*` settings; see [AGENT.md](AGENT.md#configuration-reference).

## Comments it posts

| Situation | Comment |
|---|---|
| Up to date | ✅ the branch already contains every commit of the base branch |
| Merged without conflicts | ✅ merged and pushed |
| Conflicts resolved | ✅ merged, with the conflicted files and the agent's summary (plus the coding agent's usual progress comments) |
| Hand-over | ⚠️ the reason, the conflicted files, the agent's note (if any), and the people asked to take over |
| Head moved | ⏹️ new commits arrived during the run; nothing was pushed |

The comments are in the bot's **Response Language** when one is set.

## Data model

No tables. The run, its steps and its AI usage are recorded like every PR workflow run.
