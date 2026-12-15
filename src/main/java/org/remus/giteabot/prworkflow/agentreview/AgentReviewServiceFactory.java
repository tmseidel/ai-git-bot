package org.remus.giteabot.prworkflow.agentreview;

import lombok.RequiredArgsConstructor;

import org.remus.giteabot.admin.AiClientFactory;
import org.remus.giteabot.admin.RepositoryPlatformFactory;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.agent.codeexecution.PythonExecutionService;
import org.remus.giteabot.agent.session.AgentSessionService;
import org.remus.giteabot.agent.tools.ToolCatalog;
import org.remus.giteabot.agent.tools.ToolExecutionService;
import org.remus.giteabot.agent.validation.WorkspaceService;
import org.remus.giteabot.ai.AiClient;
import org.remus.giteabot.config.AgentConfigProperties;
import org.remus.giteabot.config.ReviewCommentProperties;
import org.remus.giteabot.eventhook.EventHookPublisher;
import org.remus.giteabot.learning.context.LearningContextProvider;
import org.remus.giteabot.mcp.McpOrchestrationService;
import org.remus.giteabot.mcp.McpToolCatalog;
import org.remus.giteabot.prworkflow.agentreview.model.AgentReviewContext;
import org.remus.giteabot.repository.RepositoryPlatform;
import org.remus.giteabot.review.structured.ReviewLookupToolExecutor;
import org.remus.giteabot.review.structured.ReviewSnapshotService;
import org.remus.giteabot.review.structured.ReviewSubmissionToolExecutor;
import org.remus.giteabot.review.structured.StructuredReviewService;
import org.remus.giteabot.systemsettings.BotToolSelectionService;
import org.remus.giteabot.systemsettings.McpToolSelectionService;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class AgentReviewServiceFactory {

    private final AiClientFactory aiClientFactory;
    private final RepositoryPlatformFactory repositoryPlatformFactory;
    private final PythonExecutionService pythonExecution;
    private final McpToolSelectionService mcpToolSelectionService;
    private final McpOrchestrationService mcpOrchestrationService;
    private final BotToolSelectionService botToolSelectionService;
    private final AgentSessionService agentSessionService;
    private final ToolExecutionService toolExecutionService;
    private final ToolCatalog toolCatalog;
    private final WorkspaceService workspaceService;
    private final AgentConfigProperties agentConfig;
    private final EventHookPublisher eventHookPublisher;
    private final StructuredReviewService structuredReviewService;
    private final ReviewSubmissionToolExecutor submissionToolExecutor;
    private final ReviewPublisher reviewPublisher;
    private final ReviewSnapshotService reviewSnapshotService;
    private final ReviewLookupToolExecutor reviewLookup;
    private final ReviewCommentProperties commentProperties;
    private final LearningContextProvider learningContextProvider;
    private final AgentReviewLearningSettingsResolver learningSettingsResolver;

    public AgentReviewService create(Bot bot) {
        if (bot.getSystemPrompt() == null) {
            throw new IllegalStateException("Bot must have a system prompt assigned");
        }
        AiClient aiClient = AiClientFactory.inBotLanguage(
                aiClientFactory.getClient(bot.getAiIntegration()), bot);
        RepositoryPlatform platform = repositoryPlatformFactory.getPlatform(bot.getGitIntegration());
        McpToolCatalog mcpToolCatalog = mcpToolSelectionService.filterCatalogForPrompt(
                bot.getMcpConfiguration(),
                mcpOrchestrationService.discoverTools(bot.getMcpConfiguration()));

        int contextWindowTokens = bot.getAiIntegration() != null
                ? bot.getAiIntegration().getContextWindowTokens() : 200_000;
        AgentReviewContext context = new AgentReviewContext(
                platform,
                aiClient,
                bot.getSystemPrompt().getReviewAgentSystemPrompt(),
                bot.getMcpConfiguration(),
                mcpToolCatalog,
                botToolSelectionService.allowedBuiltinTools(bot.getToolConfiguration()),
                contextWindowTokens);

        return new AgentReviewService(context, agentSessionService, toolExecutionService,
                toolCatalog, workspaceService, agentConfig, mcpOrchestrationService,
                bot, eventHookPublisher, pythonExecution, structuredReviewService,
                submissionToolExecutor, reviewSnapshotService, reviewLookup, commentProperties,
                reviewPublisher,
                // Rechecked during a run: switching learning off stops a run that uses lessons.
                new AgentReviewLessons(learningContextProvider,
                        () -> learningSettingsResolver.resolve(bot)));
    }
}
