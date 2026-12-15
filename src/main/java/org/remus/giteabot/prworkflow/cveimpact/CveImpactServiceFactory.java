package org.remus.giteabot.prworkflow.cveimpact;

import lombok.RequiredArgsConstructor;
import org.remus.giteabot.admin.AiClientFactory;
import org.remus.giteabot.admin.AiIntegrationConcurrencyLimiter;
import org.remus.giteabot.admin.RepositoryPlatformFactory;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.agent.validation.WorkspaceService;
import org.remus.giteabot.prworkflow.PrWorkflowRunService;
import org.remus.giteabot.prworkflow.WorkflowToolSurfaceFactory;
import org.remus.giteabot.prworkflow.config.DeploymentTargetService;
import org.remus.giteabot.prworkflow.deployment.DeploymentCallbackNotifier;
import org.remus.giteabot.prworkflow.deployment.DeploymentOrchestrator;
import org.remus.giteabot.repository.RepositoryPlatform;
import org.springframework.stereotype.Component;

/**
 * Factory for per-bot {@link CveImpactService} instances: resolves the bot's Git client and wires
 * the shared singletons, mirroring {@code I18nCoverageServiceFactory}. The AI client is resolved
 * only when the assessment has candidates to judge.
 */
@Component
@RequiredArgsConstructor
public class CveImpactServiceFactory {

    private final RepositoryPlatformFactory repositoryPlatformFactory;
    private final AiClientFactory aiClientFactory;
    private final AiIntegrationConcurrencyLimiter concurrencyLimiter;
    private final DeploymentOrchestrator deploymentOrchestrator;
    private final DeploymentTargetService deploymentTargetService;
    private final DeploymentCallbackNotifier callbackNotifier;
    private final PrWorkflowRunService runService;
    private final WorkspaceService workspaceService;
    private final CveImpactRecorder recorder;
    private final CveImpactAgent agent;
    private final WorkflowToolSurfaceFactory surfaceFactory;

    public CveImpactService create(Bot bot) {
        RepositoryPlatform platform = repositoryPlatformFactory.getPlatform(bot.getGitIntegration());
        CveImpactAssessment assessment = new CveImpactAssessment(platform,
                () -> bot.getAiIntegration() == null ? null : AiClientFactory.inBotLanguage(
                        aiClientFactory.getClient(bot.getAiIntegration()), bot),
                bot, recorder, workspaceService, surfaceFactory, agent, concurrencyLimiter);
        return new CveImpactService(platform.getClient(), deploymentOrchestrator, deploymentTargetService,
                callbackNotifier, runService, workspaceService, recorder, assessment);
    }
}
