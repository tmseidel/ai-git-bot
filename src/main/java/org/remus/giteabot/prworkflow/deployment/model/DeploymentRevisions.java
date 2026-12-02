package org.remus.giteabot.prworkflow.deployment.model;

/**
 * The commits and branches a deployment is pinned to. A workflow that must not race a push to the
 * pull request resolves them once and hands them to
 * {@code DeploymentOrchestrator#requestDeployment(PrWorkflowContext, DeploymentTarget, DeploymentRevisions)};
 * the plain overload reads them from the webhook payload.
 *
 * @param headRef       the PR's source branch; may be {@code null}
 * @param headSha       the PR's head commit; may be {@code null}
 * @param baseRef       the PR's target branch; may be {@code null}
 * @param baseSha       the commit of the target branch; may be {@code null}
 * @param defaultBranch the repository's default branch; may be {@code null}
 */
public record DeploymentRevisions(String headRef, String headSha, String baseRef, String baseSha,
                                  String defaultBranch) {
}
