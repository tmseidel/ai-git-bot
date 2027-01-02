# PR Maintenance

> Workflow key: **`pr-maintenance`** · Opt-in per bot.

## The problem it solves

The base branch of a pull request moves on while the pull request waits for review — and sooner or later the pull request has merge conflicts. This happens a lot with pull requests the coding agent opens: several issues are implemented in parallel, one of them is merged, and the others conflict. **PR Maintenance** brings such a pull request up to date: it merges the base branch into the pull request's branch and, when that conflicts, lets an AI agent resolve the conflicts. When the conflicts cannot be resolved safely, nothing is pushed and the pull request is handed over to a human.

The same workflow also fixes **agentic-review findings** on request: `@bot fix O12-F3` lets the coding agent fix the finding on the pull request's branch and pushes the fix as one commit (see [Fixing review findings](#fixing-review-findings-bot-fix)).

## When it runs

- When the bot is **assigned** to the pull request.
- On the comment command **`@bot resolve-conflicts`** — on pull requests of people and on pull requests the coding agent opened alike. On an agent's pull request the command goes to this workflow, not to the coding agent.
- On the comment command **`@bot fix <finding-ref> [<finding-ref> …]`**, e.g. `@bot fix O12-F3` or `@bot fix O12-F3 O12-F5` — on both kinds of pull requests as well; see [Fixing review findings](#fixing-review-findings-bot-fix).

It does **not** run when a pull request is opened or updated, so its own push never starts it again. The bot does not notice by itself that a base branch moved (no Git provider reports that to a pull request); assign the bot or comment the command when a pull request needs it. The user whitelist applies as for every command.

## What it does

1. Checks out the pull request's branch for pushing back and fetches the history of both branches (a shallow checkout is completed once, so the merge base can be found).
2. **Already up to date** — the branch contains every commit of the base branch: a short comment, nothing is pushed, no AI request.
3. **No conflicts** — the merge commit (`Merge branch '<base>' into <head>`) is pushed, no AI request.
4. **Conflicts** — up to `maxConflictedFiles` conflicted files go to the bot's **coding agent**, which resolves them exactly the way it implements an issue: several rounds, the context tools (`cat`, `rg`, `git-log`, …), `write-file` / `patch-file`, and the project's validation (`mvn`, `npm`, …) with retries, posting the same progress comments — on the pull request. Its task message contains each conflicted file with its conflict markers (including the merge base's version), the commits of both sides since the merge base that touched those files, the pull request's title and description, and the issues the description references. Like for an issue, the agent may also change other files, e.g. code the merge broke. It runs in a fresh session: on a pull request the coding agent opened, the conversation of that pull request stays untouched. The bot's issue-implementation prompt is the agent's system prompt here too, and the task message tells the agent to apply its rules (conventions, style, tests, validation) to the change as to an issue; only what the prompt says about branches, commits and pull requests yields to the task.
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

## Fixing review findings (`@bot fix`)

Agentic reviews publish every finding with a reference such as `O12-F3`. Comment **`@bot fix O12-F3`** (several references separated by spaces or commas), in the conversation or as a reply in a thread on the changed lines, and the bot fixes them on the pull request's branch:

1. **Only a strict reference list is the command.** `@bot fix O12-F3 O12-F5` is; `@bot fix the typo` or `@bot fix O12-F3 please` is not and keeps its ordinary routing (on an agent's pull request it goes to the coding agent as before).
2. **References are resolved on this pull request** — published agentic reviews of this repository and pull request, by any bot whose Git integration points to the same Git host (same provider and URL), so a review bot can review and a coding bot can fix. A reference that is not a finding (`O12`, `O12-A`), unknown, withdrawn before publication, still a draft, or from another pull request, repository or Git host is refused and listed in the reply. A finding that later reviews still report is fixed as the newest of them describes it. When no reference is left, the bot replies and makes no AI request. More references than `maxFindingsPerFix`: a reply, no AI request.
3. **Fork pull requests** get a notice and no AI request, as for `resolve-conflicts`.
4. The pull request's branch is checked out and the bot's **coding agent** fixes the findings exactly the way it implements an issue (context tools, `write-file` / `patch-file`, validation with retries, progress comments), with the bot's issue-implementation prompt and its rules. Its task message contains each finding (severity, category, title, explanation, impact, recommendation, locations), the pull request's title and description and its diff — all as quoted data. When a finding is wrong or cannot be fixed with confidence, the agent is told to leave it and say why.
5. **Checks before anything is pushed** (done by the bot):
   - the coding agent finished — with validation enabled (`agent.validation.*`), only after its validation passed,
   - the checkout is still on the commit the run started from (the agent neither committed nor switched branches),
   - the agent changed at least one file,
   - no changed file contains conflict markers.
6. Checks pass: **one commit** is pushed, `Fix O12-F3: <finding title>` (for several findings `Fix O12-F3, O12-F5` with one line per finding), with the agent's summary in the message. The reply links the commit and lists the findings, the agent's summary and any refused references.
7. The agent gives up, changes nothing, its validation keeps failing or a check fails: **nothing is pushed**, and the reply names the reason and the agent's note.

The push is a normal push to the pull request's branch, so the regular review runs again on it (when the bot reviews updated pull requests) and re-checks the fix. If new commits arrive on the branch during the run, nothing is pushed and the run ends as cancelled, as for `resolve-conflicts`.

A fix does not record feedback on the finding; use `@bot feedback O12-F3 …` for that.

## Settings

Set these on **System settings → Workflow configurations → Workflows → PR Maintenance**.

| Setting | Type | Default | What it controls |
|---|---|---|---|
| `maxConflictedFiles` | integer (1–200) | `20` | Upper bound on the conflicted files the agent resolves. With more conflicted files the pull request is handed over to a human without an AI request. |
| `maxFindingsPerFix` | integer (1–20) | `5` | Upper bound on the finding references one `@bot fix` command may name. A command with more is refused without an AI request. |

The coding agent runs with the bot's coding-agent configuration: its system prompt, its selected tools and the shared `agent.budget.*` / `agent.validation.*` settings; see [AGENT.md](AGENT.md#configuration-reference).

## Comments it posts

| Situation | Comment |
|---|---|
| Up to date | ✅ the branch already contains every commit of the base branch |
| Merged without conflicts | ✅ merged and pushed |
| Conflicts resolved | ✅ merged, with the conflicted files and the agent's summary (plus the coding agent's status comment) |
| Hand-over | ⚠️ the reason, the conflicted files, the agent's note (if any), and the people asked to take over |
| Head moved | ⏹️ new commits arrived during the run; nothing was pushed |
| Finding fixed (`@bot fix`) | ✅ the findings, a link to the pushed commit, the agent's summary and any refused references |
| Finding not fixed | ⚠️ the reason, the agent's note (if any) and any refused references |
| Nothing to fix / too many references | ⚠️ the refused references and why, or the limit; no AI request |

The comments are in the bot's **Response Language** when one is set.

## Data model

No tables. The run, its steps and its AI usage are recorded like every PR workflow run.
