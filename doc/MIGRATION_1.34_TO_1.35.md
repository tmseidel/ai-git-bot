# Migration Guide: AI-Git-Bot 1.34 → 1.35

> **Target audience:** operators upgrading an existing 1.34.x deployment to the 1.35.0
> release.

## Links follow the provider's public address

Up to 1.34, the links the bot publishes used the Git integration's URL: the pull request and
issue links, and the file links in an agentic review. From 1.35 on, they use the address of
the profile page the provider publishes for the bot's account. The integration's URL is still
used for the API and for cloning. See
[Creating a Git Integration](USER_GUIDE.md#creating-a-git-integration).

This lets the integration point at an internal address (e.g. `http://gitea:3000` when Gitea
and the bot share a Docker network) while users still get links to the public one
(e.g. `https://git.example.com`). A provider served below the domain
(e.g. `https://example.com/gitea/`) keeps that path in the links.

The public address comes from the provider's own configuration:

| Provider | Setting that decides the links |
|---|---|
| Gitea | `ROOT_URL` in `app.ini` (`GITEA__server__ROOT_URL` in Docker) |
| GitLab | `external_url` in `gitlab.rb` |
| GitHub Enterprise Server | The hostname configured for the appliance |
| GitHub.com, Bitbucket Cloud | Nothing to do: the address is always the public one |
| Azure DevOps | Nothing to do: links keep using the integration's URL |

| Who | What to do |
|---|---|
| Integrations whose URL is the public address users open | Nothing, as long as the provider's setting above names that same address. |
| Gitea or GitLab with an unset or wrong public address | Correct the provider's setting. Gitea's Docker image defaults to `http://localhost:3000/`; with that, the bot's links point at `localhost`, as do Gitea's own clone URLs and e-mail links. |
| Everyone | After upgrading, open each Git integration and click **Test connection**. The **Links** line shows the address the bot's links will use. If it is not the one users open, fix the provider's setting. |

Until the bot has read its account from the provider, for example while the provider is
unreachable, links keep using the integration's URL as before.
