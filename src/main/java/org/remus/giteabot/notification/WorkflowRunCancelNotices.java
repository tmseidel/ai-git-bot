package org.remus.giteabot.notification;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.admin.BotService;
import org.remus.giteabot.admin.GitIntegrationService;
import org.remus.giteabot.admin.RepositoryPlatformFactory;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.admin.entity.GitIntegration;
import org.remus.giteabot.ai.model.TriggerKind;
import org.remus.giteabot.config.BotLanguages;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.workflowrun.entity.WorkflowRun;
import org.springframework.stereotype.Component;

/**
 * Short comment on the issue or pull request a workflow run was working on when the operator
 * cancelled it on the Workflow runs page. A cancelled run publishes nothing further, so without
 * the notice the people watching the issue would only see the bot go quiet.
 *
 * <p>Best-effort, like the retry notices ({@link WorkflowRetryNotices}): a missing Git integration,
 * an unresolvable provider or a failing comment API is logged and never affects the cancellation.
 * The run knows the coordinates from its stored row, so nothing of the running workflow is
 * needed.</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WorkflowRunCancelNotices {

    private final GitIntegrationService gitIntegrationService;
    private final RepositoryPlatformFactory repositoryPlatformFactory;
    private final BotService botService;

    /**
     * Posts the cancel notice for a run the operator cancelled. A run without a trigger target (or
     * whose Git integration is gone) is a logged no-op.
     */
    public void post(WorkflowRun run) {
        if (run == null || run.getTriggerKind() == null || run.getTriggerNumber() == null
                || run.getRepoOwner() == null || run.getRepoName() == null) {
            return;
        }
        try {
            GitIntegration integration = gitIntegrationService.findByName(run.getGitIntegrationName()).orElse(null);
            if (integration == null) {
                log.debug("[Run {}] No cancel notice: Git integration '{}' no longer exists",
                        run.getId(), run.getGitIntegrationName());
                return;
            }
            String body = body(language(run));
            RepositoryApiClient client = repositoryPlatformFactory.getApiClient(integration);
            if (run.getTriggerKind() == TriggerKind.PULL_REQUEST) {
                client.postPullRequestComment(run.getRepoOwner(), run.getRepoName(), run.getTriggerNumber(), body);
            } else {
                client.postIssueComment(run.getRepoOwner(), run.getRepoName(), run.getTriggerNumber(), body);
            }
        } catch (RuntimeException e) {
            log.warn("[Run {}] Failed to post the cancel notice on {}/{}#{}: {}", run.getId(),
                    run.getRepoOwner(), run.getRepoName(), run.getTriggerNumber(), e.getMessage());
        }
    }

    /** The notice in the bot's response language; English when the bot (or its language) is gone. */
    static String body(String language) {
        return "⏹️ **" + BotLanguages.text(language, "notice.cancel.title") + "**\n\n"
                + BotLanguages.text(language, "notice.cancel.body");
    }

    private String language(WorkflowRun run) {
        if (run.getBotId() == null) {
            return null;
        }
        return botService.findById(run.getBotId()).map(Bot::getLanguage).orElse(null);
    }
}
