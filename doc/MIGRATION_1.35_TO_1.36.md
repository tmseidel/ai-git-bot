# Migration Guide: AI-Git-Bot 1.35 → 1.36

> **Target audience:** operators with MCP server configurations that use the HTTP+SSE
> transport.

The MCP specification **deprecates HTTP+SSE in favour of Streamable HTTP**, and AI-Git-Bot 1.36.0 follows it with the upgrade to the MCP Java SDK 2.x. Existing SSE configurations still work in this release, but should be migrated. Do not use `sse` for new configurations.

## Migrate an SSE server

1. In **System settings → MCP configurations**, edit each server whose JSON has `"type": "sse"` or `"transport": "sse"`.
2. Set `"type": "url"` (or remove `type` and `transport`; the default is `url`) and change `"url"` to the server's **Streamable HTTP** endpoint — often `/mcp` instead of `/sse`. The transport is chosen from `type`, not the URL.
3. Keep `name`, credentials and secret references unchanged. Save, then check that the server's tools are discovered and still selected.

Before:

```json
{ "name": "internal-docs", "type": "sse", "url": "https://mcp.example.com/sse" }
```

After:

```json
{ "name": "internal-docs", "type": "url", "url": "https://mcp.example.com/mcp" }
```

- A bare origin with `"type": "url"` defaults to `/mcp`.
- Do not leave an `/sse` path with `"type": "url"`, and do not put a Streamable HTTP URL under `"type": "sse"`.
- Servers that offer only SSE can keep their configuration for now; it remains supported in 1.36.0 but is deprecated.
- An SSE server must announce its message endpoint as a relative path or on the same origin (scheme, host and port) as the configured URL, without `.` or `..` path segments. A server that announces another origin, for example `http://` behind a proxy that terminates TLS or an internal host name, now fails discovery. Switch such a server to Streamable HTTP, or fix the address it announces.
- If discovery fails after saving, verify the endpoint and credentials in the application logs.

No database migration or restart is required.
