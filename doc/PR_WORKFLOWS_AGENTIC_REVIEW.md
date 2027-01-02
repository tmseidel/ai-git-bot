# Agentic PR Review

> Workflow key: **`agentic-review`** · Opt-in per bot.

## The problem it solves

A plain diff review sees only the changed lines. But the *right* review often
depends on code the diff doesn't show — the function being called, the test that
already covers this path, the convention used elsewhere in the module.
**Agentic PR Review** lets the bot explore the surrounding codebase before it
writes its review, so its feedback is grounded in how your project actually
works, not just the diff in isolation.

Use it instead of (or alongside) plain **PR Review** when you want deeper,
context-aware feedback and are willing to spend more time and tokens per review.

## What it does

- Reads the pull request and looks around the repository as needed before
  forming an opinion.
- Focuses on the files that matter first, so it handles large PRs without
  drowning in noise.
- Records its findings and an overall assessment through dedicated review tools;
  the bot persists them and renders one review comment in a fixed layout (see
  below). The model never writes the comment text itself.
- Optionally updates one progress comment with the latest activity,
  round and completed inspection tool-call counts, start time, and elapsed time.
- Optionally submits a formal review decision (approve / request changes) — see
  below.

The bot is **read-only**: this workflow never commits, pushes, creates branches,
or changes your code. Its outputs are the review comment and, when enabled, the
progress comment, comments on the changed lines and formal review decision.

## Settings

Set these on **System settings → Workflow configurations → Workflows → Agentic
PR Review**.

| Setting | Type | Default | What it controls |
|---|---|---|---|
| `enableProgressComments` | boolean | `false` | Create and update one progress comment per review or clarification. Supported by GitHub, Gitea, GitLab, and Bitbucket Cloud. The *Latest activity* line names what each finished round did — files inspected, findings recorded, assessment set, review completed — and the counter covers every tool call, not just inspection. Updates are at least 15 seconds apart, except the first round that records tool calls and the final state, which are written immediately. |
| `enableFormalReviewDecision` | boolean | `false` | Let the bot approve or request changes, not just comment. It requests changes as soon as a severity has more findings than its threshold below, and approves otherwise; with none of the severity thresholds set it only comments. The decision is computed from the stored findings — it is never asked of the model. See [Formal review decision](#formal-review-decision). |
| `blockerThreshold` | integer | *(empty)* | Maximum allowed `BLOCKER` findings for an approval, otherwise changes are requested. `0` requests changes on any `BLOCKER` finding. Empty means `BLOCKER` findings are not counted. |
| `mediumThreshold` | integer | *(empty)* | Maximum allowed `MEDIUM` findings for an approval, otherwise changes are requested. `0` requests changes on any `MEDIUM` finding. Empty means `MEDIUM` findings are not counted. |
| `lowThreshold` | integer | *(empty)* | Maximum allowed `LOW` findings for an approval, otherwise changes are requested. `0` requests changes on any `LOW` finding. Empty means `LOW` findings are not counted. |
| `enableInlineFindings` | boolean | `false` | Post the findings on the changed lines, next to the code, instead of in the review comment; see [Comments on changed lines](#comments-on-changed-lines). |
| `feedbackEnabled` | boolean | `false` | Accept `@bot feedback …` commands on this bot's reviews, and keep the evidence a review was produced from (task, diff, prompt, revisions) so that feedback can later be analysed against what the bot actually saw. With this off, feedback commands are consumed silently when they name a target and left to their ordinary routing otherwise, and no snapshot is kept; reviews are created identically. Snapshot size and retention are instance-wide settings ([Deployment](DEPLOYMENT.md#agentic-review-feedback-and-lessons-optional)). |
| `learningMode` | enum | `OFF` | `OFF` or `CURATED`. With `CURATED`, learning maintainers write lessons from feedback and activate them through `@bot learning …` comments, and active lessons that apply to the change are added to each review's opening message; see [Lessons](WORKFLOW_LESSONS.md). Stored lessons are kept when the mode is switched off. |
| `learningMaintainers` | text | *(empty)* | Git accounts allowed to manage lessons, one per line. Empty means nobody; permission to give feedback does not include it. |

How much the agent may explore before it has to submit its review is
`agent.budget.max-rounds` (default 20); tokens per call and history size come
from `agent.budget.*` too. See [AGENT.md](AGENT.md#configuration-reference).

Progress comments show timestamps in UTC without fractional seconds. Review
decisions and findings remain in the separate final review.

The same setting applies to agentic clarification requests. Each request has
its own progress comment and publishes the final answer separately.
Progress comments are optional: creation or update failures are logged and do
not change the review or clarification outcome. If creation fails, that run
continues without progress. Activity write attempts are at least 15 seconds
apart, even after a failed update; terminal updates are attempted once immediately.

### The review comment

Every completed agentic review is rendered from the stored review, so the layout
is identical for every provider: a heading with the review reference (`O1234`),
a verdict line with the severity totals, the overall assessment (`O1234-A`),
one section per finding (`O1234-F1`, …) with title, source locations, evidence,
impact and recommendation, and a "Coverage and limitations" section when the
model recorded what it inspected or could not verify. Headings
start at `#` so the comment keeps a usable outline on every provider.
A finding's reference is stable: correcting, withdrawing or re-sorting findings
never renumbers it, and a later review that still finds the problem keeps the
reference of the first one. An inconclusive review says so prominently, and a review
without findings renders an explicit zero-findings section.

The comment ends with a configurable footer (Markdown), by default
`*Agentic review by [AI Git Bot](https://gitbot.eu)*`. Set
`REVIEW_COMMENT_FOOTER` (property `review.comment.footer`) to your own text, or
to an empty value to publish reviews without a footer.

The answer to a follow-up carries its own footer, by default
`*Agentic review follow-up by [AI Git Bot](https://gitbot.eu)*`, configured with
`REVIEW_COMMENT_CLARIFICATION_FOOTER` (property
`review.comment.clarification-footer`). It is separate because a follow-up is a
read-only answer rather than a review.

The model submits findings individually and sets the assessment once; the
comment is built from those records, not from a prose reply. A reply written as
text is not published.

### Suggested changes

When a small edit fixes a finding completely, the finding carries a **suggested
change**: the exact lines to replace and their replacement. The review comment
shows it as a diff below the recommendation, on every provider.

- A suggestion can only replace lines that are part of the pull request's diff,
  at most 50 of them. The bot looks the lines up in the diff and leaves out a
  suggestion it cannot find there exactly once; the finding is kept.
- Files with Windows (CRLF) line endings get no suggested changes.
- `@bot fix O1234-F1` receives the suggested change too.

### Comments on changed lines

With `enableInlineFindings`, the review posts every finding on its line or file,
with its suggested change. The review comment then only lists these findings and
contains all others in full. With the setting off, the review comment contains
everything.

Findings can be posted on every provider. Applying a suggested change with one
click works on GitHub, GitLab, Bitbucket Cloud and Azure DevOps. On Gitea, the
suggested change is shown as a diff.

- A finding about a changed file as a whole, such as a wrong file name, or about
  lines the pull request's diff does not show is posted on the file. Gitea has no
  comments on files: there it goes on the first line of the file that the diff shows.
- A finding stays in the review comment in full when it names no changed file, when
  it is about removed lines, or when the comment cannot be posted.
- Every finding is posted only once. A re-review that still finds the problem
  lists it in the review comment under the same reference, marked as still open.
  A new description or suggested change does not appear on the lines;
  `@bot fix` uses the newest one.
- When a re-review finds a finding fixed, the bot resolves its threads. This needs
  Gitea 1.26 or later; on older versions they stay open. The review comment lists
  the fixed findings either way.
- `@bot fix O1234-F1` and questions to the bot also work as a reply in a thread.
- Applying a suggestion adds a commit to the pull request. Check it like any
  other change first: the bot does not build or test suggested changes.

### Reviewing a pull request again

When the pull request already has a completed review of the same bot, the new
review is a *re-review* of it, so that fixing findings visibly reduces them
instead of a fresh review reporting a different set:

- The model receives the previous review's findings and the changes since the
  commit that review reviewed. It must account for every previous finding: one
  that is still present is reported again and linked to it (`continues`), one
  that is fixed is resolved with a reason. The review cannot complete while a
  previous finding is neither.
- New findings must point into code changed since the previous review. A
  problem in unchanged code is reported only when it is a blocker; the bot
  refuses other new findings there. This keeps a re-review from listing
  problems that already existed but were not reported the first time.
- The comment starts with the progress (`Re-review of O41: 2 resolved · 1 still
  open · 0 new`), marks each finding that is still open, and lists the resolved
  findings with their reasons.
- A finding keeps its reference until it is fixed: `O41-F2` is still `O41-F2` in
  the review `O57`. The findings that `O57` adds are numbered `O57-F…`; the
  numbers can have gaps.
- When the changes since the previous review cannot be determined — the
  previously reviewed commit no longer exists (for example after a force push)
  or the diff exceeds 32 MiB — the previous findings are still accounted for,
  but new findings are not restricted.

The links are stored with the findings, so the
[review-quality](USER_GUIDE.md#resolved-persisting-and-new) figures for resolved,
persisting and new findings are exact for re-reviews.

### New commits during a review

Right before publishing, the bot compares the pull request's current head with
the commit it reviewed. When commits were pushed in between, the review no
longer describes the pull request, so it is stored but not posted, and no formal
decision is submitted. Instead the bot posts a short notice as a review comment
naming both commits — which also answers a pending review request for the bot —
and the workflow run ends as **Cancelled**; the progress comment, when enabled,
says *Cancelled* as well. No new review starts by itself: request one once the
pull request is ready (or let **Run workflow when PR head is updated** review
the new commits).

## Asking about a finding

A follow-up (`@bot clarify …`, or a plain mention) answers questions about a
review that was already published. It starts without the earlier conversation,
so when you cite a reference such as `O1234-F1` the bot looks it up instead of
guessing: it reads the stored reviews of this pull request — list them, read one
target (`O1234`, `O1234-F1`, `O1234-A`), or search their findings by text. The
lookup only ever sees this bot's reviews on this pull request; references from
anywhere else do not resolve.

### Formal review decision

When `enableFormalReviewDecision` is on, the decision is a pure function of the
stored review: every finding carries a severity (`BLOCKER`, `MEDIUM`, `LOW`), the
application counts the persisted active findings, and compares each count to the
configured thresholds. There is no decision prompt and nothing to parse out of
the model's text:

- If **all configured thresholds** are satisfied, the bot submits `APPROVE`.
- If **any configured threshold** is exceeded, the bot submits `REQUEST_CHANGES`.
- If **no thresholds** are configured, the bot leaves the review state unchanged
  (`NONE`) while still posting the review text.
- An unset threshold is ignored entirely, so you can enforce only the severities
  that matter to you (for example, only `BLOCKER`).

The model cannot state an approval decision of its own. The meaning of each
severity level (must be fixed before merging / should be addressed / optional)
lives in the `review-upsert-finding` tool schema, so it is part of the tool
contract rather than a free-text prompt; which kinds of problems belong in which
level, and which are worth reporting at all, is up to the review prompt. If the formal
submission is rejected by the Git provider, the bot falls back to posting the
same review as a plain comment, so the findings are never lost.

## The review prompt

The bot's role description is the operator-editable **Review-Agent
System-Prompt** under **System settings → System prompts**. Edit it to steer the
review; the mechanics of *how* the bot explores and records the review are
handled by the software and are not part of this prompt, so editing it can't
break anything.

The role description decides the content and size of the review: how long the
assessment is, how detailed a finding is, whether code is quoted or suggested,
which problems are worth reporting and how they are classified, and whether the
coverage section is filled. The built-in protocol only says what each field is
for and defers to the role description; where the role description says
nothing, the bot keeps the review concise. The seeded role description spells
out a detailed review (a multi-paragraph assessment for substantial changes,
code quotes and code suggestions, severity examples and a coverage statement) —
shorten those lines to get shorter reviews.

## Enabling it

1. Open **System settings → Workflow configurations → Workflows** for the
   relevant configuration.
2. Tick **Agentic PR Review** and adjust its settings if you like.
3. To let the bot approve / request changes, tick **Enable formal review
   decision** and set at least one severity threshold (for example, **Blocker
   findings allowed = 0**). The decision is computed from the reported
   findings, so no prompt is involved.

It only runs for bots that have it explicitly enabled — it never replaces or
duplicates the default **PR Review** workflow.

## See also

- [Feedback on agentic reviews](WORKFLOW_FEEDBACK.md) — how reviewers judge findings, and what the bot stores
- [Lessons for agentic reviews](WORKFLOW_LESSONS.md) — how maintainers turn corrections into versioned guidance, and which lessons a review receives
- [PR Workflows overview](PR_WORKFLOWS.md)
- [PR Review](PR_WORKFLOWS_REVIEW.md) — the simpler, always-on review.
