package org.remus.giteabot.prworkflow.deployment.model;

import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.prworkflow.config.entity.DeploymentTarget;
import org.remus.giteabot.prworkflow.deployment.DeploymentOrchestrator;
import org.remus.giteabot.prworkflow.deployment.DeploymentStrategy;
import org.remus.giteabot.prworkflow.entity.PrWorkflowRun;

/**
 * Everything a {@link DeploymentStrategy} needs in order to trigger one
 * preview deployment. Built by {@link DeploymentOrchestrator} from a
 * {@link PrWorkflowRun}, {@link Bot} and the inbound PR webhook payload.
 *
 * @param run             the persisted workflow run (carries {@code id} and
 *                        {@code callbackSecret} the strategy embeds in the request)
 * @param target          the deployment target with its decrypted config JSON
 * @param repoOwner       PR repository owner (e.g. {@code "acme"})
 * @param repoName        PR repository name  (e.g. {@code "web"})
 * @param prNumber        pull-request number
 * @param sha             head SHA the deployment should build from
 * @param branch          head branch name (fully qualified, e.g. {@code feature/x})
 * @param callbackUrl     base URL of the bot's callback endpoint
 *                        (e.g. {@code https://bot.acme.io/api/workflow-callback/123/abcd}).
 *                        The strategy passes this verbatim to the CI side.
 * @param baseSha         commit of the PR's target branch the PR is compared against; may be {@code null}
 * @param baseRef         the PR's target branch; may be {@code null}
 * @param defaultBranch   the repository's default branch; may be {@code null} when unknown
 * @param reportUploadUrl URL of the bot's report upload endpoint for this run
 *                        ({@code /api/workflow-report/{runId}/{secret}}); carries the run's secret
 *                        like {@code callbackUrl}, so it must never be logged
 */
public record DeploymentRequest(
        PrWorkflowRun run,
        DeploymentTarget target,
        String repoOwner,
        String repoName,
        long prNumber,
        String sha,
        String branch,
        String callbackUrl,
        String baseSha,
        String baseRef,
        String defaultBranch,
        String reportUploadUrl) {

    /** A request without base commit, default branch and report upload URL. */
    public DeploymentRequest(PrWorkflowRun run, DeploymentTarget target, String repoOwner, String repoName,
                             long prNumber, String sha, String branch, String callbackUrl) {
        this(run, target, repoOwner, repoName, prNumber, sha, branch, callbackUrl, null, null, null, null);
    }
}
