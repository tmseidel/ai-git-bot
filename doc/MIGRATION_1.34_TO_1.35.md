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

## Post-review action moves to the PR Review workflow

Up to 1.34, the **Post-review Action** (approve or request changes after every review) was a
setting of the Git integration, although only the PR Review workflow used it. From 1.35 on, it
is the **Post-review action** of the PR Review workflow, under **System settings → Workflow
configurations → Workflows → PR Review**, and the Git integration form no longer shows it. It
is now offered for every provider that supports it: GitHub, Gitea, GitLab and Azure DevOps. See
[Post-review action](PR_WORKFLOWS_REVIEW.md#post-review-action).

Agentic PR Review and CVE impact never used the Git integration's setting; their own formal
decisions are unchanged.

The upgrade carries the setting over where the result is unambiguous:

| Before the upgrade | After the upgrade |
|---|---|
| Every bot using a workflow configuration has a Git integration with the same Post-review Action | That workflow configuration's PR Review gets this action. |
| Bots sharing a workflow configuration have Git integrations with different Post-review Actions | The PR Review gets **None**. Set the action you want; to keep different actions, give those bots separate workflow configurations. |
| A bot has no workflow configuration | **None**. Assign the bot a workflow configuration and set the action there. |
| Post-review Action **None** everywhere | Nothing changes. |

| Who | What to do |
|---|---|
| Everyone who used a Post-review Action other than **None** | After upgrading, open the PR Review settings of your bots' workflow configurations and check the **Post-review action**. |
| Configuration files (`gitIntegrations[].postReviewAction`) | The key is ignored on import. Set `postReviewAction` in the `review` workflow's `params` instead. |
