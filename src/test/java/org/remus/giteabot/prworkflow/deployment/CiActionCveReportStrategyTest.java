package org.remus.giteabot.prworkflow.deployment;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.remus.giteabot.admin.BotRepository;
import org.remus.giteabot.admin.RepositoryPlatformFactory;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.admin.entity.GitIntegration;
import org.remus.giteabot.prworkflow.config.entity.DeploymentTarget;
import org.remus.giteabot.prworkflow.deployment.model.DeploymentRequest;
import org.remus.giteabot.prworkflow.deployment.model.DeploymentResult;
import org.remus.giteabot.prworkflow.deployment.model.DeploymentStatus;
import org.remus.giteabot.prworkflow.deployment.model.DeploymentStrategyType;
import org.remus.giteabot.prworkflow.entity.PrWorkflowRun;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.model.RepositoryType;
import org.remus.giteabot.repository.model.WorkflowDispatchRequest;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CiActionCveReportStrategyTest {

    private static final String CONFIG = """
            {"workflowRef":"cve-scan.yml","pollIntervalSeconds":15,
             "inputs":{"base_sha":"{baseSha}","head_sha":"{headSha}","head_ref":"{headRef}","pr_number":"{prNumber}",
                       "report_url":"{reportUploadUrl}","status_url":"{callbackUrl}"}}
            """;

    private final BotRepository botRepository = mock(BotRepository.class);
    private final RepositoryPlatformFactory repositoryPlatformFactory = mock(RepositoryPlatformFactory.class);
    private final RepositoryApiClient apiClient = mock(RepositoryApiClient.class);
    private final CiActionCveReportStrategy strategy =
            new CiActionCveReportStrategy(new CiWorkflowDispatcher(botRepository, repositoryPlatformFactory));

    private DeploymentRequest request(String configJson) {
        DeploymentTarget target = new DeploymentTarget();
        target.setName("cve-scan");
        target.setStrategyType(DeploymentStrategyType.CI_ACTION_CVE_REPORT);
        target.setConfigJson(configJson);
        PrWorkflowRun run = new PrWorkflowRun();
        run.setId(42L);
        run.setBotId(7L);
        run.setCallbackSecret("cbsecret");
        run.setStartedAt(Instant.now());
        return new DeploymentRequest(run, target, "acme", "web", 5L, "headsha1", "feature/x",
                "https://bot/api/workflow-callback/42/cbsecret", "basesha1", "main", "develop",
                "https://bot/api/workflow-report/42/cbsecret");
    }

    @Test
    void typeKeyAndWaitingModel() {
        assertThat(strategy.typeKey()).isEqualTo(DeploymentStrategyType.CI_ACTION_CVE_REPORT);
        assertThat(strategy.awaitsCallback()).isFalse();
    }

    @Test
    void dispatchesFromTheDefaultBranchWithPinnedCommitsAndUrls() {
        Bot bot = new Bot();
        bot.setName("bot");
        GitIntegration integration = new GitIntegration();
        integration.setId(99L);
        integration.setProviderType(RepositoryType.GITEA);
        bot.setGitIntegration(integration);
        when(botRepository.findByIdWithIntegrations(7L)).thenReturn(Optional.of(bot));
        when(repositoryPlatformFactory.getApiClient(any())).thenReturn(apiClient);
        when(apiClient.dispatchWorkflow(any())).thenReturn("run-1");

        DeploymentResult result = strategy.trigger(request(CONFIG));

        assertThat(result.status()).isEqualTo(DeploymentStatus.PENDING);
        ArgumentCaptor<WorkflowDispatchRequest> captor = ArgumentCaptor.forClass(WorkflowDispatchRequest.class);
        verify(apiClient).dispatchWorkflow(captor.capture());
        WorkflowDispatchRequest dispatched = captor.getValue();
        assertThat(dispatched.gitRef()).isEqualTo("refs/heads/develop");
        assertThat(dispatched.inputs())
                .containsEntry("base_sha", "basesha1")
                .containsEntry("head_sha", "headsha1")
                .containsEntry("head_ref", "feature/x")
                .containsEntry("pr_number", "5")
                .containsEntry("report_url", "https://bot/api/workflow-report/42/cbsecret")
                .containsEntry("status_url", "https://bot/api/workflow-callback/42/cbsecret");

        // The poller understands the handle, and the upload endpoint finds the pinned commits.
        assertThat(CiActionTriggerStrategy.parseHandle(result.handleJson())).isPresent();
        assertThat(CiActionCveReportStrategy.pinnedCommits(result.handleJson()))
                .contains(new CiActionCveReportStrategy.PinnedCommits("basesha1", "headsha1"));
        assertThat(result.handleJson()).doesNotContain("cbsecret");
    }

    @Test
    void anUnsupportedProviderIsRejected() {
        Bot bot = new Bot();
        bot.setName("bot");
        GitIntegration integration = new GitIntegration();
        integration.setId(99L);
        integration.setProviderType(RepositoryType.AZURE_DEVOPS);
        bot.setGitIntegration(integration);
        when(botRepository.findByIdWithIntegrations(7L)).thenReturn(Optional.of(bot));
        when(repositoryPlatformFactory.getApiClient(any())).thenReturn(apiClient);
        when(apiClient.dispatchWorkflow(any())).thenThrow(new UnsupportedOperationException("no"));

        assertThat(strategy.trigger(request(CONFIG)).status()).isEqualTo(DeploymentStatus.REJECTED);
    }

    @Test
    void validatesTheConfiguration() {
        assertThat(CiActionCveReportStrategy.configErrors(CONFIG)).isEmpty();
        assertThat(CiActionCveReportStrategy.configErrors("{}"))
                .anyMatch(e -> e.contains("workflowRef"))
                .anyMatch(e -> e.contains("{reportUploadUrl}"));
        assertThat(CiActionCveReportStrategy.configErrors("not json")).singleElement()
                .satisfies(e -> assertThat(e).contains("not valid JSON"));
        assertThat(CiActionCveReportStrategy.configErrors("""
                {"workflowRef":"x.yml","refTemplate":"refs/heads/{mainBranch}",
                 "inputs":{"report_url":"{reportUploadUrl}","other":"{nope}"}}
                """))
                .anyMatch(e -> e.contains("{mainBranch}"))
                .anyMatch(e -> e.contains("{nope}"));
    }

    @Test
    void warnsWhenTheJobComesFromThePullRequestBranch() {
        assertThat(CiActionCveReportStrategy.configWarnings(CONFIG)).isEmpty();
        assertThat(CiActionCveReportStrategy.configWarnings(
                "{\"workflowRef\":\"x.yml\",\"refTemplate\":\"refs/heads/{headRef}\"}")).hasSize(1);
        assertThat(CiActionCveReportStrategy.configWarnings(
                "{\"workflowRef\":\"x.yml\",\"refTemplate\":\"refs/pull/{prNumber}/head\"}")).hasSize(1);
        assertThat(CiActionCveReportStrategy.configWarnings(
                "{\"workflowRef\":\"x.yml\",\"refTemplate\":\"refs/heads/{defaultBranch}\"}")).isEmpty();
    }

    @Test
    void pinnedCommitsIgnoreOtherHandles() {
        assertThat(CiActionCveReportStrategy.pinnedCommits("{\"strategy\":\"CI_ACTION\"}")).isEmpty();
        assertThat(CiActionCveReportStrategy.pinnedCommits(null)).isEmpty();
        assertThat(CiActionCveReportStrategy.pinnedCommits("garbage")).isEmpty();
    }
}
