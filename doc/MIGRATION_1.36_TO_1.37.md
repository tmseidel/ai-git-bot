# Migration Guide: AI-Git-Bot 1.36 → 1.37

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
