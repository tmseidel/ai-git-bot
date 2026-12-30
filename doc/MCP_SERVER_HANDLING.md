# MCP Server Handling

This document describes how MCP servers are configured, how tool whitelisting works, where selected tools are shown in bot configuration, and how MCP calls are made transparent during issue implementation.

It covers the MCP servers the bots call. AI-Git-Bot can also be an MCP server itself, giving an AI agent read-only access to its workflow runs: see [MCP Server for Workflow-Run Data](MCP_USAGE_SERVER.md).

## Scope

- MCP servers are configured in **System settings → MCP configurations**.
- Only remote transports are supported: Streamable HTTP (HTTP/HTTPS/WS/WSS) and HTTP+SSE. HTTP+SSE is deprecated by the MCP specification in favour of Streamable HTTP; use it only for servers that offer nothing else.
- Local `stdio` MCP transport is intentionally rejected.

For the concrete operator steps, see [Migration 1.35 → 1.36](MIGRATION_1.35_TO_1.36.md).

<img src="screenshots/mcp/screenshot_system_settings.png" alt="System Settings with MCP-Configuration" width="600"/>

## 1) Create or Edit an MCP Configuration

1. Open **System settings → MCP configurations**.
2. Click **Add** or **Edit**.
3. Fill in:
   - **Name**
   - **MCP JSON** (remote server definitions)
4. Click **Save and select tools**.

   <img src="screenshots/mcp/screenshot_mcp_tools.png" alt="MCP-Configuration" width="600"/>

After save, the application validates the JSON and discovers tools from all configured MCP servers.

### Example JSON

```json
[
  {
    "name": "github",
    "type": "url",
    "url": "https://api.githubcopilot.com/mcp/",
    "authorization_token": "<token>"
  }
]
```

You can also use object-style server definitions (for example with `mcpServers`) as long as remote endpoints are configured.

### Secret References in the MCP JSON

Credentials in the MCP JSON do not have to be written into the configuration itself. `authorization_token` (including its `authorizationToken` / `token` aliases), every `headers` value and the `oauth` `client_id` / `client_secret` accept a [secret reference](SECRET_REFERENCES.md). `authorization_token` and `headers` values are resolved on every request to the MCP server. The `oauth` credentials are resolved only when an access token is requested, so a rotated secret is picked up when the cached token is refreshed (60 seconds before it expires, or a tenth of the lifetime for tokens that live less than 10 minutes) or after a restart:

```json
[
  {
    "name": "github",
    "type": "url",
    "url": "https://api.githubcopilot.com/mcp/",
    "authorization_token": "${env:GITHUB_MCP_TOKEN}",
    "headers": {"X-Api-Key": "${env:MY_API_KEY}"}
  }
]
```

With `${env:...}`, the environment variable must be listed in `GITEABOT_SECRET_ENV_WHITELIST` before it can be read; with `${file:/path}`, the file's directory must be listed in `GITEABOT_SECRET_FILE_WHITELISTED_PATHS`. Nothing is readable by default. Escaping (`$${env:NAME}`), mixing references with literal text (`"Bearer ${env:TOKEN}"`), what happens when a reference cannot be resolved, and the reserved variable names and never-readable file locations are all described in [Secret References](SECRET_REFERENCES.md) — the mechanism is not MCP-specific.

MCP-specific detail: only `authorization_token`, `headers` values and the `oauth` `client_id` / `client_secret` are resolved. The `url` field does **not** support secret references, because MCP endpoints are logged for diagnostics.

### OAuth Client Credentials

For an MCP server that expects an OAuth 2.0 access token, add an `oauth` block instead of a static `authorization_token`. The bot requests a token with the client-credentials grant and sends it as `Authorization: Bearer <token>`:

```json
[
  {
    "name": "internal-docs",
    "type": "url",
    "url": "https://mcp.example.com/mcp",
    "oauth": {
      "token_url": "https://idp.example.com/oauth2/token",
      "client_id": "${env:MCP_CLIENT_ID}",
      "client_secret": "${env:MCP_CLIENT_SECRET}",
      "scope": "mcp.read",
      "audience": "https://mcp.example.com",
      "auth_method": "basic"
    }
  }
]
```

| Field | Required | Description |
| --- | --- | --- |
| `token_url` | yes | Token endpoint of the identity provider. |
| `client_id`, `client_secret` | yes | Accept [secret references](SECRET_REFERENCES.md). `camelCase` spellings (`clientId`, `clientSecret`, `tokenUrl`) are accepted too. |
| `scope` | no | Space-separated scopes. |
| `audience` | no | Sent as the `audience` parameter, for providers that need it. |
| `auth_method` | no | `basic` (default) sends the credentials as HTTP Basic authentication; `post` sends them in the form body. |

Behavior:

- The token is cached in memory and requested again shortly before it expires: 60 seconds early, or a tenth of its lifetime for tokens that live less than 10 minutes (5 minutes are assumed if the response has no `expires_in`). It is not stored in the database and is lost on restart.
- If the MCP server answers 401 or 403, the cached token is dropped and the call is retried once with a new token. The SSE transport of the MCP SDK does not report the status code, so for a server of type `sse` a failure of the connection handshake triggers this single retry (a failed token request does not). A failure after the handshake is not retried, because the tool call may already have run.
- `token_url` must use HTTPS, because the client secret is sent to this endpoint. Any other URL fails the call with an error. It does **not** support secret references, because the URL appears in logs and error messages, as the `url` field does.
- The identity provider's `error` / `error_description` are shown with control characters replaced by `?` and cut to 200 characters.
- If the token request fails, the call fails with the provider's `error` / `error_description`, without further connection attempts. The client secret and tokens are never logged.
- An explicit `Authorization` entry in `headers` takes precedence over `oauth`, and `oauth` takes precedence over `authorization_token` (the bot logs a warning if both are set).
- An `oauth` value that is not an object, or a block without `token_url`, `client_id` or `client_secret`, is ignored with a warning.
- Only the client-credentials grant is supported, not the authorization-code flow or the MCP authorization discovery.

## 2) Select MCP Tools (Whitelist)

After saving an MCP configuration, the tool-selection page opens automatically.

You can also open it any time without changing JSON:

- **System settings → MCP configurations → Tools**
- **Edit MCP configuration → Select tools**

The table supports:

- filtering by text
- server filter
- sorting by server/tool/title
- paging and configurable page size
- per-row checkbox selection
- **select all visible** in the table header

Only selected tools are persisted and appended to agent system prompts.

Unselected tools remain hidden from the AI agent.

<img src="screenshots/mcp/screenshot_mcp_tool_selection.png" alt="MCP-Tools selection" width="600"/>

## 3) View Selected Tools in Bot Configuration

In **Bots → New/Edit**, next to the MCP configuration dropdown, use **Details**.

The details dialog shows a read-only list of the selected tools for that MCP configuration:

- server
- tool name
- title
- description

This is based on the persisted whitelist selection.

<img src="screenshots/mcp/screenshot-bot-configuration-selected-tools.png" alt="Selected MCP-Tools for the bot" width="600"/>


## 4) How Prompt Exposure Works

At runtime, the application discovers MCP tools and then applies the persisted whitelist before rendering MCP tool entries into prompts.

Result: the agent only sees and can call whitelisted MCP tools.

## 5) Transparency of MCP Calls During Issue Work

### Current behavior

- MCP tool calls are executed by the issue/writer agent loop.
- MCP tools are handled as silent tools (same category as internal context/file tools).
- Issue comments are not spammed with per-call MCP request/response payloads.

### What is visible in issue comments

- high-level agent progress/comments
- validation command feedback (where applicable)

### Where to inspect exact MCP call behavior

Use application logs for detailed MCP transparency:

- transport/connection attempts
- initialization/discovery diagnostics
- MCP tool execution failures

This keeps issue threads readable while still allowing technical traceability in logs.

<details>
<summary>📸 Screenshots: MCP-Tool selection transparency in Issue-comments</summary>

**Gitea:**
<img src="screenshots/mcp/screenshot-gitea-mcp-tools.png" alt="Gitea Implementation Agent with MCP-Calls" width="600"/>

</details>


## 6) Exposing Deployment-Style Tools

The bot can use any MCP server as a *deployment
target* — the `MCPDeploymentStrategy` lets a PR workflow trigger, observe
and tear down per-PR preview environments by calling regular MCP tools on
an already configured server.

> **Why would I want this?** See
> [`doc/agentic-workflows/MCP_DEPLOYMENT_USER_STORY.md`](agentic-workflows/MCP_DEPLOYMENT_USER_STORY.md)
> for a concrete persona-driven story + benefits matrix, and
> [`systemtest/README-mcp-deployment.md`](../systemtest/README-mcp-deployment.md)
> for a 2-minute laptop reproduction (`docker compose -f
> systemtest/docker-compose-mcp-deployment.yml up --build`).

### Expected tool shape

You expose **up to three** tools on the MCP server. Their qualified names
are configured per deployment target (see
[doc/PR_WORKFLOWS.md → Deployment targets](PR_WORKFLOWS.md#deployment-targets-m3)):

| Role          | Required | Receives                                                                 | Returns (JSON)                                                                                          |
|---------------|----------|--------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------|
| `deployTool`   | yes      | the rendered `argsTemplate` (see below)                                  | `{ "previewUrl": "..." }` → `READY`, or `{ "handle": {...} }` → `PENDING`, or `{ "status": "failed", "error": "..." }` |
| `statusTool`   | optional | `{ runId, prNumber, repoOwner, repoName, handle }`                       | same shape as `deployTool` — used by the bot's poller to upgrade `PENDING` → `READY` / `FAILED`         |
| `teardownTool` | optional | `{ runId, prNumber, repoOwner, repoName, handle }`                       | any (bot only inspects success)                                                                          |

Argument payload available to `deployTool` (placeholders are substituted in
the operator-defined `argsTemplate`; if `argsTemplate` is omitted, the bot
sends a flat envelope with all of these keys, without `callbackUrl` if
`APP_PUBLIC_URL` is not set):

| Placeholder         | Example value                                                  |
|---------------------|----------------------------------------------------------------|
| `{prNumber}`        | `1234`                                                          |
| `{sha}`             | `deadbeefcafe…`                                                 |
| `{branch}`          | `feature/x`                                                     |
| `{repoOwner}`       | `acme`                                                          |
| `{repoName}`        | `web`                                                           |
| `{runId}`           | `42` (persistent `PrWorkflowRun.id`)                            |
| `{callbackUrl}`     | `https://bot.acme.io/api/workflow-callback/42/<callbackSecret>` |
| `{callbackSecret}`  | per-run secret — useful if you eventually want to POST back     |

### Whitelisting

All three tool names **must** be ticked in **System settings → MCP
configurations → Tools** before the deployment target can be saved:

- the admin-UI save handler calls `McpToolSelectionService.selectedQualifiedToolNameSet(id)`
  and rejects the form otherwise (`HTTP 400` with an actionable message);
- the strategy enforces the same check a second time at runtime, so
  removing a tool from the whitelist after the fact safely degrades to a
  `REJECTED` deployment instead of a silent execution.

### Polling, not callbacks

`MCPDeploymentStrategy.awaitsCallback() == false` — MCP servers do not
deliver HTTP callbacks into the bot. After `trigger()` returns `PENDING`,
the bot's scheduled `DeploymentPoller` invokes `statusTool` at the target's
configured interval (`timeoutSeconds` is the upper bound) until it
observes `READY` / `FAILED`. The operator never has to wire up an inbound
HMAC endpoint for an MCP-backed target.

### When to choose MCP vs. WEBHOOK

| Choose `MCP` when…                                                | Choose `WEBHOOK` when…                                       |
|-------------------------------------------------------------------|--------------------------------------------------------------|
| You already operate an internal platform MCP server.              | Your deploy lives in Jenkins / CI directly.                  |
| You want everything (tool whitelist, audit) under one MCP roof.   | You need a callback channel because deploy is fire-and-forget. |
| Your deploy/status flow is naturally request/response.            | The CI side cannot easily call out to an MCP server.         |


