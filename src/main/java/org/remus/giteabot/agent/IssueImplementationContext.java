package org.remus.giteabot.agent;

import org.remus.giteabot.ai.AiClient;
import org.remus.giteabot.mcp.McpOrchestrationService;
import org.remus.giteabot.mcp.McpToolCatalog;
import org.remus.giteabot.repository.RepositoryPlatform;
import org.remus.giteabot.systemsettings.entity.McpConfiguration;

import java.util.Set;

/**
 * Per-bot collaborators and settings needed by the coding issue implementation agent.
 * <p>
 * Keeping these values together prevents the agent service constructor from growing every
 * time another bot-specific dependency is added.
 *
 * @param allowedBuiltinTools whitelist of built-in tool names enabled for this bot;
 *                            {@code null} disables filtering (legacy/test use).
 * @param language            the bot's response language for its fixed notices (#688);
 *                            {@code null} writes them in English
 */
public record IssueImplementationContext(
        RepositoryPlatform repositoryPlatform,
        AiClient aiClient,
        String issueAgentSystemPrompt,
        McpOrchestrationService mcpOrchestrationService,
        McpConfiguration mcpConfiguration,
        McpToolCatalog mcpToolCatalog,
        Set<String> allowedBuiltinTools,
        int contextWindowTokens,
        String language
) {

    public IssueImplementationContext {
        mcpToolCatalog = mcpToolCatalog != null ? mcpToolCatalog : McpToolCatalog.empty();
    }
}


