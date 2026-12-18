# PR Review

> Workflow key: **`review`** · Enabled by default on every bot.

## The problem it solves

Every pull request should get a careful review, but human reviewers are busy and
small PRs often merge without a second pair of eyes. **PR Review** guarantees
that every pull request gets an AI review with concrete, actionable feedback the
moment it opens or updates.

This is the built-in default workflow — it runs on every bot with no setup
beyond connecting the bot to your Git host and AI provider.

## What it does

- On PR open or update, it reads the diff and posts a single Markdown review
  comment with a summary and findings.
- It answers follow-up questions when you mention the bot (`@bot …`) in a PR
  comment.
- It responds to bot mentions inside inline (line-level) diff comments.
- It processes review submissions that mention the bot.
- It cleans up its per-PR state when the PR closes.
- Optionally, it applies a formal review action (approve / request changes) —
  see below.

## Settings

Set these on **System settings → Workflow configurations → Workflows → PR
Review**. The defaults work well; tune them only if your model has an unusually
small or large context window.

| Setting | Default | What it controls |
|---|---|---|
| `maxDiffCharsPerChunk` | `120000` | How large a diff can be before it is split into chunks for review. |
| `maxDiffChunks` | `8` | Maximum number of chunks reviewed for one PR. Extra chunks are skipped. |
| `retryTruncatedChunkChars` | `60000` | If a chunk is too big for the model, it is truncated to this size and retried once. |
| `postReviewAction` | `NONE` | Formal review state submitted after every review: `NONE`, `APPROVE` or `REQUEST_CHANGES`. See [Post-review action](#post-review-action). |

Large PRs are automatically split into chunks and reviewed piece by piece, so a
big diff never silently fails.

## Post-review action

The bot can optionally submit its review with a formal review decision, set with
the `postReviewAction` setting above:

| Value | Effect |
|---|---|
| `NONE` (default) | Only the comment is posted. |
| `APPROVE` | The bot approves the PR. |
| `REQUEST_CHANGES` | The bot requests changes on the PR. |

The action is the same after every review, whatever the review found. For a decision
based on the review's findings, use the formal review decision of
[Agentic PR Review](PR_WORKFLOWS_AGENTIC_REVIEW.md#formal-review-decision).

GitHub, Gitea, GitLab and Azure DevOps support it; on Bitbucket Cloud only the comment is
posted. On GitHub and Gitea the review and the decision are one review entry. When the
provider refuses the decision, for example an approval of the bot's own pull request, the
review is posted as a plain comment. On GitLab and Azure DevOps the review is posted first
and the decision follows; when the provider refuses the decision, for example an approval of
a merge request the bot has already approved, the review stays posted without it and the
bot logs a warning. On Azure DevOps the decision is a reviewer vote, see
[Post-review action and votes](AZURE_DEVOPS_SETUP.md#post-review-action-and-votes).

Up to 1.34 this was the **Post-review Action** of the Git integration; see the
[migration guide](MIGRATION_1.34_TO_1.35.md#post-review-action-moves-to-the-pr-review-workflow).

## The review prompt

The review is driven by the operator-editable **Code-Review System-Prompt**
under **System settings → System prompts**. Edit it to change the review's tone,
focus, or policies; changes take effect on the next review.

## Enabling / disabling

PR Review is enabled by default via the seeded `Default` configuration. To turn
it off, untick **PR Review** in the workflow configuration assigned to the bot
(or clone the configuration and remove it there).

## See also

- [PR Workflows overview](PR_WORKFLOWS.md)
- [Agentic PR Review](PR_WORKFLOWS_AGENTIC_REVIEW.md) — a deeper review that
  reads the surrounding code first.
