package org.remus.giteabot.prworkflow.cveimpact;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.admin.BotRepository;
import org.remus.giteabot.admin.RepositoryPlatformFactory;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.admin.entity.GitIntegration;
import org.remus.giteabot.prworkflow.PrWorkflowRunRepository;
import org.remus.giteabot.prworkflow.PrWorkflowRunService;
import org.remus.giteabot.prworkflow.entity.PrWorkflowRun;
import org.remus.giteabot.prworkflow.model.PrWorkflowRunStatus;
import org.remus.giteabot.repository.RepositoryApiClient;

import java.util.List;
import java.util.Optional;
import org.remus.giteabot.config.BotLanguages;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CveImpactRestartRecoveryTest {

    @Test
    void failsWaitingCveRunsWithAResumeHintAndLeavesOtherWorkflowsAlone() {
        PrWorkflowRunRepository runRepository = mock(PrWorkflowRunRepository.class);
        PrWorkflowRunService runService = mock(PrWorkflowRunService.class);
        BotRepository botRepository = mock(BotRepository.class);
        RepositoryPlatformFactory platformFactory = mock(RepositoryPlatformFactory.class);
        RepositoryApiClient client = mock(RepositoryApiClient.class);

        PrWorkflowRun cve = new PrWorkflowRun();
        cve.setId(1L);
        cve.setBotId(7L);
        cve.setRepoOwner("acme");
        cve.setRepoName("web");
        cve.setPrNumber(5L);
        cve.setWorkflowKey(CveImpactWorkflow.KEY);
        PrWorkflowRun e2e = new PrWorkflowRun();
        e2e.setId(2L);
        e2e.setWorkflowKey("e2e-test");
        when(runRepository.findByStatusOrderByStartedAtAsc(PrWorkflowRunStatus.WAITING_DEPLOY))
                .thenReturn(List.of(cve, e2e));
        Bot bot = new Bot();
        bot.setGitIntegration(new GitIntegration());
        when(botRepository.findByIdWithIntegrations(7L)).thenReturn(Optional.of(bot));
        when(platformFactory.getApiClient(any())).thenReturn(client);

        new CveImpactRestartRecovery(runRepository, runService, botRepository, platformFactory)
                .failRunsInterruptedByRestart();

        verify(runService).complete(eq(1L), eq(PrWorkflowRunStatus.FAILED), contains("@bot cve-impact"));
        verify(runService, never()).complete(eq(2L), any(), any());
        verify(client).postPullRequestComment(eq("acme"), eq("web"), eq(5L), contains("@bot cve-impact"));
        verify(client, never()).postPullRequestComment(anyString(), anyString(), anyLong(), contains("e2e"));
    }

    @Test
    void postsTheRestartNoticeInTheBotsLanguage() {
        PrWorkflowRunRepository runRepository = mock(PrWorkflowRunRepository.class);
        PrWorkflowRunService runService = mock(PrWorkflowRunService.class);
        BotRepository botRepository = mock(BotRepository.class);
        RepositoryPlatformFactory platformFactory = mock(RepositoryPlatformFactory.class);
        RepositoryApiClient client = mock(RepositoryApiClient.class);
        PrWorkflowRun cve = new PrWorkflowRun();
        cve.setId(1L);
        cve.setBotId(7L);
        cve.setRepoOwner("acme");
        cve.setRepoName("web");
        cve.setPrNumber(5L);
        cve.setWorkflowKey(CveImpactWorkflow.KEY);
        when(runRepository.findByStatusOrderByStartedAtAsc(PrWorkflowRunStatus.WAITING_DEPLOY)).thenReturn(List.of(cve));
        Bot bot = new Bot();
        bot.setLanguage("pl");
        bot.setGitIntegration(new GitIntegration());
        when(botRepository.findByIdWithIntegrations(7L)).thenReturn(Optional.of(bot));
        when(platformFactory.getApiClient(any())).thenReturn(client);

        new CveImpactRestartRecovery(runRepository, runService, botRepository, platformFactory)
                .failRunsInterruptedByRestart();

        verify(runService).complete(1L, PrWorkflowRunStatus.FAILED, CveImpactRestartRecovery.SUMMARY);
        verify(client).postPullRequestComment(eq("acme"), eq("web"), eq(5L), contains(
                BotLanguages.text("pl", "prWorkflow.cveImpact.restarted", "`@bot cve-impact`")));
        verify(client, never()).postPullRequestComment(anyString(), anyString(), anyLong(), contains("restarted"));
    }
}
