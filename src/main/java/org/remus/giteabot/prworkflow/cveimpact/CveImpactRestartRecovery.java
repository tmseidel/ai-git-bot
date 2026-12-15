package org.remus.giteabot.prworkflow.cveimpact;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.admin.BotRepository;
import org.remus.giteabot.admin.RepositoryPlatformFactory;
import org.remus.giteabot.config.BotLanguages;
import org.remus.giteabot.prworkflow.PrWorkflowRunRepository;
import org.remus.giteabot.prworkflow.PrWorkflowRunService;
import org.remus.giteabot.prworkflow.entity.PrWorkflowRun;
import org.remus.giteabot.prworkflow.model.PrWorkflowRunStatus;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * A {@code cve-impact} run waits for its CI job in memory. After a restart nothing waits for it
 * any more, so on startup every {@code cve-impact} run still in {@code WAITING_DEPLOY} is completed
 * as {@code FAILED}, with a PR comment telling how to resume: {@code @bot cve-impact} re-runs the
 * workflow, which dispatches a new scan. The comment is in the bot's response language; the run
 * summary stays English.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CveImpactRestartRecovery {

    static final String SUMMARY = "Bot restarted while waiting for the CVE scan — comment `@bot cve-impact` to resume.";

    private final PrWorkflowRunRepository runRepository;
    private final PrWorkflowRunService runService;
    private final BotRepository botRepository;
    private final RepositoryPlatformFactory repositoryPlatformFactory;

    @EventListener(ApplicationReadyEvent.class)
    public void failRunsInterruptedByRestart() {
        for (PrWorkflowRun run : runRepository.findByStatusOrderByStartedAtAsc(PrWorkflowRunStatus.WAITING_DEPLOY)) {
            if (!CveImpactWorkflow.KEY.equals(run.getWorkflowKey())) {
                continue;
            }
            try {
                runService.complete(run.getId(), PrWorkflowRunStatus.FAILED, SUMMARY);
                notifyPullRequest(run);
                log.info("cve-impact: run id={} for PR #{} was waiting when the bot stopped; marked FAILED",
                        run.getId(), run.getPrNumber());
            } catch (RuntimeException e) {
                log.warn("cve-impact: could not fail interrupted run id={}: {}", run.getId(), e.getMessage());
            }
        }
    }

    private void notifyPullRequest(PrWorkflowRun run) {
        botRepository.findByIdWithIntegrations(run.getBotId())
                .filter(bot -> bot.getGitIntegration() != null)
                .ifPresent(bot -> {
                    try {
                        repositoryPlatformFactory.getApiClient(bot.getGitIntegration()).postPullRequestComment(
                                run.getRepoOwner(), run.getRepoName(), run.getPrNumber(),
                                CveImpactSummaryRenderer.renderFailed(run.getPrNumber(),
                                        BotLanguages.text(bot.getLanguage(), "prWorkflow.cveImpact.restarted",
                                                "`@bot cve-impact`"), bot.getLanguage()));
                    } catch (RuntimeException e) {
                        log.debug("cve-impact: restart notice for PR #{} failed: {}", run.getPrNumber(), e.getMessage());
                    }
                });
    }
}
