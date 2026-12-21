# Gitea Setup

This guide walks you through preparing your Gitea instance to work with AI-Git-Bot.

> **Note:** For other Git providers, see [GitHub Setup](GITHUB_SETUP.md), [GitLab Setup](GITLAB_SETUP.md), [Bitbucket Setup](BITBUCKET_SETUP.md), or [Azure DevOps Setup](AZURE_DEVOPS_SETUP.md).

## 1. Create the Bot User

The bot needs its own Gitea user account to post reviews and comments.

1. Log in to your Gitea instance as an **administrator**
2. Navigate to **Site Administration → User Accounts → Create User Account**
3. Fill in the details:
   - **Username:** `ai_bot` (or any name you prefer — the bot reads it from Gitea with the token)
   - **Email:** `ai_bot@noreply.localhost`
   - **Password:** Choose a strong password
4. Click **Create User Account**

> **Tip:** If self-registration is enabled, you can also register the bot user through the normal registration flow.

## 2. Add the Bot to Organizations and Repositories

The bot needs read/write access to repositories where it should perform code reviews.

### Option A: Organization-wide Access

1. Navigate to the organization's **Settings → Members**
2. Click **Invite Member**
3. Search for `ai_bot` and add it
4. Assign the **Write** role (or create a team with appropriate permissions)

### Option B: Per-Repository Access

1. Navigate to the repository's **Settings → Collaborators**
2. Search for `ai_bot`
3. Add with **Write** access

The bot needs at minimum:
- **Read** access to pull requests and code
- **Write** access to issues/comments (for posting reviews and reactions)

## 3. Create an API Token

The bot authenticates against the Gitea API using a personal access token.

1. Log in as the `ai_bot` user
2. Go to **Settings → Applications**
3. Under **Manage Access Tokens**, click **Generate New Token**
4. Give it a descriptive name, e.g., `ai-gitea-bot`
5. Select the following **permissions**:
   - ✅ `write:issue` — Post review comments, add reactions
   - ✅ `write:repository` — Read diffs, post pull request reviews
   - ✅ `write:user` — Needed for reading user context
6. Click **Generate Token**
7. **Copy the token immediately** — it will not be shown again

You'll enter this token when creating a **Git Integration** in the bot's web UI.

### Gitea Instances with Git-over-HTTP Disabled

If Gitea uses `[repository] DISABLE_HTTP_GIT = true`, configure SSH for repository
clone and push operations. The API token above remains required for comments,
reviews, and repository metadata.

Native and executable-JAR deployments require `ssh`, `ssh-agent`, and `ssh-add` on
`PATH`; automatic setup also requires `ssh-keygen` and `ssh-keyscan`. The official
Docker image installs `openssh-client` and already includes these commands.

For each SSH clone, fetch, or push, the bot creates a private directory under the
JVM's temporary directory (`java.io.tmpdir`, usually `/tmp`) for an `ssh-agent`
socket and removes it afterwards. That directory must be writable by the bot,
support Unix sockets, and have a path of at most 55 characters. The defaults meet
this. If you set `java.io.tmpdir`, for example with
`JAVA_TOOL_OPTIONS=-Djava.io.tmpdir=/path`, keep it short.

Configure `APP_ENCRYPTION_KEY` before storing any SSH private key.

#### Automatic Setup

1. Save the Gitea integration's URL and API token using HTTP transport. The token
   needs `write:user` for user-key registration/removal and access to at least one
   repository so the bot can discover Gitea's SSH endpoint.
2. Reopen the integration and select **Set up SSH automatically**. This uses the
   saved configuration, not unsaved form edits.
3. Compare **every** displayed SHA-256 host-key fingerprint with a trusted value
   from your Gitea administrator. A network scan alone does not establish trust.
4. Confirm verification and select **Generate and register key**. A fresh scan
   must match the preview before the bot generates an Ed25519 key, registers the
   public key on the token's user account, and stores the encrypted private key.

To replace an automatically configured key, switch to HTTP and save first, then
run automatic setup again. If you keep SSH selected during a change that removes
the managed key, provide a replacement private key. Incomplete SSH replacements
are rejected before the old key is revoked; the transport is not silently changed
to HTTP. Clearing credentials, changing the endpoint or token,
replacing the private key, and deleting an integration remove its managed public
key from Gitea first. The bot commits HTTP-only state before remote cleanup. If
cleanup fails, it keeps the old endpoint, token, and key tracking, does not save
the other requested changes, and allows cleanup to be retried by saving again.
The same applies to registration with an ambiguous response: a persisted unique
title and owner ID allow the next attempt to recover and remove the remote key.

A replacement token can recover cleanup after an expired token only at the same
endpoint and for the recorded Gitea user. A title/ID mismatch is not treated as
successful cleanup. Do not rename managed keys in Gitea. Integrations referenced
by bots must be unassigned before deletion.

Edit and SSH confirmation forms carry a version; reload stale forms before retrying.
Deletion commits a fence that blocks edits, SSH setup, and new bot assignments.
For expired-token cleanup during deletion, reopen **Edit** and retry deletion with
a replacement token for the recorded Gitea user. This cleanup-only token is neither
stored nor used to change the endpoint or reactivate SSH.

An undispatched setup cancels only its own owner/title marker, even if deletion
has started. Before deleting title-discovered keys, cleanup commits verification
evidence so a successful remote deletion followed by a failed local commit remains
retryable. An uncertain POST with no observed key remains fenced: absence alone
does not prove that the request cannot still complete. If it never resolves, an
operator must first establish that no upstream registration can still complete,
verify the saved endpoint, owner and exact title, and reconcile only that marker
under the integration row lock with a current version check. Do not clear other
markers or lift the deletion fence as a shortcut.

#### Manual Setup

To use an externally managed key:

1. Generate a dedicated Ed25519 key pair without a passphrase for the bot
   (`ssh-keygen -t ed25519 -C "ai-git-bot"`).
2. Register the public key under the bot user's **Settings → SSH / GPG Keys** in Gitea.
3. Collect the server's host keys (`ssh-keyscan -p <port> gitea.example.com`) and
   verify every entry against a trusted source before storing it. Custom ports
   use the `[host]:port` notation.
4. Edit the Gitea integration, select **SSH** under **Git Transport**, and paste
   the private key plus the verified `known_hosts` entries. Saving requires
   `APP_ENCRYPTION_KEY`; the private key is encrypted at rest.

Blank SSH fields keep the stored values; **Clear** removes the local credentials
and switches the integration back to HTTP. Removing credentials or deleting the
integration does not revoke a manually registered public key in Gitea; revoke it
manually there. A key-only rotation at the same endpoint retains the stored host
trust and API token. Changing the URL while keeping SSH selected requires a new
API token and newly verified `known_hosts` entries.

When enabled, the bot obtains each repository's exact `ssh_url` from the Gitea
API and runs SSH non-interactively with the integration's identity, strict
host-key checking, and no fallback to other identities. The API token remains in
use for comments, reviews, and repository metadata.

## 4. Configure Webhooks

Webhooks tell Gitea to notify the bot when pull request events occur. Each bot has a unique webhook URL.

By default, a review runs when a pull request is opened with the bot as a reviewer, or when the bot is requested as a reviewer or assigned to the pull request later; pushes to an existing pull request trigger another review only when **Run workflow when PR head is updated** is enabled. See [Trigger conditions](PR_WORKFLOWS.md#trigger-conditions) for every trigger per provider.

### Getting the Webhook URL

1. In the bot's web UI, go to **Bots**
2. Click on your bot (or create one if you haven't)
3. The **Webhook URL** is displayed at the top of the edit form
4. Copy this URL (e.g., `http://your-bot-server:8080/api/webhook/abc123-def456-...`)

### Repository-level Webhook

1. In the repository, go to **Settings → Webhooks → Add Webhook → Gitea**
2. Configure:
   - **Target URL:** Paste the bot's webhook URL
   - **HTTP Method:** POST
   - **Content Type:** application/json
   - **Secret:** Set a strong random secret here and enter the same value as **Webhook signing secret** on the bot. AI-Git-Bot then verifies the `X-Gitea-Signature` HMAC of every delivery and rejects forged events. (Leave empty only on fully trusted networks — authentication then relies solely on the URL path secret.)
3. Under **Trigger On**, select **Custom Events**, then enable:
   - ✅ **Pull Request** — handles PR open/reopen/close events
   - ✅ **Pull Request Synchronized** — new commits pushed to the PR; needed for **Run workflow when PR head is updated**
   - ✅ **Pull Request Comment** — allows the bot to respond to inline code review comments
   - ✅ **Pull Request Review Requested** — allows the bot to respond when added as a reviewer
   - ✅ **Pull Request Assigned** — allows the bot to start a review when it is assigned to the pull request
   - ✅ **Issue Comment** — allows the bot to respond to `@bot` mentions in PR and issue comments
   - ✅ **Issue Assigned** — allows the bot to start either as coding or writer bot (if using the agent feature)
   - ✅ **Issues** (only if using the agent feature)

4. Click **Add Webhook**

### Organization-level Webhook

To cover all repositories in an organization at once:

1. Go to the organization's **Settings → Webhooks**
2. Follow the same configuration as above

### Multiple Bots

You can create multiple bots with different configurations (different AI providers, different prompts) and point different repositories or organizations to different bot webhook URLs.

## 5. Configure the Bot

In the bot's web UI:

1. **Create a Git Integration:**
   - Go to **Git Integrations → New Integration**
   - Select **Gitea** as the provider type
   - Enter your Gitea URL (e.g., `https://gitea.example.com`)
   - Enter the API token you created above
   - The bot's username is read from Gitea with the token (e.g., `ai_bot`). It is used to detect and ignore the bot's own actions, and the mention alias is derived as `@ai_bot`
   - Click **Save**

2. **Create or Edit a Bot** and select this Git Integration.

## Review Workflow

- First review: create the pull request with the bot already listed as a reviewer, or add the bot as a reviewer after opening the PR.
- Re-review: re-request the bot as reviewer using Gitea's reviewer workflow, or comment with the bot mention and an explicit re-review request (anyone may; with a **User Whitelist**, only listed users), for example `@ai_bot please review this again`.
- New commits: pushing to the PR runs another review only when **Run workflow when PR head is updated** is enabled on the bot. Otherwise re-request the bot when you want a fresh review.
- Comments: a PR comment or inline code comment that mentions the bot is answered whoever wrote it, a "review again" request included. With a **User Whitelist** on the bot, the commenter must be listed.
- **Public repositories:** without a **User Whitelist**, anyone who can comment can make the bot run its PR workflows (a "review again" request, slash commands) and spend AI tokens. Set a whitelist on bots that serve repositories where people you don't trust can comment. See [User Whitelist](USER_GUIDE.md#per-bot-user-whitelist-token-spend-guard).

## Verification

After setup, create a test pull request. The bot should:

1. Post an AI-generated code review when the PR is opened with the bot reviewer or the bot is added/re-requested as reviewer
2. Ignore pushes to the PR until the bot is explicitly re-requested (unless **Run workflow when PR head is updated** is enabled)
3. Respond when mentioned in PR comments (e.g., `@ai_bot explain this`)
4. Respond to inline review comments mentioning the bot
5. React with 👀 to acknowledge commands

Check the bot's application logs for troubleshooting if reviews don't appear.

## Screenshots

### Requested Code Review

When the bot is requested as reviewer, it posts an AI-generated review:

<img src="screenshots/gitea/screenshot_initial_code_review.png" alt="Gitea — Automatic Code Review" width="700"/>

### Interactive Bot Commands

Mention the bot in a PR comment to ask follow-up questions:

<img src="screenshots/gitea/screenshot_code_review_with_comment.png" alt="Gitea — Bot Command Response" width="700"/>

### Inline Review Comments

Mention the bot in an inline code comment for context-aware answers:

<img src="screenshots/gitea/screenshot_code_review_with_inline_comment.png" alt="Gitea — Inline Review Comment" width="700"/>
