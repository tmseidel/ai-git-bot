# Secret References

Some configuration fields accept a **secret reference** instead of a literal credential. A reference names *where* the value comes from. Runtime consumers such as MCP fetch it only when it is used, so it never enters the database; the bootstrap importer resolves it once and stores the result like a literal credential instead (see [Configuration document references](#bootstrap-configuration-resolved-on-import)). A resolved value is never written to a log.

```
${env:GITHUB_MCP_TOKEN}
  │    └── key — what to look up in that source
  └─────── source type — where to look it up
```

Nothing in the configuration changes shape: a reference is written where the literal credential used to stand, and the field stays a plain string.

## Where references work

| Feature | Fields | Guide |
|---|---|---|
| MCP servers | `authorization_token` (and its `authorizationToken` / `token` aliases), every `headers` value, `oauth.client_id` and `oauth.client_secret` | [MCP Server Handling](MCP_SERVER_HANDLING.md#secret-references-in-the-mcp-json) |
| Bootstrap configuration (`APP_CONFIG_JSON` / `APP_CONFIG_FILE`) | `adminUsers[].password`, `aiIntegrations[].apiKey`, `gitIntegrations[].token` and `sshPrivateKey`, `bots[].webhookSecret` and `webhookSigningSecret`, `eventHookEndpoints[].secret`, `authorizationHeader` and string values in `customHeaders`, string values in `deploymentTargets[].configJson`, and in `mcpConfigurations[].jsonContent` the MCP credential fields listed in the row above | [Configuration document references](#bootstrap-configuration-resolved-on-import) |

Fields not listed here treat `${env:NAME}` and `${file:/path}` as ordinary text. Top-level endpoint URL fields — `gitIntegrations[].url`, `eventHookEndpoints[].url`, `deploymentTargets[].previewUrlTemplate` — in particular do **not** support references, because they are written to the log for diagnostics. The same holds for the server `url`, `name` and every other non-credential field inside MCP JSON, also in a configuration document.

## Syntax

| Form | Meaning |
|---|---|
| `${type:key}` | A reference. Whitespace around `type` and `key` is ignored, so `${ env : MY_TOKEN }` is the same reference. |
| `$${type:key}` | An escape. The literal text `${type:key}` is used, and nothing is resolved. |
| `Bearer ${env:TOKEN}` | References may be mixed freely with literal text and with other references. |

The source type is lower case. `${ENV:TOKEN}` is not a reference and is used as literal text.

## How a reference is resolved

A reference is resolved **when the value is actually used** — for MCP servers, while the outgoing HTTP request is being built — and never earlier. The bootstrap configuration is the exception: its references are resolved once, while the document is imported (see [below](#bootstrap-configuration-resolved-on-import)). Consequences worth knowing for runtime references:

- The plain secret exists only for the duration of that one request. It is not persisted with the configuration, not held in any cache, and not written to any log.
- Changing the variable in the environment changes what the next request sends; the configuration does not have to be touched. (Restart the application to pick up a value that was missing when a remote server's capabilities were first discovered.)
- A reference is resolved on every use, so rotating a credential does not require re-saving anything.
- Exception: the `oauth` `client_id` and `client_secret` of an MCP server are resolved when an access token is requested, not on every request. The bot caches that token, so a rotated secret takes effect when the token is next refreshed (60 seconds before it expires, or a tenth of the lifetime for tokens that live less than 10 minutes) or after a restart.

### Bootstrap configuration: resolved on import

The configuration document (`APP_CONFIG_JSON` / `APP_CONFIG_FILE`) is applied before the first admin exists, so the importer resolves its references instead of storing them. For the supported fields listed above:

- A literal is stored exactly as before. A reference is resolved once, on import; the resolved value is stored the same way as a literal and is never logged: `adminUsers[].password` is hashed, and every other credential is encrypted with `APP_ENCRYPTION_KEY`, except `bots[].webhookSecret`, which is part of the bot's webhook URL and is stored in plain text.
- Changing the environment variable or file later does not update the stored credential. Rotate it through the admin UI, or provide a new document to an empty database.
- An **unresolved** reference (an unknown source type, a missing variable or file, a variable or directory that is not whitelisted, or an unknown key), a reference whose value is **empty** or only whitespace, or a **rejected** key fails the whole import. Nothing from that attempt is imported: the instance starts unconfigured, and `/setup` stays available. The error names the section, entry index, field and reference — never a resolved value.
- A literal `${...}` text in a credential is written as `$${...}`, in plain fields and in JSON documents alike. For the JSON documents in strings (`customHeaders` and `deploymentTargets[].configJson`), references may stand in any string value but not in object keys. Quotes, backslashes and newlines from the resolved value stay correctly JSON-escaped.
- To keep an MCP credential resolving at request time, so that it follows rotation, escape it in the document: `"authorization_token": "$${env:GITHUB_MCP_TOKEN}"` is stored as `${env:GITHUB_MCP_TOKEN}`, and the MCP client resolves it on every request as described above.
- `GET /config/export` writes the references stored in these fields in their escaped form, so importing an exported document stores them unchanged.

### When a reference cannot be resolved

For runtime consumers such as MCP requests, a reference is handled as follows. The bootstrap importer is strict instead and rejects every unresolved case, and also a reference whose value is empty — see [above](#bootstrap-configuration-resolved-on-import).

| Situation | Result |
|---|---|
| The key is unknown to the source, or the source type does not exist | The reference is used **as written** (`Bearer ${env:TOKEN}`), so the remote side answers with its usual authentication error rather than the bot silently sending nothing |
| The key is not a valid name for that source | The operation fails with a `KeyResolveException`, visible in the log and in the result the agent sees |
| The key names a value the application reserves for itself | The operation fails the same way — see [Reserved names](#reserved-names) |

Failing open on an unknown key is deliberate: an unresolved reference produces a clear `401` from the remote service, which is easier to diagnose than a request that quietly went out without credentials.

## Source type: `env`

The `env` source reads the environment of the running application. The whitelist is enforced for every resolution, including the bootstrap importer.

```json
"authorization_token": "${env:GITHUB_MCP_TOKEN}"
```

**Only whitelisted variables are readable.** `GITEABOT_SECRET_ENV_WHITELIST` (property `giteabot.secret.env.whitelist`) is a comma-separated list of the variable names that `${env:NAME}` may read. It is **empty by default**, which means no environment variable is readable at all — the feature is opt-in per variable:

```yaml
environment:
  GITEABOT_SECRET_ENV_WHITELIST: GITHUB_MCP_TOKEN,MY_API_KEY
  # whitelisting only grants permission to read - the variables themselves
  # must also be passed into the container
  GITHUB_MCP_TOKEN: ${GITHUB_MCP_TOKEN:-}
  MY_API_KEY: ${MY_API_KEY:-}
```

Details:

- Names are matched **verbatim and case-sensitively**, in both the whitelist and the reference, because environment variables are case-sensitive on Linux. Surrounding whitespace in the whitelist is trimmed, so `A, B` whitelists `B`.
- A name must start with a letter or underscore and may contain letters, digits and underscores. Anything else (`${env:MY-VAR}`) fails the operation rather than being sent.
- A whitelisted variable that is not set resolves to nothing, and the reference is used as written.

### Reserved names

The variables the application reads for its own configuration can never be referenced, so an MCP configuration — or any other configuration accepting references — cannot be used to send the application's own credentials to a third party.

| Pattern | Covers |
|---|---|
| `GITEABOT_*` | `GITEABOT_SECURITY_OAUTH_CLIENT_SECRET`, `GITEABOT_SECURITY_AUTO_LOGIN_PASSWORD`, `GITEABOT_SECRET_ENV_WHITELIST`, … |
| `SPRING_*` | Spring's relaxed binding of any application property, e.g. `SPRING_DATASOURCE_PASSWORD` |
| `DATABASE_*` | `DATABASE_URL`, `DATABASE_USERNAME`, `DATABASE_PASSWORD` |
| `APP_ENCRYPTION_KEY` | The key that encrypts stored API keys and tokens |

- Listing a reserved name in `GITEABOT_SECRET_ENV_WHITELIST` **prevents the application from starting**, with an error naming the offending entries. Move the credential into a differently named variable.
- Patterns match the whole name, so `MY_DATABASE_PASSWORD` and `APP_ENCRYPTION_KEYS` are ordinary names you may whitelist.
- A `${env:NAME}` reference naming a reserved variable fails the operation instead of being sent.

### Operator guidance

The whitelist is the security boundary. Anyone who can edit a configuration that accepts references can also choose the endpoint the resolved value is sent to, so **whitelist only variables that are meant to travel to that endpoint**. Reserved names cover the application's own secrets; anything else you add is your decision.

An unresolved reference is transmitted as written, which discloses the *name* of the variable — never its value — to the remote side.

## Source type: `file`

The `file` source reads a file from the filesystem of the running application — typically a Docker or Kubernetes secret mounted into the container.

```json
"authorization_token": "${file:/run/secrets/github_mcp_token}"
```

**Only files in whitelisted directories are readable.** `GITEABOT_SECRET_FILE_WHITELISTED_PATHS` (property `giteabot.secret.file.whitelisted-paths`) is a comma-separated list of absolute directory paths. A reference may read any file inside a listed directory, including its subdirectories. The list is **empty by default**, which means no file is readable at all:

```yaml
services:
  bot:
    environment:
      GITEABOT_SECRET_FILE_WHITELISTED_PATHS: /run/secrets
    secrets:
      - github_mcp_token

secrets:
  github_mcp_token:
    file: ./github_mcp_token.txt
```

Details:

- The key is the **absolute path** of the file. Relative paths and paths containing `..` fail the operation rather than being sent.
- Leading and trailing whitespace of the file content, such as the final newline most editors add, is removed.
- A whitelisted file that does not exist resolves to nothing, and the reference is used as written.
- The file must be a regular file of at most 16 KiB holding UTF-8 text. Directories, larger files and binary content fail the operation.
- Symbolic links are followed only if the file they point to lies in a whitelisted directory as well; otherwise the operation fails. Kubernetes secret volumes, which are built from such links, therefore work as expected.
- Whitelist entries must be absolute, must not contain `..`, and must not be `/`. Otherwise the application refuses to start.
- The file is read on every use, so replacing a mounted secret takes effect with the next request.

### Locations that are never readable

Some locations hold the application's own credentials, or would undo the `env` whitelist, so a `${file:...}` reference can never read them — even if a whitelisted directory contains them:

| Location | Why |
|---|---|
| `/proc`, `/sys`, `/dev` | Process environment (`/proc/self/environ`), system information and device files |
| `/run/secrets/kubernetes.io`, `/var/run/secrets/kubernetes.io` | The pod's Kubernetes service account token |
| `/run/secrets/eks.amazonaws.com`, `/run/secrets/azure` (and their `/var/run` forms) | Cloud workload identity tokens |
| The temporary directory (`/tmp` in the image), `GITEABOT_WORKSPACES_DIR` and the E2E workspace root | Agent workspaces with checked-out repositories and the credentials used to clone them |
| The home directory of the user running the bot (`/home/appuser` in the image) | SSH keys and tool credentials |
| The working directory (`/app` in the image) | The application, its default database and its configuration |
| The directory of every configuration file and config tree the bot loaded at startup, e.g. through `spring.config.location` or `spring.config.import` | External configuration, which may hold the database password or the encryption key |

- Listing one of these locations, or a directory inside one, in `GITEABOT_SECRET_FILE_WHITELISTED_PATHS` **prevents the application from starting**, with an error naming the offending entries. Listing a directory that merely *contains* one, such as `/run`, is allowed; the location inside stays unreadable.
- A `${file:...}` reference to a file in one of these locations fails the operation instead of being sent.
- `/run/secrets` itself, where Docker mounts its secrets, is readable once whitelisted.

### Operator guidance

As with `env`, the whitelist is the security boundary: anyone who can edit a configuration that accepts references can also choose the endpoint the resolved value is sent to. Whitelist a directory that holds **only** secrets meant to travel to such endpoints — a dedicated mount like `/run/secrets` — rather than a broad one like `/etc` or `/`.

## See also

- [Deployment](DEPLOYMENT.md#secret-references-optional) — the environment variables involved
- [Deployment: Configuration Document](DEPLOYMENT.md#configuration-document-optional) — bootstrap import and its rules
- [MCP Server Handling](MCP_SERVER_HANDLING.md#secret-references-in-the-mcp-json) — the runtime consumer, with a full example
