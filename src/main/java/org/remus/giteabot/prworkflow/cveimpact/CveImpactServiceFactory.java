package org.remus.giteabot.prworkflow.cveimpact;

import lombok.RequiredArgsConstructor;
import org.remus.giteabot.admin.RepositoryPlatformFactory;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.agent.validation.WorkspaceService;
import org.remus.giteabot.prworkflow.PrWorkflowRunService;
import org.remus.giteabot.prworkflow.config.DeploymentTargetService;
import org.remus.giteabot.prworkflow.deployment.DeploymentCallbackNotifier;
import org.remus.giteabot.prworkflow.deployment.DeploymentOrchestrator;
import org.springframework.stereotype.Component;

/**
 * Factory for per-bot {@link CveImpactService} instances: resolves the bot's Git client and wires
 * the shared singletons, mirroring {@code I18nCoverageServiceFactory}. No AI client — the
 * comparison is deterministic.
 */
@Component
@RequiredArgsConstructor
public class CveImpactServiceFactory {

    private final RepositoryPlatformFactory repositoryPlatformFactory;
    private final DeploymentOrchestrator deploymentOrchestrator;
    private final DeploymentTargetService deploymentTargetService;
    private final DeploymentCallbackNotifier callbackNotifier;
    private final PrWorkflowRunService runService;
    private final WorkspaceService workspaceService;
    private final CveImpactRecorder recorder;

    public CveImpactService create(Bot bot) {
        return new CveImpactService(repositoryPlatformFactory.getApiClient(bot.getGitIntegration()),
                deploymentOrchestrator, deploymentTargetService, callbackNotifier, runService, workspaceService,
                recorder);
    }
}
