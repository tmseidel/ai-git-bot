# Issue Agents: Coding and Writer

AI-Git-Bot has two issue-driven agents for administrators to enable on bots:

| Bot type | Best for | Trigger | Result |
|---|---|---|---|
| **Coding bot** | Issues that are ready to implement | Assign the bot to an issue | Feature branch, commit, and pull request |
| **Writer bot** | Vague or incomplete issues | Assign the writer bot to an issue | Clarifying questions or a new improved issue |

Issue agents require issue webhooks and assignment events. They are supported for **Gitea, GitHub, and GitLab**. Bitbucket Cloud and Azure DevOps are PR-review only.

## Choosing the right agent

Use the **coding agent** when the issue already describes a clear implementation, acceptance criteria, and expected tests. It can edit files, run validation, push a branch, and open a PR.

Use the **writer agent** when an issue is ambiguous, contradictory, too broad, or missing testable outcomes. It reads repository and issue context, asks follow-up questions when needed, and creates a linked issue titled `AI Created Issue: <original title>` when the draft is ready.

Writer bots do not mutate repositories. If a coding-agent session already exists for an issue, the writer bot will not start a competing workflow on the same issue.

When the writer is assigned, it also reads the comments already on the issue. Answers to open questions or assumptions in the issue body — for example on an issue the writer drafted earlier — are folded into the new draft instead of being asked again. The bot's own comments are left out, and so are comments from users outside the bot's **User Whitelist** (without a whitelist, every commenter counts). Long discussions are cut to `agent.context.max-issue-comments-chars` (oldest comments first) and single comments to `agent.context.max-single-issue-comment-chars`.

## What operators and users see

```mermaid
flowchart LR
    A[Assign bot to issue] --> B{Bot type}
    B -->|Coding bot| C[Reads context, edits workspace, validates]
    C --> D{Workspace changed?}
    D -->|Yes| E[Pushes branch and opens PR]
    D -->|No, the issue needs no change| F[Posts the answer as an issue comment]
    B -->|Writer bot| G[Reads context and checks issue quality]
    G --> H[Asks author questions or creates improved issue]
```

Both agents post visible progress, error, and completion comments on the issue. Repository context gathering is not posted publicly.

The coding agent reports a run in **one status comment** instead of one comment per step. It posts the comment with the run's first work item (on assignment: *"I've been assigned to this issue"*) and then edits it, so the thread gets no notification per step. The comment shows the state (*Working*, *Completed*, *Failed*), when the run started, the time of the last update and the elapsed time, and an **Activity** list with one timestamped entry (UTC) per round that changes files or runs validation: the model's explanation (cut at 600 characters) and the tools it calls, plus a line for each validation round that passed. Only the latest 40 entries are listed. Validation errors the agent fixes in a later round never appear. When the run ends while validation still fails, the comment shows the errors of the last failing round (the end of the tool output, 2,000 characters at most) under *Validation errors the agent could not fix*. A run started from a comment on the pull request keeps its status comment there; each run (assignment, follow-up, conflict resolution) gets its own. The outcome of the run, such as the link to the new pull request, is still a comment of its own, so the thread is notified once the run is done. Failing to post or edit the status comment never fails the run.

Treat the model's text in those comments as unreviewed output: an answer is published verbatim, so a model that read a file (a `.env`, a config with credentials) can quote it, and any `@name` it writes lands in a public comment. The bot ignores webhook events from its own user (`BotIdentity#triggered`, set by every provider's webhook translator and enforced once in `WebhookEventDispatcher`), so a self-mention cannot make it respond to its own comment.

## How a coding run ends

A coding run ends in exactly one of three ways, and the comment on the issue always says which:

| Outcome | When | What you see |
|---------|------|--------------|
| **Pull request** | the agent changed files and validation passed, or the bot has no validation tools | success comment with the PR link |
| **Answer** (no PR) | the model concluded the issue needs no repository change — a question, an analysis, or an explicitly read-only request | the model's response as a comment (*"I did not make any code changes…"*) plus a note that no pull request was opened; session status `ANSWERED` |
| **Failure** | the agent tried to implement and produced no diff, or the model neither called tools nor answered | *"I was unable to produce a valid implementation…"* |

The answer outcome exists because an issue that needs no code change can never produce a diff. The agent asks the model once to either call tools or answer in plain language, and then acts on that decision instead of retrying. Follow-up comments keep working after an answer — mention the bot again and it can still open a PR.

The answer is the reply that follows that nudge, and the nudge asks for the complete answer to be written out again instead of referring back to an earlier message. A reply that is empty or was cut off at the token limit is not retried: the run publishes the complete reply the model gave *before* the nudge when there was one, and fails otherwise — a truncated sentence is never posted, and neither is a run that never answered at all. A reply that follows a change to the repository (a file write, however small) always fails when it left no diff, because "nothing needed changing" is not a conclusion the agent can verify. Only *file-changing* tools count as such an attempt: a read-only request that runs the build or test suite to report on it ("run the tests and tell me whether they pass") still ends as an answer. The comment names what the agent did, not what the issue needs, because a weak model can talk itself out of the work — watch the outcome instead: `giteabot.agent_sessions{status="answered"}` (see `doc/DEPLOYMENT.md`) climbs when runs start answering instead of working.

## How a writer run ends

A writer run reads repository context, then ends in exactly one of three ways:

| Outcome | When | What you see |
|---------|------|--------------|
| **Improved issue** | the model has enough information | a new issue created from the discussion, linked back in a comment |
| **Clarifying questions** | a fact is missing that only the author can supply | the questions as a comment, and the session stays open for the next reply |
| **More context needed** | the model still asks for repository context after the wrap-up round was offered, or narrates twice instead of answering | *"I need more context before I can continue…"* |

The wrap-up round exists for that last case. A run has `agent.writer.max-tool-rounds`
repository-context rounds (default 5); the round after them is the **wrap-up round** — no tool is
executed any more, every pending call is answered with *"not executed — the writer's
repository-context budget is exhausted for this run"*, and the model is told the budget is spent and
asked for its final answer from what it has already read (a revised issue draft, or the specific
question it could not verify). The round after that is the model's answer, and it keeps its tool
declarations: an empty tool list makes every client fall back to its plain-text message shape, which
cannot carry the tool exchanges that round replays — the calls collapse into a `[called …]`
placeholder, the results into user text, and a turn whose only content was its calls used to arrive
as an empty message, which Anthropic and Gemini reject. A model that keeps calling tools ends on the
*"more context needed"* comment, the same as a model that never answers; the lever for that is
`agent.writer.max-tool-rounds`, not a request without tools. A run that reaches the round cap without any decision — the model narrated twice instead of
answering — now posts the same comment rather than ending silently. Before the wrap-up round existed,
a run whose tool calls arrived at the limit discarded them and ended, throwing away everything the
model had gathered; the output contract now names the limit so the model can spend its rounds
deliberately.

A follow-up comment starts a new run, which replays the previous tool exchanges — the assistant
turns with their calls and the tool results — from the session history, so the model does not read
the same files twice. The replay applies to **every** agent on the loop (the coding agent included),
not just the writer, and a pair is only replayed when it is complete:

- an assistant turn keeps its `tool_calls` only when the tool rows behind it answer *every* announced
  id; a turn whose calls were never answered — what a run that finishes on a tool-call turn leaves
  behind, e.g. the writer's give-up branch — is replayed as plain content, or skipped when it has
  none, because both OpenAI and Anthropic reject an unanswered `tool_calls` message;
- ids are rewritten to the `[a-zA-Z0-9_-]` alphabet every provider accepts, so a session that
  outlives the integration which wrote it (a local model hands out ids like `cat:0`, Anthropic
  rejects them) still replays;
- the `[<id>]` review marker the loop stores with a result is stripped, and orphaned or duplicated
  tool rows are dropped.

Sessions written before that payload was persisted (Flyway `V53`) drop those exchanges on replay
instead and answer from a shorter history.

## Setup

### 1. Create the integrations

In the admin UI, configure:

1. **AI Integration** — provider, model, API URL/key, and tool-calling mode.
2. **Git Integration** — the Git provider credentials used by the bot.
3. **System Prompt** — the prompt set used for reviews and issue-agent workflows.
4. **Bot** — choose **Bot Type**: **Coding bot** or **Writer bot**.

### 2. Configure webhooks

Point your repository webhook at the bot URL shown on the bot edit page and enable the **Issues** event.

- **Gitea:** repository **Settings → Webhooks → Edit → Custom Events → Issues**.
- **GitHub:** repository **Settings → Webhooks → Edit → Let me select individual events → Issues**.
- **GitLab:** enable issue events for the project webhook.

GitHub issue webhooks normally do not include a branch ref. Coding-agent work starts from the repository default branch unless the agent can infer or switch to another branch from available context.

### 3. Grant permissions

| Agent | Required permissions |
|---|---|
| Coding agent | Repository write access to create branches, push commits, and open pull requests; issue write access for progress/error comments |
| Writer agent | Repository read/clone access for context; issue write access to ask questions and create the improved issue |

For public repositories, use the bot form's **User Whitelist** to restrict who can trigger AI-spending interactions.

Without a whitelist, anyone who can comment can steer the coding agent. A comment that mentions the bot, on the issue or on the pull request the agent opened, starts a follow-up run that changes the code and pushes it to the agent's branch, whoever wrote the comment. Review the agent's pull requests before merging them, and set a whitelist wherever untrusted users can comment. See [PR Workflows → Trigger conditions](PR_WORKFLOWS.md#trigger-conditions).

## Configuration reference

Common issue-agent settings can be set as environment variables or Spring properties:

| Environment variable | Property | Default | Applies to | Purpose |
|---|---|---|---|---|
| `AGENT_ENABLED` | `agent.enabled` | `true` | Coding | Global coding-agent feature toggle |
| `AGENT_BRANCH_PREFIX` | `agent.branch-prefix` | `ai-agent/` | Coding | Prefix for created branches |
| `AGENT_ALLOWED_REPOS` | `agent.allowed-repos` | empty = all | Coding | Comma-separated `owner/repo` allow-list |
| `AGENT_MAX_FILES` | `agent.max-files` | `20` | Coding | Maximum files the agent may modify |
| `AGENT_MAX_FILE_CONTENT_CHARS` | `agent.max-file-content-chars` | `100000` | Both | Max file-content characters included in prompts |
| `AGENT_CONTEXT_MAX_TREE_FILES` | `agent.context.max-tree-files` | `500` | Coding | Repository tree entries included in context |
| `AGENT_CONTEXT_MAX_ISSUE_COMMENTS` | `agent.context.max-issue-comments` | `50` | Coding | Issue comments included in context |
| `AGENT_CONTEXT_MAX_ISSUE_COMMENTS_CHARS` | `agent.context.max-issue-comments-chars` | `20000` | Coding | Total issue-comment context budget |
| `AGENT_CONTEXT_MAX_SINGLE_ISSUE_COMMENT_CHARS` | `agent.context.max-single-issue-comment-chars` | `4000` | Coding | Per-comment context budget |
| `AGENT_VALIDATION_ENABLED` | `agent.validation.enabled` | `true` | Coding | Require build/test validation before finishing |
| `AGENT_VALIDATION_TOOL_TIMEOUT_SECONDS` | `agent.validation.tool-timeout-seconds` | `300` | Coding | Timeout for each build/test/validation command, including `execute` scripts |
| `AGENT_VALIDATION_MAX_TOOL_EXECUTIONS` | `agent.validation.max-tool-executions` | `30` | Coding | Maximum rounds per run in which the agent changes files or runs validation; all steps of a task share this limit |
| `AGENT_VALIDATION_ALLOW_YARN_INSTALL` | `agent.validation.allow-yarn-install` | `false` | Coding | Let the `yarn` tool install Yarn Classic through npm when the image has no Corepack or Yarn |
| `AGENT_BUDGET_MAX_ROUNDS` | `agent.budget.max-rounds` | `20` | Both | Maximum agent loop rounds |
| `AGENT_BUDGET_MAX_CONTENT_ROUNDS` | `agent.budget.max-context-rounds` | `10` | Both | Maximum context-only rounds |
| `AGENT_BUDGET_MAX_CONTEXT_TOOL_REQUESTS_PER_ROUND` | `agent.budget.max-context-tool-requests-per-round` | `10` | Coding | Context-tool requests per AI round |
| `AGENT_BUDGET_MAX_TOKENS_PER_CALL` | `agent.budget.max-tokens-per-call` | `16384` | Both | Token budget per AI call |
| `AGENT_BUDGET_MAX_VALIDATION_RETRIES` | `agent.budget.max-validation-retries` | `10` | Coding | AI correction attempts after validation failure |
| `AGENT_BUDGET_MAX_HISTORY_CHARS` | `agent.budget.max-history-chars` | `180000` | Both | Upper limit for the conversation history an agent keeps when it is compacted, in characters. With a small **Context Window (tokens)** on the AI integration, less is kept. |
| `AGENT_BUDGET_MAX_TOOL_RESULT_CHARS` | `agent.budget.max-tool-result-chars` | `8000` | Both | Maximum characters for tool execution results |
| `AGENT_SESSION_COMPACT_THRESHOLD_CHARS` | `agent.session.compact-threshold-chars` | `80000` | Both | Persisted session size that triggers compaction |
| `AGENT_SESSION_COMPACT_KEEP_MESSAGES` | `agent.session.compact-keep-messages` | `8` | Both | Messages retained after a compaction |
| `AGENT_TRIAGE_MAX_TOOL_ROUNDS` | `agent.triage.max-tool-rounds` | `5` | Triage | Context-gathering rounds before a routing decision is required |
| `AGENT_TRIAGE_MAX_INITIAL_TREE_FILES` | `agent.triage.max-initial-tree-files` | `100` | Triage | Repository tree entries in the initial triage prompt |
| `AGENT_WRITER_MAX_TOOL_ROUNDS` | `agent.writer.max-tool-rounds` | `5` | Writer | Repository-context rounds before the wrap-up round requires an answer |

`agent.budget.max-rounds`, `agent.budget.max-tokens-per-call` and `agent.budget.max-history-chars` also apply to every AI PR workflow: agentic review, Full-Stack QA (E2E planner, author and runner), AI unit tests, README sync, i18n coverage and CVE impact. These workflows have no round settings of their own: an agent gets `agent.budget.max-rounds` rounds (agentic review: that many exploration rounds, plus its submission rounds). The one exception is the E2E author, which gets one round per planned journey plus two when the plan has more journeys than `agent.budget.max-rounds`. Every AI call of these workflows passes `agent.budget.max-tokens-per-call`, and their conversation history is compacted once it exceeds `agent.budget.max-history-chars` or no longer fits the **Context Window (tokens)** of the AI integration.

Additional advanced properties include `agent.validation.tool-timeout-seconds`, `agent.validation.available-tools`, `agent.schema.enforce`, and the opt-in `agent.critic.*` settings. Keep defaults unless you are tuning cost, reliability, or the installed toolchain.

Example Docker Compose environment:

```yaml
services:
  app:
    image: tmseidel/ai-git-bot:latest
    environment:
      SPRING_PROFILES_ACTIVE: docker
      DATABASE_URL: jdbc:postgresql://db:5432/giteabot
      DATABASE_USERNAME: giteabot
      DATABASE_PASSWORD: change-me
      APP_ENCRYPTION_KEY: your-secure-encryption-key
      AGENT_BRANCH_PREFIX: "ai-agent/"
      # AGENT_ENABLED: "false"
      # AGENT_ALLOWED_REPOS: "myorg/repo1,myorg/repo2"
```

## Validation and build-tool support

The coding agent can inspect the repository, edit files, and ask to run validation tools that are enabled for the bot. Validation output is visible on the issue when it fails; successful file edits are not posted as public tool logs.

The default validation tool allow-list includes Maven, Gradle, npm, Yarn, Go, Cargo/Rust, Python/pip, Make, gcc/g++, Ruby/Bundler, and .NET. The application Docker image is expected to contain those tools. If your image does not, adjust `agent.validation.available-tools` and the bot's **Tool Configuration** so the model only sees commands that can run.

`npm` and `yarn` are separate tools. The tool layer detects the checkout's package manager (`packageManager` in `package.json`, `yarn.lock`, a committed `yarnPath`, `package-lock.json`) and refuses `npm` in a Yarn-managed repository, so it cannot ignore `yarn.lock` or create a `package-lock.json`; symmetrically it refuses `yarn` in an npm-managed or unmarked workspace, where it would create a `yarn.lock`. `yarn` activates the version the project pins through Corepack (or runs a committed release); Yarn Classic may be installed through npm only when `agent.validation.allow-yarn-install=true`. See [Coding Agent → Yarn projects](CODING_AGENT.md#yarn-projects-yarn).

**Repositories without a build or tests:** give the bot a **Tool Configuration** without validation tools. The agent then finishes without a validation, and the status comment says *"Not validated: this bot has no validation tools"*. With at least one validation tool, the changes must pass validation; the model cannot switch that off.

`python3` and `ruby` refuse inline code (`python3 -c`, `ruby -e`) as validation, because its result says nothing about the project. Running a file or a module (`python3 -m pytest`) works. For inline code there is the separate `execute-code` tool.

Repositories without a conventional build command — documentation-only, CI/CD and infrastructure repositories — can use the **`execute`** validation tool instead. Once it is enabled in the bot's **Tool Configuration**, the agent runs a script committed inside the checkout, addressed by its repository-relative path (`execute scripts/validate.sh`). Exit code `0` means validation passed; any non-zero exit code fails validation and returns the script's stdout/stderr to the model. The path is resolved against the workspace, so absolute paths, `..` traversal and symlinked directories are rejected, the script is executed directly rather than through a shell, and it must be committed with the executable bit. The script must also still match the committed version — `execute` refuses a script the run has changed, so the agent cannot edit the script that validates it. `execute` is additive — it never replaces the built-in tooling. See [Coding Agent → Custom validation scripts](CODING_AGENT.md#custom-validation-scripts-execute).

Build/test workflows can auto-detect common project types from files such as `pom.xml`, `build.gradle`, `package.json`, `go.mod`, `Cargo.toml`, `*.csproj`, `Gemfile`, `pyproject.toml`, and `Makefile`. The coding agent still relies on the model to choose an appropriate validation command for the actual change.

## Tool-calling mode

For **AI Integrations**, **Enable native tool calling** is on by default and recommended for frontier models. Turn it off only when a provider/model behaves poorly in agentic workflows; this forces the legacy JSON-in-prompt fallback. llama.cpp always uses legacy mode. **Test connection** on the form checks both the connection and, when native tool calling is on, whether the model actually calls a tool. See [TOOL_CALLING.md](TOOL_CALLING.md) for the troubleshooting playbook.

## Model flavors

An **AI Integration** can carry a **model flavor** that tweaks the provider request without changing the model. The field is only shown when the selected provider offers flavors; today that is the OpenAI integration, which offers **Standard** (no extra request fields) and **No reasoning effort** (sends `reasoning_effort: "none"`). The second flavor exists for reasoning models such as `gpt-6-luna` served through a gateway that injects a default `reasoning_effort`: on `/v1/chat/completions` such models refuse native function tools unless `reasoning_effort` is explicitly `none`. Only use it with models that accept `none`; `gpt-6.2-sol`, for example, supports `low` to `max` only. Keep **Standard** unless the provider reports exactly that `400` error. Unknown or blank flavors degrade to **Standard** and never break a workflow.

Flavors stay a property of the *request shape*, identical for every model of the provider. They deliberately do not encode model-specific reasoning vocabularies — see below.

## chat_template_kwargs

`chat_template_kwargs` is an extension of OpenAI-compatible serving frameworks (vLLM hands the object to the model's Jinja chat template; llama.cpp's server and gateways have equivalents). It is not part of the OpenAI API and not a property of the bot's model abstraction, so it is configured as a **provider-scoped property**, not as an entity column, an admin-form field or a flavor:

    openai.chat-template-kwargs='{"enable_thinking":true,"reasoning_effort":"low"}'
    # env: OPENAI_CHAT_TEMPLATE_KWARGS

`OpenAiProperties` (`config/`) parses it once at startup and fails the start on malformed JSON; `OpenAiProviderMetadata#createClient` hands the parsed map to `OpenAiClient`, which writes it into every request body. Blank means "send nothing", so the server's own `--default-chat-template-kwargs` apply.

The value is opaque on purpose, because the vocabulary belongs to the served model's template and differs per family — a JSON object keeps all of these expressible without touching this codebase:

| Template | Value type | Example |
|---|---|---|
| Qwen-style | string effort | `{"enable_thinking": true, "reasoning_effort": "low"}` |
| numeric-effort templates | number | `{"reasoning_effort": 2}` |
| boolean-only templates | boolean | `{"enable_thinking": false}` |
| nested switches | object | `{"thinking": {"budget": 1024}}` |

JSON types survive end to end (a template expecting `2` receives a number, not `"2"`). A wrong *value* can only be judged by the template: vLLM answers `400 Unexpected reasoning effort ...` and names the accepted set (Qwen templates accept `xhigh`, `medium`, `low`). The request-side override wins over the server default because vLLM merges `--default-chat-template-kwargs` underneath the request's object.

Because the setting is global to the provider, one endpoint can keep serving a full-effort code agent for interactive clients while this bot's reviews run at the level configured here.

## Prompt caching

For Anthropic **AI Integrations**, **Enable prompt caching** is on by default. Agentic loops re-send the whole prompt prefix (system prompt, diff, previous tool results) on every round; caching marks breakpoints so repeated prefixes are billed as cache reads at roughly 1/10 of the input price, cutting review cost to a fraction. The Workflow runs page records the raw provider figures — input tokens are the total processed (uncached + cache write + cache read, matching the Anthropic console) with separate **Cache write** / **Cache read** figures and a cache hit rate per run and per AI interaction, so cache hits are directly visible. Other providers ignore the switch and record zeros in the cache columns.

## Security considerations

- **No auto-merge:** the coding agent opens a PR; humans still review and merge.
- **Repository allow-list:** use `agent.allowed-repos` for coding-agent scope control.
- **Bot/user permissions:** give the bot only the repository and issue permissions required for its role.
- **Tool whitelist:** use **Tool Configuration** to limit built-in tools exposed to a bot.
- **MCP whitelist:** if MCP is configured, only selected MCP tools are exposed.
- **Path safety:** file operations are constrained to the cloned workspace.
- **Prompt injection:** prompts include guardrails, but all generated changes should be reviewed.
- **Writer isolation:** writer bots are read-only for repository content.

## Limitations

- Large repositories or long issue discussions may exceed the model context window; the bot sends bounded context.
- Coding works best for focused issues. Broad refactors and multi-system changes may be incomplete.
- Validation can retry only within configured budgets. If retries are exhausted, the bot reports the failure instead of silently continuing. If the last validation passed and nothing changed since, the coding agent still opens the pull request, but with `Refs #…` instead of `Fixes #…` and a note that steps may be missing.
- The coding agent can edit dependency files, but it cannot guarantee external package availability or credentials.
- Writer sessions that need missing business context wait for an answer. Any user on the bot's **User Whitelist** may answer — not only the issue author, which matters on an issue the writer created itself, whose author is the bot. Without a whitelist, every user may answer; the bot's own comments never count.

## Ollama Limitations

Ollama and other local LLMs have limited support for coding and writer agents. The bot enables Ollama JSON mode for structured agent output, but small or heavily quantized models may still produce malformed plans, skip validation, fabricate paths, or ask low-quality writer questions.

Recommended starting points:

| Use case | Recommendation |
|---|---|
| Production coding/writer agents | Anthropic Claude or OpenAI GPT-4/5 class models |
| Local experimentation | Ollama with larger coder models, ideally 32B+ parameters |
| Basic PR review comments | Smaller local models may be acceptable |

Larger Ollama models such as `qwen2.5-coder:32b`, `deepseek-coder:33b`, or `codellama:70b` have the best chance, but cloud providers remain more reliable for production agent work. For smaller local models, keep bots review-only (no Coding Agent issue workflow) and avoid assigning writer bots until you have tested structured output quality.

## Error handling

- Unhandled failures produce a visible issue comment and the workspace is cleaned up.
- Malformed AI responses are retried with feedback about the expected structure.
- Failed file edits or validation commands are returned to the model so it can try again within the configured budget.
- A user can often resume a stuck session by commenting `try again`, `please retry`, or `redo`.

## Branch naming

Coding-agent branches use:

```text
{agent.branch-prefix}issue-{issue-number}
```

For example: `ai-agent/issue-42`. Writer agents do not create branches.
