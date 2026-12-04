package org.remus.giteabot.security.model;

/**
 * Where an uploaded report belongs.
 *
 * @param gitIntegrationId     the bot's Git integration
 * @param botId                the bot
 * @param repoOwner            repository owner
 * @param repoName             repository name
 * @param providerRepositoryId provider repository id; may be {@code null}
 * @param prNumber             pull request; may be {@code null} for scans outside a pull request
 * @param prWorkflowRunId      the workflow run the report was uploaded for
 * @param branch               the scanned branch (the pull request's head branch); may be {@code null}
 * @param commitSha            the commit the run pinned for the scan
 * @param reportDigest         SHA-256 of the uploaded bytes
 */
public record ScanImportRequest(
        Long gitIntegrationId,
        Long botId,
        String repoOwner,
        String repoName,
        String providerRepositoryId,
        Long prNumber,
        Long prWorkflowRunId,
        String branch,
        String commitSha,
        String reportDigest) {
}
