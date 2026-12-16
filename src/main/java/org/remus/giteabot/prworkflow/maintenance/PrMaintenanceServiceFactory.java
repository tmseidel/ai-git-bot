package org.remus.giteabot.prworkflow.maintenance;

import org.remus.giteabot.admin.AgentServiceFactory;
import org.remus.giteabot.admin.RepositoryPlatformFactory;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.agent.validation.WorkspaceService;
import org.remus.giteabot.repository.RepositoryPlatform;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Factory for per-bot {@link PrMaintenanceService} instances. The conflict resolution is done by the
 * bot's coding agent, the same {@code IssueImplementationService} the issue workflow uses; it is
 * created lazily, so a run that merges without conflicts builds no AI client.
 */
@Component
public class PrMaintenanceServiceFactory {

    private final AgentServiceFactory agentServiceFactory;
    private final RepositoryPlatformFactory repositoryPlatformFactory;
    private final WorkspaceService workspaceService;
    private final int historyTimeoutSeconds;

    public PrMaintenanceServiceFactory(AgentServiceFactory agentServiceFactory,
                                       RepositoryPlatformFactory repositoryPlatformFactory,
                                       WorkspaceService workspaceService,
                                       @Value("${giteabot.workspaces.clone-timeout-seconds:300}")
                                       int historyTimeoutSeconds) {
        this.agentServiceFactory = agentServiceFactory;
        this.repositoryPlatformFactory = repositoryPlatformFactory;
        this.workspaceService = workspaceService;
        this.historyTimeoutSeconds = historyTimeoutSeconds;
    }

    public PrMaintenanceService create(Bot bot) {
        RepositoryPlatform platform = repositoryPlatformFactory.getPlatform(bot.getGitIntegration());
        return new PrMaintenanceService(platform,
                () -> agentServiceFactory.createIssueImplementationService(bot),
                workspaceService, historyTimeoutSeconds);
    }
}
