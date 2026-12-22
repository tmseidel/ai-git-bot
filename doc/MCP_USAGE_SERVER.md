# MCP Server for Workflow-Run Data

AI-Git-Bot can act as a read-only MCP server. An AI agent connected to it can read the same data the **Workflow runs** page shows: the runs, the AI interactions (rounds and attempts) of each run, the tool calls the model requested, and, when they are captured, the raw request and response payloads. Use it to let an agent analyse how your bots behave and propose better system prompts, tool selections or workflow parameters.

This page is about AI-Git-Bot as an MCP *server*. For the MCP servers the bots themselves call, see [MCP Server Handling](MCP_SERVER_HANDLING.md).

## Scope

- One endpoint, `/mcp` on the bot's own address (for example `https://bot.example.com/mcp`), using the Streamable HTTP transport, stateless.
- Read-only: there is no tool that creates, changes, deletes, triggers or clears anything.
- Off by default. While it is off, every request to `/mcp` is answered with `404`, whatever its credentials.
- Every request needs a personal access token. Without a valid one the answer is `401` and no data.

## Enabling the server

1. Open **System settings → General application settings → MCP server**.
2. Turn on **Enable the MCP server** and click **Save**. The change takes effect with the next request; no restart is needed.
3. Click **Generate token**. The token (`agb_mcp_…`) is shown once, at the top of the block. Copy it now; only a hash of it is stored, so it cannot be shown again.

Each admin has one token, which identifies that admin to the server. **Regenerate token** replaces it, **Revoke token** deletes it; MCP clients that still use the old token get `401` from the next request on. The token opens the MCP endpoint only, not the web interface.

## Raw payloads

`get_interaction_payload` needs the raw AI payloads, which are captured only when the application is started with:

| Setting | Environment variable | Default | Effect |
|---|---|---|---|
| `ai-usage.raw-payloads-enabled` | `AI_USAGE_RAW_PAYLOADS_ENABLED` | `false` | Capture the request and response of each AI interaction. |
| `ai-usage.max-raw-payload-length` | `AI_USAGE_MAX_RAW_PAYLOAD_LENGTH` | `65535` | Cut each captured payload at this many characters; `0` or negative stores it in full. |

Only interactions recorded while capture is on have payloads. While it is off, `get_interaction_payload` returns an error that starts with `rawPayloadsDisabled` and names the setting; it never returns an empty success. The settings block shows which of these applies to your instance.

Payloads are cut without a marker when they are captured, so the original length is not known. When a stored payload is as long as the configured limit, the response says `"cutAtCapture": true` and gives the limit as `captureLimit`.

## Client configuration

Claude Code:

```bash
claude mcp add --transport http ai-git-bot https://bot.example.com/mcp \
  --header "Authorization: Bearer agb_mcp_your-token"
```

A project `.mcp.json` that reads the token from the environment:

```json
{
  "mcpServers": {
    "ai-git-bot": {
      "type": "http",
      "url": "https://bot.example.com/mcp",
      "headers": {
        "Authorization": "Bearer ${AI_GIT_BOT_MCP_TOKEN}"
      }
    }
  }
}
```

Any other MCP client that supports the Streamable HTTP transport and custom headers works the same way: URL `https://<your bot>/mcp`, header `Authorization: Bearer <token>`.

## Tools

All tools return compact JSON as text. Absent values and `false` flags are left out. Times are ISO-8601 instants (UTC), durations are milliseconds.

Each tool's input schema lists its arguments with their types, allowed values, bounds and defaults. Enum values (`state`, `dir`, `part`) are accepted in any case. Every tool refuses an unknown argument, a value of the wrong type (for example `2.5` for a whole number) or a value out of bounds with an error that names the argument, such as `argumentsLimit: must be at most 65535, got 70000`.

### `list_workflow_runs`

The runs matching the filters, newest first, one compact row each: `id`, `type`, `state`, `botId`, `bot`, `project`, `trigger`, `number`, `started`, `ended`, `durationMs`, `queuedMs`, `rounds`, the token counters (`inputTokens`, `outputTokens`, `cacheWriteTokens`, `cacheReadTokens`), `modelMs`, `toolCalls`, `failedToolCalls`, `toolMs`, the warnings `roundLimitReached` and `outputTruncated`, and `error` (the first line of the run's error, cut at 200 characters). No prompt, response or tool bodies.

The filters are those of the Workflow runs page, and a filter returns the same runs as the page does:

| Argument | Page filter | Value |
|---|---|---|
| `runId` | Run | run id |
| `project` | Project | `owner/name`, as shown in the run list |
| `number` | Number | pull request or issue number |
| `type` | Workflow | workflow key, e.g. `agentic-review` |
| `bot` | Bot | bot id (`botId` in the rows) |
| `state` | State buttons | `QUEUED`, `RUNNING`, `SUCCEEDED`, `ERROR` or `CANCELLED` |
| `warnings` | Warnings | `true`: only runs that reached the round limit or have a truncated output |
| `failedCalls` | Failed AI calls | `true`: only runs with a failed AI call that was not retried |
| `from`, `to` | Started from / until | local date-time such as `2026-12-01T00:00`; `to` is exclusive |
| `tz` | (browser time zone) | IANA zone for `from`/`to`, e.g. `Europe/Berlin`; default: the server's zone |
| `page` | pager | 1-based, default 1 |
| `size` | Rows per page | default 20, at most 100; a larger value is lowered to 100 |
| `dir` | sort | `DESC` (default) or `ASC`, by start time |

The response carries `page`, `size` (the size used), `totalPages`, `totalRuns` and `runs`. Pages do not overlap as long as no run starts or is cleared in between. An unknown argument, an unknown state or time zone, an unparsable date or a wrong type is refused with an error that names the argument, never answered with a wider result.

### `get_workflow_run`

Argument: `runId`. The run's row as above, plus `rawPayloads` (whether payloads are captured) and `interactions`: every AI request of the run in round and attempt order, with `id` (for `get_interaction_payload`), `round`, `attempt`, `integration`, `status`, `started`, `modelMs`, `stopReason`, the token counters, `error`, and `toolCalls`, the calls the model requested in that response as `id`, `tool`, `source`, `ok`, `ms` and `error`. No bodies.

### `list_run_tool_calls`

Arguments: `runId`, `page` (default 1), `size` (default 20, at most 100), `argumentsOffset` (default 0), `argumentsLimit` (default 2000, at most 65535). The tool calls of one run in interaction and sequence order, each with `id`, `interactionId`, `sequence`, `tool`, `source`, `ok`, `ms`, `error` and `arguments`.

`arguments` is a window of the call's arguments JSON: `length` (the stored length), `offset`, `returned`, `content`, and, when more follows, `"truncated": true` with the `nextOffset` to continue from. To read one long argument in full, call again with `size: 1`, the call's page, and `argumentsOffset` set to `nextOffset`. Arguments are stored up to 65,535 characters.

Tool results are not recorded with the tool call. The model receives them in the next AI request of the run, so they are part of the next interaction's raw request payload.

### `get_interaction_payload`

Arguments: `interactionId`, `part` (`REQUEST` or `RESPONSE`), `offset` (default 0), `limit` (default 20,000, at most 200,000). One part of one interaction's raw payload, in the same window shape as `arguments` above (`length`, `offset`, `returned`, `truncated`, `nextOffset`, `content`), plus `runId` and, for a payload cut when it was captured, `cutAtCapture` and `captureLimit`. An interaction recorded without a payload returns `"captured": false`.

## Security notes

- The endpoint has its own security chain. It does not fall under the unauthenticated `/api/**` chain and does not redirect to the login page; it answers `401` with `WWW-Authenticate: Bearer`.
- The server creates no session and needs no CSRF token: the bearer token is the only credential.
- Anyone with a token can read prompts, model responses and tool arguments of every bot. Hand tokens only to agents that may see that data, and revoke a token you no longer use.
- Tokens are installation-wide: an admin's token reads the runs of all bots, as the admin can on the Workflow runs page.
