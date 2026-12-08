package org.remus.giteabot.prworkflow.cveimpact;

import org.remus.giteabot.agent.shared.SystemPromptAssembler;
import org.remus.giteabot.agent.tools.ToolCatalog;
import org.remus.giteabot.ai.AiClient;
import org.remus.giteabot.config.AgentConfigProperties;
import org.remus.giteabot.prworkflow.WorkflowAgentRunner;
import org.remus.giteabot.prworkflow.WorkflowAgentSetup;
import org.remus.giteabot.prworkflow.WorkflowToolSurface;
import org.springframework.stereotype.Component;

import java.util.Set;

/**
 * The AI stage of the {@code cve-impact} workflow (#619, release 2). For the findings of the head
 * scan whose ecosystem the pull request changes, it judges from the code whether the change makes
 * the software affected or mitigates the vulnerability, through the {@code cve-impact-*} tools of
 * {@link CveImpactToolExecutor} plus the read-only tools of the run's {@link WorkflowToolSurface}.
 *
 * <p>Runs on the shared {@link WorkflowAgentRunner}, including its recovery of tool calls the model
 * narrated as text.</p>
 */
@Component
public class CveImpactAgent {

    /** The tools this workflow's own executor handles — and only these. */
    public static final Set<String> WORKFLOW_TOOLS = Set.of(
            CveImpactToolExecutor.CANDIDATES, CveImpactToolExecutor.VERDICT, CveImpactToolExecutor.COMPLETE);

    private final ToolCatalog toolCatalog;
    private final CveImpactToolExecutor toolExecutor;
    private final AgentConfigProperties agentConfig;

    public CveImpactAgent(ToolCatalog toolCatalog, CveImpactToolExecutor toolExecutor, AgentConfigProperties agentConfig) {
        this.toolCatalog = toolCatalog;
        this.toolExecutor = toolExecutor;
        this.agentConfig = agentConfig;
    }

    /**
     * @param finalAssistantText the model's final text turn (diagnostics)
     * @param budgetExhausted    whether the agent ran out of rounds
     */
    public record Result(String finalAssistantText, boolean budgetExhausted) {
    }

    /**
     * Runs the agent; the verdicts end up in {@code toolContext}.
     *
     * @param surface the run's tool surface; {@code null} offers the workflow's own tools only
     */
    public Result assess(AiClient aiClient,
                         WorkflowToolSurface surface,
                         CveImpactToolContext toolContext,
                         String userMessage) {
        if (aiClient == null) {
            return new Result("AI client unavailable", true);
        }
        WorkflowAgentSetup setup = WorkflowAgentSetup.of(aiClient, toolCatalog, surface, WORKFLOW_TOOLS,
                CveImpactPromptLibrary.systemPrompt(), SystemPromptAssembler.PromptKind.CVE_IMPACT_AGENT);
        WorkflowAgentRunner runner = setup.runner(aiClient,
                (name, args) -> toolExecutor.execute(name, args, toolContext), surface,
                agentConfig.getBudget(), "cve-impact");
        WorkflowAgentRunner.Result raw = runner.run(userMessage);
        runner.successesWithNarratedRecovery(raw, WORKFLOW_TOOLS);
        return new Result(raw.lastAssistantText(), raw.budgetExhausted());
    }
}
