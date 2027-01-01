# Deployment

This guide covers deploying the AI-Git-Bot Gateway using Docker Compose, on 
Kubernetes, and on OpenShift.

## Prerequisites

- **Docker** and **Docker Compose** installed on an `amd64` (x86-64) or
  `arm64` (aarch64) host — see [Architectures](#architectures)
- A **Git hosting platform** configured:
  - Gitea: See [Gitea Setup](GITEA_SETUP.md)
  - GitHub / GitHub Enterprise: See [GitHub Setup](GITHUB_SETUP.md)
  - GitLab / GitLab CE/EE: See [GitLab Setup](GITLAB_SETUP.md)
  - Bitbucket Cloud: See [Bitbucket Setup](BITBUCKET_SETUP.md)
  - Azure DevOps: See [Azure DevOps Setup](AZURE_DEVOPS_SETUP.md)
- API credentials for your chosen AI provider (Anthropic, OpenAI) or a local Ollama/llama.cpp instance

## Quick Start

```bash
docker compose up --build -d
```

This starts:
- The bot application on port **8080**
- A **PostgreSQL 17** database for configuration and session persistence

Then:
1. Navigate to `http://localhost:8080` to complete initial setup
2. Create your admin account
3. Configure AI and Git integrations via the web UI
4. Create a bot and configure webhooks in your Git provider (Gitea, GitHub, GitLab, Bitbucket, or Azure DevOps)

See the [User Guide](USER_GUIDE.md) for detailed instructions.

## Docker Compose Template

Save the following as `docker-compose.yml`:

```yaml
services:
  app:
    image: tmseidel/ai-git-bot:latest
    # Or build locally:
    # build: .
    ports:
      - "8080:8080"
    environment:
      SPRING_PROFILES_ACTIVE: docker
      DATABASE_URL: jdbc:postgresql://db:5432/giteabot
      DATABASE_USERNAME: giteabot
      DATABASE_PASSWORD: change-me
      APP_ENCRYPTION_KEY: your-secure-encryption-key-here
    depends_on:
      db:
        condition: service_healthy
    restart: unless-stopped

  db:
    image: postgres:17-alpine
    environment:
      POSTGRES_DB: giteabot
      POSTGRES_USER: giteabot
      POSTGRES_PASSWORD: change-me
    volumes:
      - pgdata:/var/lib/postgresql/data
    healthcheck:
      test: ["CMD-SHELL", "pg_isready -U giteabot"]
      interval: 5s
      timeout: 5s
      retries: 5
    restart: unless-stopped

volumes:
  pgdata:
```

> **Note:** Replace placeholders with your actual values. For sensitive values, consider using a `.env` file or Docker secrets.

## Environment Variables

### Security (Recommended)

| Variable | Description |
|----------|-------------|
| `APP_ENCRYPTION_KEY` | Encryption key for sensitive data (API keys, tokens, SSH private keys). Without it, other credentials are stored in plain text and SSH private keys are rejected. |

### Required

| Variable | Description |
|----------|-------------|
| `DATABASE_URL` | JDBC connection URL (default: `jdbc:postgresql://db:5432/giteabot`) |
| `DATABASE_USERNAME` | Database username (default: `giteabot`) |
| `DATABASE_PASSWORD` | Database password |

### Configuration Document (Optional)

Back an instance from a configuration document instead of clicking through the admin UI.
The generator on [gitbot.eu/trial](https://gitbot.eu/trial) writes one, together with a
compose file that sets these variables. A complete reference — every editable property of
every entity — is in
[`doc/examples/full-configuration`](examples/full-configuration/docker-compose.yml).

| Variable | Description |
|----------|-------------|
| `APP_CONFIG_JSON` | The document itself, inline (a YAML literal block in a compose file). |
| `APP_CONFIG_FILE` | Path to the document. Wins over `APP_CONFIG_JSON` when both are set. |

Without either variable the application behaves exactly as before: the administrator account,
the AI and Git integrations and the bot are created in the admin UI, and no banner appears.
With a document, these rules apply:

- The import runs **only while no admin user exists**, i.e. only into an empty database.
  On an in-memory database (`jdbc:h2:mem:…`) that is every start; on a persistent database
  it is the first start of an empty volume and never again. A restart therefore cannot
  overwrite changes made in the UI.
- The document is the entity model — one array per configuration table, entities with
  their own field names, `@ManyToOne` references as `{"name": …}`. Unknown keys are
  ignored, so an older image tolerates a newer generator.
- A row the document declares **overrides** the seeded row of the same name, field by
  field: omitted values keep their stored value, and a declared `selectedTools` /
  `selectedWorkflows` list replaces the existing selection. The import only runs on an
  empty database, so the only rows it can meet are Flyway seeds — operator-created data is
  never modified. The `defaultEntry` flag is never taken from a document.
- The default tool configuration is extended at startup with every built-in tool the running
  build ships, **except** `execute-code` (see `DefaultToolSetInitializer`, and
  `BotToolConfigurationService.OPT_IN_TOOLS` for the list). Neither the migrations nor the
  startup extension put it in the Default row: that row cannot be edited afterwards, so a
  code-execution tool in it would be permanent and opt-out for every bot that never attached a
  tool configuration of its own. A bot gets it only from a configuration that selects it.
  Instances upgraded from an older image gain the other new tools on the next start;
  `execute-code` is never among them.
- At least one `adminUsers` entry needs both a `username` and a `password` — a literal or a
  [secret reference](SECRET_REFERENCES.md) that resolves to one. The password is hashed after
  resolution. A document without such an entry is refused before the first row is written:
  nothing is imported and the instance starts unconfigured, ready for `/setup`. The alternative
  would be worse — the importer only runs while no admin user exists, so a document that creates
  none would be applied again on every start, merged over its own previous import, and `/setup`
  would stay claimable on a persistent instance. Exported documents carry no password by
  design, so an export needs one added before it can serve as a document. Any further
  passwordless entry is skipped with a warning.
- Credentials may be literal plaintext or a [secret reference](SECRET_REFERENCES.md#bootstrap-configuration-resolved-on-import).
  References are resolved once on import, and an unresolved, empty or invalid one fails the
  whole import. The linked section describes how each credential is stored and how an MCP
  credential keeps resolving at request time.
  Remove `APP_CONFIG_JSON` / `APP_CONFIG_FILE` after the first start when the document
  contains literal credentials; a document whose credentials are all references still needs
  its whitelisted secret values whenever it is imported again.
- `workflowConfigurations[*].selectedWorkflows[*].workflowKey` is validated against the
  registered workflows of that kind; an unknown key fails the import instead of silently
  disabling a workflow.
- `eventHookEndpoints[*].bot` scopes an endpoint to one bot and is written as a reference,
  `{"name": "demo-bot"}`; a name the document does not declare fails the import. Leaving it
  out means the endpoint receives every bot's events (`repoOwner` / `repoName` narrow it
  further). The internal id never appears in the document, and an exported endpoint carries its
  bot by name so a re-import keeps the scope instead of widening it.
- `GET /config/export` (authenticated, admin UI session) returns the running instance in
  the same shape. The same download is a button in the admin UI under **System settings →
  General application settings**, so it is always reachable — not only through the banner.
  A secret reference stored in a credential, such as an MCP token that resolves at request
  time, is exported escaped (`$${env:NAME}`), so an import stores the same reference again.
  The response carries every decrypted credential, so it is sent with `Cache-Control:
  no-store` and every fetch is logged with the account that asked for it.

A failure is logged at ERROR and never aborts the container: the instance starts
unconfigured and `/setup` remains available. The import runs before the servlet container
binds its port, so `/setup` cannot be reached while a document is being applied — on a public
trial instance that would otherwise let a visitor create a competing administrator account.
The admin UI shows a banner stating whether the document is applied on every start (in-memory
database), was applied once (persistent), is present but ignored because the database already
has data, or was present and could not be imported (the log names the cause; `/setup` finishes
the job).

### Secret References (Optional)

Configuration fields that support [secret references](SECRET_REFERENCES.md) can pull values from the environment with `${env:NAME}`, or from a file with `${file:/path}`, instead of holding the credential itself. MCP configuration resolves them at request time; the bootstrap configuration resolves them once on import. Only explicitly whitelisted variables and directories are readable:

| Variable | Default | Description |
|----------|---------|-------------|
| `GITEABOT_SECRET_ENV_WHITELIST` | _(empty)_ | Comma-separated names of environment variables that `${env:NAME}` references may read, e.g. `MY_API_TOKEN,CI_DEPLOY_KEY`. Names are matched verbatim (case-sensitive). Empty means no environment variable is readable. |
| `GITEABOT_SECRET_FILE_WHITELISTED_PATHS` | _(empty)_ | Comma-separated absolute paths of directories whose files `${file:/path}` references may read, e.g. `/run/secrets`. Subdirectories are included. Empty means no file is readable. |

Whitelisting a name only permits it to be read — the variable itself still has to reach the process. In Docker, add it to the service's `environment:` block next to `GITEABOT_SECRET_ENV_WHITELIST`; Compose does not forward arbitrary host variables into the container.

> **The application refuses to start** if the whitelist names a variable it reads for its own configuration (`GITEABOT_*`, `SPRING_*`, `DATABASE_*`, `APP_ENCRYPTION_KEY`). See [Reserved names](SECRET_REFERENCES.md#reserved-names).
>
> Likewise, it refuses to start if `GITEABOT_SECRET_FILE_WHITELISTED_PATHS` lists a location that is never readable, such as `/proc`, the temporary directory or the bot's own home and working directories. See [Locations that are never readable](SECRET_REFERENCES.md#locations-that-are-never-readable).

See [Secret References](SECRET_REFERENCES.md) for the syntax, resolution behavior and the available secret sources.

### Agent Configuration (Optional)

The **coding agent** is enabled per coding bot via the web UI. Writer workflows are selected separately by choosing **Bot Type = Writer bot**. These environment variables configure global coding-agent behavior:

| Variable | Default | Description |
|----------|---------|-------------|
| `AGENT_ENABLED` | `true` | Enable/disable the coding agent globally. |
| `AGENT_MAX_FILES` | `20` | Maximum files the agent can modify per issue. |
| `AGENT_BRANCH_PREFIX` | `ai-agent/` | Prefix for branches created by the agent. |
| `AGENT_MAX_FILE_CONTENT_CHARS` | `100000` | Maximum characters of file content included in prompts. Reduce for local models with smaller context windows. |
| `AGENT_VALIDATION_ENABLED` | `true` | Enable syntax validation before commit. |
| `AGENT_BUDGET_MAX_CONTENT_ROUNDS` | `10` | Maximum context rounds before the agent stops. |
| `AGENT_BUDGET_MAX_ROUNDS` | `20` | Maximum total rounds before the agent stops. |
| `AGENT_BUDGET_MAX_CONTEXT_TOOL_REQUESTS_PER_ROUND` | `10` | Maximum context tool requests per round. |
| `AGENT_BUDGET_MAX_TOKENS_PER_CALL` | `16384` | Maximum tokens per AI call. |
| `AGENT_BUDGET_MAX_VALIDATION_RETRIES` | `10` | Maximum iterations for error correction. |
| `AGENT_BUDGET_MAX_HISTORY_CHARS` | `180000` | Upper limit for the conversation history an agent keeps when it is compacted, in characters. With a small **Context Window (tokens)** on the AI integration, less is kept. |
| `AGENT_BUDGET_MAX_TOOL_RESULT_CHARS` | `8000` | Maximum characters of tool results kept in context. |

`AGENT_BUDGET_MAX_ROUNDS`, `AGENT_BUDGET_MAX_TOKENS_PER_CALL` and `AGENT_BUDGET_MAX_HISTORY_CHARS` also apply to the AI PR workflows: agentic review, Full-Stack QA (E2E), AI unit tests, README sync, i18n coverage and CVE impact. These workflows have no round settings of their own; only an E2E test plan with more journeys than `AGENT_BUDGET_MAX_ROUNDS` gives its author more rounds. The writer and issue triage take their round caps from `AGENT_WRITER_MAX_TOOL_ROUNDS` and `AGENT_TRIAGE_MAX_TOOL_ROUNDS` instead. See [AGENT.md](AGENT.md#configuration-reference).

### Agent Context (Optional)

These variables control how much repository and issue context is sent to the agent:

| Variable | Default | Description |
|----------|---------|-------------|
| `AGENT_CONTEXT_MAX_TREE_FILES` | `500` | Maximum repository tree files included in agent context. |
| `AGENT_CONTEXT_MAX_ISSUE_COMMENTS` | `50` | Maximum issue comments included in agent context. |
| `AGENT_CONTEXT_MAX_ISSUE_COMMENTS_CHARS` | `20000` | Maximum total characters of issue comments. |
| `AGENT_CONTEXT_MAX_SINGLE_ISSUE_COMMENT_CHARS` | `4000` | Maximum characters per individual issue comment. |
| `AGENT_TRIAGE_MAX_TOOL_ROUNDS` | `5` | Maximum tool rounds for issue triage. |
| `AGENT_TRIAGE_MAX_INITIAL_TREE_FILES` | `100` | Maximum initial tree files fetched during triage. |

See [Agent Documentation](AGENT.md) for full details.

### File Transfer (Optional)

Allowlists and limits of the opt-in `download-file` and `upload-file` agent tools. They are global; whether a bot may use the tools is decided by selecting them in its tool configuration. An empty host allowlist disables the tool, and `upload-file` also stays disabled until `AGENT_FILE_TRANSFER_UPLOAD_ALLOWED_PATHS` is set. List values are comma-separated. Timeouts reuse `AGENT_VALIDATION_TOOL_TIMEOUT_SECONDS`.

| Variable | Default | Description |
|----------|---------|-------------|
| `AGENT_FILE_TRANSFER_DOWNLOAD_ALLOWED_HOSTS` |  | Hosts `download-file` may fetch from: exact host (`files.example.com`) or suffix wildcard (`*.example.com`, any subdomain). Empty disables the tool. |
| `AGENT_FILE_TRANSFER_DOWNLOAD_ALLOWED_PATHS` | `**` | Repository-relative globs a download may be written to (e.g. `assets/**`). |
| `AGENT_FILE_TRANSFER_DOWNLOAD_MAX_FILE_SIZE` | `25MB` | Largest file a download may produce; enforced while streaming. |
| `AGENT_FILE_TRANSFER_DOWNLOAD_ALLOWED_CONTENT_TYPES` |  | MIME types a download may have, detected from the file's bytes (e.g. `image/png,image/jpeg`). Empty accepts any type. |
| `AGENT_FILE_TRANSFER_UPLOAD_ALLOWED_HOSTS` |  | Hosts `upload-file` may send to; same pattern syntax. Empty disables the tool. |
| `AGENT_FILE_TRANSFER_UPLOAD_ALLOWED_PATHS` |  | Repository-relative globs of files that may be uploaded (e.g. `inputs/**`). Empty disables the tool; there is deliberately no default. |
| `AGENT_FILE_TRANSFER_UPLOAD_MAX_FILE_SIZE` | `25MB` | Largest file that may be uploaded. |
| `AGENT_FILE_TRANSFER_MAX_REDIRECTS` | `3` | Redirects one transfer may follow; every hop is checked like the first URL. |
| `AGENT_FILE_TRANSFER_ALLOW_PRIVATE_ADDRESSES` | `false` | Permit loopback, private, link-local (cloud metadata) and other internal addresses. Leave `false` in production. |

See [Binary Assets](FILE_TRANSFER.md) for the security model and the `Asset-Source` commit trailers.

### Workspaces (Optional)

| Variable | Default | Description |
|----------|---------|-------------|
| `GITEABOT_WORKSPACES_DIR` |  | Optional host-visible root for private agent workspace parents. |
| `GITEABOT_WORKSPACES_CLONE_TIMEOUT_SECONDS` | `300` | Budget (seconds) for one clone, PR-head fetch or checkout while preparing an agent workspace. Raise it for very large repositories: a shallow clone of a repo with tens of thousands of files can take minutes on a slow link, and an exhausted budget surfaces as a skipped workflow. |

### Git Integrations (Optional)

| Variable | Default | Description |
|----------|---------|-------------|
| `GITEABOT_GIT_USER_CACHE_TTL` | `PT5M` | How long the account a Git integration's token authenticates as is cached. The bot commits under that account's display name and e-mail, so a change to either on the provider takes effect after at most this long. Accepts an ISO-8601 duration (`PT5M`) or a simple form such as `5m` or `30s`. |

### Review Context (Optional)

These variables control how much context is sent to the AI alongside the diff:

| Variable | Default | Description |
|----------|---------|-------------|
| `REVIEW_MAX_FILE_CONTENT_CHARS` | `30000` | Maximum file content chars sent alongside the diff. |
| `REVIEW_MAX_SINGLE_FILE_CHARS` | `10000` | Maximum chars per single file in review context. |
| `REVIEW_MAX_TREE_FILES` | `500` | Maximum repository tree files included in review context. |
| `REVIEW_MAX_COMMIT_MESSAGES` | `50` | Maximum commit messages included in review context. |

### Review Diff Chunking (Optional)

These variables control how the PR diff is split for review:

| Variable | Default | Description |
|----------|---------|-------------|
| `REVIEW_CHUNKING_MAX_DIFF_CHARS_PER_CHUNK` | `120000` | Maximum diff chars per review chunk. |
| `REVIEW_COMMENT_FOOTER` | `*Agentic review by [AI Git Bot](https://gitbot.eu)*` | Footer of every published agentic-review comment (Markdown). Empty publishes reviews without a footer. |
| `REVIEW_COMMENT_CLARIFICATION_FOOTER` | `*Agentic review follow-up by [AI Git Bot](https://gitbot.eu)*` | Footer of the answer to a follow-up question (Markdown). Empty publishes the answer without one. |
| `REVIEW_CHUNKING_MAX_DIFF_CHUNKS` | `8` | Maximum number of diff chunks. |
| `REVIEW_CHUNKING_RETRY_TRUNCATED_CHUNK_CHARS` | `60000` | Diff chunk size when retrying a truncated chunk. |

### Prompts (Optional)

| Variable | Default | Description |
|----------|---------|-------------|
| `PROMPTS_DIR` | `prompts` | Directory containing prompt files. The Docker profile overrides this to `/app/prompts`. |
| `PROMPTS_DEFAULT_FILE` | `default.md` | Default system prompt file. |
| `PROMPTS_AGENT_FILE` | `agent.md` | Coding agent prompt file. |
| `PROMPTS_LOCAL_LLM_FILE` | `local-llm.md` | Local LLM prompt file. |

### AI Usage Audit (Optional)

These variables control the optional raw request/response payload capture on the Workflow runs page:

| Variable | Default | Description |
|----------|---------|-------------|
| `AI_USAGE_RAW_PAYLOADS_ENABLED` | `false` | Set to `true` to store raw AI request/response JSON in the audit log and show **Raw request / response** in the details of an AI interaction on the Workflow runs page. |
| `AI_USAGE_MAX_RAW_PAYLOAD_LENGTH` | `65535` | Maximum characters stored per raw payload. Longer payloads are truncated to this length. `0` stores payloads in full. Agent runs send the whole conversation with every request, so full payloads grow the database quickly. |

Workflow runs are never deleted automatically; the only cleanup is **Clear all** on the Workflow runs page. With `AI_USAGE_MAX_RAW_PAYLOAD_LENGTH=0`, clear the log regularly (the bot logs a warning at startup when this combination is set), or keep a limit and raise it only while you investigate a run.

### Anthropic Extended Thinking (Optional)

With the Anthropic provider, the model can interleave its own reasoning with the
visible review text. Because that narration is part of the assistant message, it
ends up verbatim in the posted review comment. Enabling adaptive extended
thinking moves the reasoning into dedicated `thinking` content blocks that the
client discards, so only the review itself is published. Opt-in and disabled by
default; requires a Claude 5.x model (`claude-fable-5`, `claude-opus-5`,
`claude-sonnet-5`).

| Variable | Default | Description |
|----------|---------|-------------|
| `ANTHROPIC_EXTENDED_THINKING_ENABLED` | `false` | Set to `true` to enable adaptive extended thinking for the Anthropic provider. |
| `ANTHROPIC_EXTENDED_THINKING_EFFORT` | `high` | How often and how deeply the model thinks: `low`, `medium`, `high`, `xhigh`, or `max`. Higher efforts need larger max tokens. |

### OpenAI-compatible request switches (Optional)

| Variable | Default | Description |
|----------|---------|-------------|
| `OPENAI_CHAT_TEMPLATE_KWARGS` |  | JSON object forwarded verbatim as `chat_template_kwargs` on every request of the **openai** provider (vLLM, llama.cpp's server, gateways). The server hands it to the model's chat template, so it overrides that server's own `--default-chat-template-kwargs` for this bot only. Keys and value types belong to the served model's template, e.g. `{"enable_thinking": true, "reasoning_effort": "low"}` (Qwen-style string effort), `{"reasoning_effort": 2}` (numeric effort) or `{"enable_thinking": false}`. Blank sends nothing and keeps the server default; malformed JSON fails at startup. |

### Security / Web UI Login (Optional)

| Variable | Default | Description |
|----------|---------|-------------|
| `GITEABOT_SECURITY_LOGIN_METHOD` | `native` | Authentication method: `native` (database-backed login form) or `oauth` (OAuth 2.0 / OIDC). |
| `GITEABOT_SECURITY_REMEMBER_ME_VALIDITY` | `14d` | Lifetime of a **Remember me** login on the native login form (Spring `Duration`, e.g. `7d`). |
| `GITEABOT_SECURITY_REMEMBER_ME_KEY` | *(random)* | Signing key for remember-me tokens; must be identical on all instances sharing one database. |
| `GITEABOT_SECURITY_OAUTH_CLIENT_ID` |  | OAuth client ID. |
| `GITEABOT_SECURITY_OAUTH_CLIENT_SECRET` |  | OAuth client secret. |
| `GITEABOT_SECURITY_OAUTH_ISSUER_URI` |  | OIDC issuer URI. When set, Spring Security discovers endpoints automatically. |
| `GITEABOT_SECURITY_OAUTH_AUTHORIZATION_URI` |  | OAuth authorization endpoint (only needed without issuer discovery). |
| `GITEABOT_SECURITY_OAUTH_TOKEN_URI` |  | OAuth token endpoint (only needed without issuer discovery). |
| `GITEABOT_SECURITY_OAUTH_USER_INFO_URI` |  | OAuth user-info endpoint (only needed without issuer discovery). |
| `GITEABOT_SECURITY_OAUTH_JWK_SET_URI` |  | JSON Web Key set URI (only needed without issuer discovery). |
| `GITEABOT_SECURITY_OAUTH_USER_NAME_ATTRIBUTE` | `sub` | User name attribute in the OAuth user info response. |
| `GITEABOT_SECURITY_OAUTH_REDIRECT_URI` | `{baseUrl}/login/oauth2/code/giteabot` | OAuth redirect URI registered with the provider. |
| `GITEABOT_SECURITY_OAUTH_SCOPE` | `openid,profile` | OAuth scopes to request. |
| `GITEABOT_SECURITY_OAUTH_DEBUG_LOGGING_ENABLED` | `false` | Enable redacted OAuth request/response logging at DEBUG. |
| `GITEABOT_SECURITY_OAUTH_DEBUG_LOGGING_MAX_BODY_LENGTH` | `16384` | Maximum body length for OAuth debug logs. |
| `GITEABOT_SECURITY_AUTO_LOGIN_ENABLED` | `false` | Enable auto-login (e2e/preview environments only — never enable in production). |
| `GITEABOT_SECURITY_AUTO_LOGIN_USERNAME` | `admin` | Auto-login username. |
| `GITEABOT_SECURITY_AUTO_LOGIN_PASSWORD` | `admin` | Auto-login password. |

### Public URL (Optional)

| Variable | Default | Description |
|----------|---------|-------------|
| `APP_PUBLIC_URL` | *(none)*; `http://localhost:8080` in the bundled `docker-compose.yml` | Public base URL of the bot, used for example as a callback URL for CI deployment workflows. Required for deployment targets that report back to the bot. Must start with `http://` or `https://`, otherwise the bot does not start. |

### Database and Migrations (Optional)

| Variable | Default | Description |
|----------|---------|-------------|
| `DATABASE_DRIVER` | `org.h2.Driver` | JDBC driver class. The Docker profile sets PostgreSQL automatically. |
| `JPA_DDL_AUTO` | `validate` | Hibernate DDL auto mode. |
| `FLYWAY_ENABLED` | `true` | Enable Flyway database migrations. |

#### OpenRouter settings upgrade (V56)

The H2 and PostgreSQL `V56__openrouter_settings.sql` migrations deliberately use `ADD COLUMN IF NOT EXISTS` to preserve settings when some OpenRouter columns already exist. This supports partial-column upgrades and SQL replay; it does **not** detect or repair schema drift. Flyway checksum validation does not validate existing column definitions.

If these columns were added manually, verify the following definitions on `ai_integrations` before upgrading. All three columns must be **NOT NULL**; reconcile mismatches explicitly after backing up the database rather than relying on the existence guards.

| Column | Type | Default |
|--------|------|---------|
| `openrouter_region` | `VARCHAR(16)` | `'GLOBAL'` |
| `openrouter_data_collection` | `VARCHAR(16)` | `'DENY'` |
| `openrouter_zdr` | `BOOLEAN` | `FALSE` |

### HTTP Client Timeouts and Connections (Optional)

These settings apply to all outbound HTTP clients, including AI providers and Git host APIs:

| Variable | Default | Description |
|----------|---------|-------------|
| `HTTP_CLIENT_CONNECT_TIMEOUT` | `10s` | Outbound HTTP connection timeout. |
| `HTTP_CLIENT_READ_TIMEOUT` | `120s` | Outbound HTTP read timeout. |
| `HTTP_CLIENT_MAX_CONNECTIONS` | `100` | Connections each AI or Git integration may hold open at the same time. Requests beyond that wait for a free connection. Keep it above the AI integrations' [parallel worker limit](USER_GUIDE.md#parallel-worker-limit). |

### Concurrency (Optional)

| Variable | Default | Description |
|----------|---------|-------------|
| `VIRTUAL_THREADS_ENABLED` | `true` | Runs webhook events, scheduled jobs and HTTP requests on virtual threads. `false` falls back to Spring Boot's thread pools, where events beyond the async pool's threads wait in a queue. See [Concurrency](USER_GUIDE.md#concurrency-virtual-threads). |

With virtual threads, every webhook event starts its workflow right away. Unless the AI integrations have a [parallel worker limit](USER_GUIDE.md#parallel-worker-limit) (the default `0` means unlimited), nothing caps how many workflows run at the same time, and a burst of events is held back only by the database connection pool (10 connections by default) and the [`HTTP_CLIENT_MAX_CONNECTIONS`](#http-client-timeouts-and-connections-optional) of each integration. A workflow that waits more than 30 seconds for a database connection fails. Set a parallel worker limit on the AI integrations to keep bursts within what the database and the AI provider can take.

### Audit Retention (Optional)

| Variable | Default | Description |
|----------|---------|-------------|
| `AUDIT_RETENTION` | `P90D` | ISO-8601 duration after which audit events are deleted. |
| `AUDIT_GC_CRON` | `0 23 4 * * *` | Cron expression for the audit retention garbage collector. |

### Agentic Review Feedback and Lessons (Optional)

Instance-wide limits for the learning features of agentic reviews: the evidence snapshot kept when a workflow configuration enables feedback collection, and the curated lessons a review receives when it sets `learningMode` to `CURATED`. Workflow settings cannot raise them.

| Variable | Default | Description |
|----------|---------|-------------|
| `LEARNING_SNAPSHOT_MAX_CHARS` | `200000` | Characters kept per review snapshot (the task, diff and prompt a review was produced from). The diff and the system prompt get half each; content beyond that is dropped and the snapshot is marked incomplete, never silently shortened. Values below `1024` are raised to `1024`. |
| `LEARNING_SNAPSHOT_RETENTION_DAYS` | `90` | Days review snapshots are kept (minimum `1`). Only the bulky snapshot expires; reviews, findings, feedback and lessons are kept. |
| `LEARNING_SNAPSHOT_GC_CRON` | `0 53 3 * * *` | Cron expression for the snapshot garbage collector. |
| `LEARNING_LESSON_RECHECK_DAYS` | `180` | Days after which a lesson revision is due for a maintainer's recheck (minimum `1`). The date is set when a revision is written, so a change applies to new revisions only. An active lesson past its recheck date is no longer supplied to reviews until it is revised. |
| `LEARNING_CONTEXT_MAX_LESSONS` | `5` | Maximum number of lessons supplied to one agentic review or follow-up. Values above `20` are capped at `20`; `0` supplies none. |
| `LEARNING_CONTEXT_MAX_TOKENS` | `1000` | Token allowance (estimated at 4 characters per token) for the guidance block of one review. It never exceeds a twentieth of the AI integration's context window, and values above `8000` are capped at `8000`. A lesson that does not fit is left out whole, never shortened. |

See [Lessons for agentic reviews](WORKFLOW_LESSONS.md#what-a-review-receives) for how lessons are selected.

### Review quality (Optional)

Settings of the admin panel's [Review quality page](USER_GUIDE.md#review-quality). The cost assumptions are edited on the page itself; token prices are set per AI integration.

| Variable | Default | Description |
|----------|---------|-------------|
| `REVIEW_QUALITY_AUTHOR_METRICS` | `false` | Show figures per pull-request author on the **Authors** tab. Meant for coaching and onboarding; the table is sorted by name and never ranked. |
| `REVIEW_QUALITY_MIN_SAMPLE` | `10` | Smallest number of items a rate is computed from; below it the page shows "–". Values below `1` are raised to `1`, values above `1000` capped at `1000`. |
| `REVIEW_QUALITY_AUTHOR_MIN_PRS` | `5` | Authors with fewer reviewed pull requests in the period are grouped as *others* (minimum `1`). |

## Configuration via Web UI

All AI provider and Git configuration is managed through the web interface:

1. **AI Integrations**: Create connections to AI providers (Anthropic, OpenAI, Ollama, llama.cpp)
   - Provider-specific default API URLs are pre-filled
   - Suggested models are available via dropdown
   - API keys are encrypted at rest when `APP_ENCRYPTION_KEY` is configured

2. **Git Integrations**: Create connections to Git hosting platforms
   - **Gitea**: Self-hosted Gitea instances — see [Gitea Setup](GITEA_SETUP.md)
   - **GitHub**: github.com or GitHub Enterprise Server — see [GitHub Setup](GITHUB_SETUP.md)
   - **GitLab**: gitlab.com or self-managed GitLab — see [GitLab Setup](GITLAB_SETUP.md)
   - **Bitbucket Cloud**: bitbucket.org — see [Bitbucket Setup](BITBUCKET_SETUP.md)
   - **Azure DevOps**: dev.azure.com or Azure DevOps Server (collection in the URL is optional) — see [Azure DevOps Setup](AZURE_DEVOPS_SETUP.md)
   - Tokens are encrypted at rest when `APP_ENCRYPTION_KEY` is configured

3. **Bots**: Create bots that combine an AI integration with a Git integration
   - Each bot gets a unique webhook URL
   - Select a system prompt entry per bot
   - Enable/disable coding-agent issue implementation per coding bot
   - Choose **Writer bot** when you want issue drafting instead of code changes
   - Set a **User Whitelist** on every bot that serves public repositories. With the whitelist left blank, anyone who can open a pull request or comment can make the bot spend AI tokens (PR reviews, `@`-mentions, "review again" requests, inline comments, slash commands) and direct the coding agent on the pull requests it opened — see [Per-Bot User Whitelist](USER_GUIDE.md#per-bot-user-whitelist-token-spend-guard)

## System Prompts

System prompts are stored in the database and managed in **System settings → System prompts**. On migration, Flyway creates a default prompt entry from the bundled prompt files and assigns it to all existing bots. The migration removes the legacy per-bot prompt column; copy any custom per-bot prompt text before upgrading if you need to recreate it as a reusable system prompt entry.

When upgrading to the version that adds .NET validation support, Flyway overwrites the **Default** coding-agent system prompt so it includes `.sln` / `.csproj` detection and `dotnet build` / `dotnet test` guidance. Back up changes made directly to the **Default** prompt before upgrading, or clone it to a custom prompt entry and assign that entry to your bots.

The `prompts/` directory is still copied into the image as the source for default prompt content:

```yaml
volumes:
  - ./prompts:/app/prompts:ro
```

After upgrade, edit or clone prompt entries in the UI instead of editing bot prompt text directly.

## Dockerfile Details

The Dockerfile uses a **multi-stage build**:

1. **Build stage** (`eclipse-temurin:25-jdk-alpine`): Compiles the application with Maven
2. **Runtime stage** (`eclipse-temurin:25-jdk-noble`): Runs the JAR as a non-root user;
   the full JDK (not the JRE) because the agents compile and test Java projects in it

Key features:
- Maven dependency layer caching for fast rebuilds
- Non-root `appuser` for security
- A pool of lower-privileged accounts (`execute-code-10001` … `10016`) the
  `execute-code` program runs as — one per execution, so it can read neither
  `appuser`'s files nor the JVM's start-time environment, and cannot reach a
  concurrent run, which one sandbox account for all of them would allow
- No capability on any binary, the `java` binary included
- Health check via `/actuator/health` (interval: 30s, start period: 30s)
- JVM tuning: `UseContainerSupport` and `MaxRAMPercentage=75.0`

The image runs `docker/install-execute-code-sandbox.sh` at build time. It creates
the pool accounts, writes the pool file the JVM allocates slots from
(`/etc/execute-code/sandbox-slots`), and writes a single sudo rule —
`appuser ALL=(execute-code-10001,…) NOPASSWD: ALL`, with no `(root)` and no
`(ALL)` runas, so the service can become a sandbox slot and nothing else —
checked with `visudo` before it is installed. sudo is the only switch that can be
restricted to named targets: a copy of `setpriv` carrying `CAP_SETUID` is one
`--reuid=0` away from root for whoever can exec it, and `appuser` is the account
that runs repository-supplied build scripts and plugins.

Nothing carries a capability, `java` in particular. A binary with file
capabilities runs in secure-execution mode (`AT_SECURE`), where the loader ignores
`$ORIGIN` in `RUNPATH` and `LD_LIBRARY_PATH`, so the JDK launcher stops finding
`libjli.so` and the image does not start. None is needed either: the timeout's
process-group kill cannot reach a program that has a uid of its own — sudo hands it
a pty, hence a session of its own — so the run is stopped the way the rule allows,
as the slot and by uid (`sudo -u <slot> kill -KILL -- -1`).

The pool path and the sudo path are the defaults in `application.properties`
(`agent.code-execution.sandbox-slots` / `-sudo-binary`, overridable through
`AGENT_CODE_EXECUTION_SANDBOX_SLOTS` / `AGENT_CODE_EXECUTION_SUDO` and wired into
`docker-compose.yml`), so the image needs no environment variable to be sandboxed.
A pool that is missing or unusable — no sudo, a slot sudo will not switch to —
makes `execute-code` fail closed rather than running the program as `appuser`; set
`AGENT_CODE_EXECUTION_SANDBOX_SLOTS=` to opt out explicitly instead.

A deployment that hardens its container with `security_opt: no-new-privileges`
stops `execute-code` from working at all: the entire switch is `sudo`, which is a
`setuid` root binary, and `no-new-privileges` makes the kernel refuse to grant it
that privilege, so the invocation fails. The failure is fail-closed — the run
reports a sandbox failure and no program runs — so either drop that flag or leave
`execute-code` unselected on such a deployment. The shipped `docker-compose.yml`
does not set it.

A run outside the image — a local `mvn spring-boot:run`, say — provisions the same
thing with the image's own script:

```bash
sudo ./docker/install-execute-code-sandbox.sh "$(id -un)"
```

It needs `sudo` installed, and the JVM has to be a member of every slot's group,
so start it in a fresh session (`sudo -u`, a new login; a running shell keeps the
groups it started with). The workspace is handed over to the slot with `chgrp`,
which is a membership check for exactly that reason.

### Architectures

The published image is a **multi-arch manifest** covering `linux/amd64` and
`linux/arm64`, so `docker pull` / `docker compose up` selects the right variant
automatically — including on Apple Silicon, AWS Graviton and Raspberry Pi 4/5
(64-bit OS).

Both variants ship the same agent toolchain (JDK/Maven, Node.js 22, Python,
Go, Rust, .NET SDK, C/C++, Ruby, k6, Playwright and Cypress). Two
architecture-specific details are worth knowing:

- **k6** is installed from the Grafana APT repository on `amd64` and from the
  official release tarball on `arm64`, because that repository publishes no
  `arm64` packages. The tarball version is pinned by the `K6_VERSION` build
  argument.
- **Cypress on `arm64`** can only drive its bundled Electron browser; Cypress
  ships no Arm builds of Chrome or Firefox. Playwright runs Chromium on both
  architectures, so E2E workflows that need a real Chromium should use the
  Playwright runner on Arm hosts.

Building the image yourself for a single architecture needs no extra flags.
To build the full manifest locally:

```bash
docker buildx build --platform linux/amd64,linux/arm64 -t ai-git-bot:local .
```

Cross-building `arm64` on an `amd64` host requires QEMU
(`docker run --privileged --rm tonistiigi/binfmt --install arm64`) and is
**slow** — this image compiles and downloads a large toolchain. Prefer building
each architecture on a native host.

## Kubernetes and OpenShift

The image runs on Kubernetes and OpenShift as it is; the bot itself needs no
extra configuration there. Only the `execute-code` tool depends on how the pod
is secured: it runs every program under a separate, unprivileged account and
switches to that account with `sudo` (see [Dockerfile Details](#dockerfile-details)).
The restricted defaults of many clusters forbid exactly that switch.

If the pod is too restricted, every `execute-code` call fails with a sandbox
failure such as:

```
sandbox slot execute-code-10001 cannot be used: sudo: The "no new privileges" flag is set,
which prevents sudo from running as root.
```

No program runs in that case; all other tools keep working. Either give the pod
the settings below, or leave `execute-code` unselected for the bots on that
deployment.

### Pod requirements for `execute-code`

| Setting | Required value | Why |
|---------|----------------|-----|
| User | `runAsUser: 1000`, `runAsGroup: 1000` (the image's `appuser`) | Only `appuser` may switch to the sandbox accounts. A UID assigned by the cluster has no such permission. The image names its user rather than giving a number, so set the number explicitly when `runAsNonRoot: true` is in force. |
| `allowPrivilegeEscalation` | `true` or not set | `false` sets the "no new privileges" flag, which stops `sudo` from working (the error above). |
| Capabilities | Keep `SETUID` and `SETGID` | Without them `sudo` cannot change to the sandbox account. Dropping `ALL` removes them. |

A Deployment that meets them:

```yaml
apiVersion: apps/v1
kind: Deployment
metadata:
  name: ai-git-bot
spec:
  replicas: 1
  selector:
    matchLabels:
      app: ai-git-bot
  template:
    metadata:
      labels:
        app: ai-git-bot
    spec:
      serviceAccountName: ai-git-bot
      hostUsers: false            # optional, see "User namespaces" below
      securityContext:
        runAsNonRoot: true
        runAsUser: 1000
        runAsGroup: 1000
      containers:
        - name: ai-git-bot
          image: tmseidel/ai-git-bot:latest
          ports:
            - containerPort: 8080
          securityContext:
            allowPrivilegeEscalation: true
          # env: the same variables as in the Docker Compose template
```

### User namespaces (recommended)

`sudo` briefly acts as root inside the container while it switches accounts.
With `hostUsers: false` the pod gets its own
[user namespace](https://kubernetes.io/docs/concepts/workloads/pods/user-namespaces/):
the UIDs inside the pod, root included, are mapped to unprivileged UIDs on the
node. A process that escapes the container then has no privileges on the
node, and capabilities granted to the container do not apply to the node.

User namespaces need Kubernetes 1.33 or later (earlier versions only with the
`UserNamespacesSupport` feature gate) and a node runtime and kernel that support
them; check the linked page for the node requirements. They are optional:
`execute-code` works without them.

### OpenShift

OpenShift admits pods through Security Context Constraints (SCCs). The default
`restricted-v2` SCC assigns a random UID, forces
`allowPrivilegeEscalation: false` and drops all capabilities, so it breaks all
three requirements. The built-in `anyuid` SCC allows them. Grant it to the bot's
service account with a RoleBinding in the bot's namespace:

```yaml
apiVersion: rbac.authorization.k8s.io/v1
kind: RoleBinding
metadata:
  name: ai-git-bot-anyuid
  namespace: <bot-namespace>
subjects:
  - kind: ServiceAccount
    name: ai-git-bot
    namespace: <bot-namespace>
roleRef:
  apiGroup: rbac.authorization.k8s.io
  kind: ClusterRole
  name: system:openshift:scc:anyuid
```

or, equivalently, `oc adm policy add-scc-to-user anyuid -z ai-git-bot -n <bot-namespace>`.

`anyuid` would also admit a pod running as root. The `runAsNonRoot` and
`runAsUser: 1000` settings from the Deployment above keep the bot on `appuser`.
Clusters with their own SCC policy may prefer a custom SCC that permits UID
1000, privilege escalation and the `SETUID`/`SETGID` capabilities, and nothing
else; see the
[OpenShift SCC documentation](https://docs.redhat.com/en/documentation/openshift_container_platform/4.12/html/authentication_and_authorization/managing-pod-security-policies).

## Database

- PostgreSQL 17 (Alpine) is included in the Docker Compose setup
- Data is persisted in the `pgdata` Docker volume
- Schema is automatically managed by Hibernate (`ddl-auto=update`)
- The database stores:
  - Admin users
  - AI integrations (API keys are encrypted when `APP_ENCRYPTION_KEY` is configured)
  - Git integrations (tokens are encrypted when `APP_ENCRYPTION_KEY` is configured)
  - Bots
  - Review sessions and conversation history

## Health Check

The bot exposes a health endpoint:

```
GET http://<bot-host>:8080/actuator/health
```

Use this for load balancer health checks or container orchestration.

## Metrics (Prometheus)

The bot exposes a Prometheus-compatible metrics endpoint on the standard Spring Boot Actuator path:

```
GET http://<bot-host>:8080/actuator/prometheus
```

The endpoint is **disabled by default** for operational security. To enable it, set:

```yaml
environment:
  PROMETHEUS_ENABLED: "true"
```

Included metrics:

| Metric | Type | Description |
|--------|------|-------------|
| `giteabot_reviews` | gauge | Total completed reviews |
| `giteabot_findings` | gauge | Total findings posted (v1: one per completed review) |
| `giteabot_ai_usage_input_tokens{integration}` | gauge | Total input tokens per AI integration |
| `giteabot_ai_usage_output_tokens{integration}` | gauge | Total output tokens per AI integration |
| `giteabot_ai_errors` | gauge | Total failed AI calls: the last failed attempt of a round (a failed attempt a retry recovered from does not count) |
| `giteabot_audit_tool_calls` | gauge | Total tool calls recorded in the audit trail |
| `giteabot_agent_sessions{status}` | gauge | Coding-agent sessions per status — terminal statuses (`answered`, `failed`, `completed`, …) only grow, so alert on `answered` to catch runs that answered instead of changing code |
| `prworkflow.run_total` | counter | PR workflow runs by workflow and status |
| `prworkflow.run_duration_seconds` | timer | PR workflow run durations |
| `agent.tool_calls_total{provider}` | counter | Individual tool-call invocations per provider |
| `agent.tool_call.mode_total{mode,provider}` | counter | Tool-call mode distribution |
| `agent.tool_call.latency_seconds` | timer | Tool-call latencies |
| `agent.critic.outcome_total{outcome}` | counter | Critic/reflection outcomes |

Labels are deliberately low-cardinality: `integration`, `provider`, `mode`, and `outcome`. Repository names, PR numbers, session IDs, branch names, and error messages are never used as labels.

### Prometheus scrape configuration example

```yaml
scrape_configs:
  - job_name: 'ai-git-bot'
    static_configs:
      - targets: ['bot-host:8080']
    metrics_path: '/actuator/prometheus'
    scrape_interval: 30s
```

## Software Bill of Materials (SBOM)

Each published image carries signed SBOM attestations (CycloneDX and SPDX) covering the
OS/toolchain packages and the application's Java dependencies. The application SBOM is also
available inside the image at `/app/sbom.cdx.json` and, optionally, via `/actuator/sbom`
(enable with `MANAGEMENT_ENDPOINTS_WEB_EXPOSURE_INCLUDE=health,info,prometheus,sbom`).

See **[SBOM](SBOM.md)** for how to retrieve the SBOM and the security implications
of enabling the endpoint.

## Stopping

```bash
docker compose down        # Stop containers (data preserved in pgdata volume)
docker compose down -v     # Stop and remove volumes (deletes all data)
```
