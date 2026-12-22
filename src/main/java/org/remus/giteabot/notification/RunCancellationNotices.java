package org.remus.giteabot.notification;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.admin.RepositoryPlatformFactory;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.ai.AiAuditContext;
import org.remus.giteabot.ai.AuditRun;
import org.remus.giteabot.config.BotLanguages;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.springframework.stereotype.Component;

/**
 * Posts the short note a workflow run leaves on its pull request or issue when an operator cancelled
 * it on the Workflow runs page (#764), so people watching the thread know the run was stopped and
 * nothing more comes from it.
 *
 * <p>Orchestrators hand over the coordinates they already resolved for the run (see
 * {@link WorkflowRetryNotices}). Best effort: a note that cannot be posted is logged, the run still
 * ends as cancelled. The text follows the bot's response language.</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RunCancellationNotices {

    static final String KEY = "notice.workflowRun.cancelled";

    private final RepositoryPlatformFactory repositoryPlatformFactory;

    /** Tells the pull request that its workflow run was cancelled. */
    public void postForPullRequest(Bot bot, String workflowKey, String owner, String repoName, Long prNumber) {
        post(bot, workflowKey, owner, repoName, prNumber, true);
    }

    /** Tells the issue (or the pull request an issue workflow replied on) that its run was cancelled. */
    public void postForIssue(Bot bot, String workflowKey, String owner, String repoName, Long issueNumber) {
        post(bot, workflowKey, owner, repoName, issueNumber, false);
    }

    private void post(Bot bot, String workflowKey, String owner, String repoName, Long number,
                      boolean pullRequest) {
        if (owner == null || repoName == null || number == null) {
            return;
        }
        AuditRun run = AiAuditContext.currentRun();
        String runId = run != null && run.getRunId() != null ? "#" + run.getRunId() : "";
        String body = BotLanguages.text(bot.getLanguage(), KEY, runId, workflowKey);
        try {
            RepositoryApiClient client = repositoryPlatformFactory.getApiClient(bot.getGitIntegration());
            if (pullRequest) {
                client.postPullRequestComment(owner, repoName, number, body);
            } else {
                client.postIssueComment(owner, repoName, number, body);
            }
        } catch (RuntimeException e) {
            log.warn("[Workflow '{}'] Could not post the cancellation note on #{} in {}/{}: {}",
                    workflowKey, number, owner, repoName, e.getMessage());
        }
    }
}
