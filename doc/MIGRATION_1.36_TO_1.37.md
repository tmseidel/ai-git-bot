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
