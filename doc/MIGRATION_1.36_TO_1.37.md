# Migration Guide: AI-Git-Bot 1.36 → 1.37

> **Target audience:** operators who use deployment targets, or who set `APP_PUBLIC_URL`, `app.public-url` or `ai-git-bot.public-base-url`.

## The public URL must include the protocol

`APP_PUBLIC_URL` (Spring property `app.public-url`) must now start with `http://` or `https://`. The bot does not start with a value such as `bot.example.com`; the error message names the setting.

| Before | After |
|---|---|
| `APP_PUBLIC_URL=bot.example.com` | `APP_PUBLIC_URL=https://bot.example.com` |

A trailing slash and a base path such as `https://example.com/bot` are still allowed. User info, a query string, a fragment or a pasted webhook URL are rejected.

## Deployments need a configured public URL

The bot no longer falls back to `http://localhost:8080` when `APP_PUBLIC_URL` is not set. Without it, deployments that report back to the bot are rejected with a message naming the setting, instead of timing out:

- `WEBHOOK` targets
- `CI_ACTION`, `CI_ACTION_CVE_REPORT` and `MCP` targets whose configuration uses `{callbackUrl}` or `{reportUploadUrl}`

Set `APP_PUBLIC_URL` to an address your CI jobs can reach. Other deployment targets work without it.

The bundled `docker-compose.yml` still sets `http://localhost:8080` by default. CI jobs running in containers or on other machines cannot reach that address, so change it there too.

## `ai-git-bot.public-base-url` is no longer used

This property only changed the callback URL shown on the deployment target form. The form now uses `APP_PUBLIC_URL`, like the callbacks themselves. Remove the old property and set `APP_PUBLIC_URL` instead.
> **Target audience:** operators who bootstrap an instance from a configuration document
> (`APP_CONFIG_JSON` / `APP_CONFIG_FILE`) whose `mcpConfigurations[].jsonContent` holds
> [secret references](SECRET_REFERENCES.md), or that writes a credential as a number.

Credential fields of a configuration document may now hold secret references such as
`${env:MY_API_KEY}`. The importer resolves them once and stores the result like a literal. This now
also applies to the MCP credential fields in `mcpConfigurations[].jsonContent`
(`authorization_token` and its aliases, `headers` values, `oauth.client_id` and
`oauth.client_secret`), which 1.36 stored unresolved.

## What changes for an MCP reference in a document

- It is resolved on import, so changing the environment variable later no longer changes
  what the bot sends.
- The import is strict: a variable that is missing, not whitelisted or empty at import time
  fails the whole document, and the instance starts unconfigured for `/setup`.

## Keep a reference resolving at request time

Escape it with a second `$`. The importer stores it as a reference, and the MCP client
resolves it on every request as before:

Before:

```json
"authorization_token": "${env:GITHUB_MCP_TOKEN}"
```

After:

```json
"authorization_token": "$${env:GITHUB_MCP_TOKEN}"
```

This also applies to documents exported from 1.36 or earlier, which contain such references
unescaped. `GET /config/export` of 1.37 escapes them, so its documents need no change.

## Credentials must be JSON strings

A credential written as a number, such as `"apiKey": 12345`, was accepted by 1.36 and now fails
the import with `apiKey must be a string`. Put it in quotes: `"apiKey": "12345"`.

## Admin UI

MCP configurations created or edited in the admin UI are not affected: their references keep
resolving at request time.
