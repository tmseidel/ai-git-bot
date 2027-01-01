package org.remus.giteabot.prworkflow;

import org.remus.giteabot.agent.loop.AgentBudget;
import org.remus.giteabot.agent.shared.SystemPromptAssembler;
import org.remus.giteabot.agent.tools.ToolCatalog;
import org.remus.giteabot.agent.tools.model.ToolRole;
import org.remus.giteabot.ai.AiClient;
import org.remus.giteabot.ai.model.ToolDescriptor;
import org.remus.giteabot.config.AgentConfigProperties;

import java.util.List;
import java.util.Set;

/**
 * The tools and the system prompt of one PR-workflow agent run, resolved the same way for every
 * agent: the run's {@link WorkflowToolSurface} (own tools plus the read-only catalogue tools) or,
 * without a surface, the workflow's own tools alone; and the agent's role prompt followed by the
 * tool-protocol section {@link SystemPromptAssembler} renders for the tooling mode the
 * {@link WorkflowAgentRunner} will use — so prompt and dispatch path stay aligned.
 *
 * @param descriptors  the tool descriptors advertised to the model
 * @param systemPrompt the complete system prompt
 */
public record WorkflowAgentSetup(List<ToolDescriptor> descriptors, String systemPrompt) {

    private static final SystemPromptAssembler PROMPT_ASSEMBLER = new SystemPromptAssembler();

    public WorkflowAgentSetup {
        descriptors = List.copyOf(descriptors);
    }

    /**
     * @param surface       the run's tool surface; {@code null} means the workflow's own tools only
     * @param workflowTools the tools the workflow's own executor handles
     * @param rolePrompt    the role description (built-in or operator-edited)
     * @param promptKind    selects the native tool-protocol template
     */
    public static WorkflowAgentSetup of(AiClient aiClient,
                                        ToolCatalog toolCatalog,
                                        WorkflowToolSurface surface,
                                        Set<String> workflowTools,
                                        String rolePrompt,
                                        SystemPromptAssembler.PromptKind promptKind) {
        List<ToolDescriptor> descriptors = surface != null
                ? surface.advertised()
                : toolCatalog.nativeDescriptors(ToolRole.PR_WORKFLOW, null, workflowTools);
        Set<String> callable = surface != null ? surface.callable() : workflowTools;
        String systemPrompt = PROMPT_ASSEMBLER.assemble(rolePrompt, toolCatalog, callable,
                surface == null ? null : surface.mcpCatalog(),
                WorkflowAgentRunnerSupport.resolveMode(aiClient, descriptors), promptKind);
        return new WorkflowAgentSetup(descriptors, systemPrompt);
    }

    /**
     * A runner for this setup within the operator's shared {@code agent.budget.*} limits: the round
     * cap is {@code agent.budget.max-rounds}, every AI call passes
     * {@code agent.budget.max-tokens-per-call}, and the history is compacted once it exceeds
     * {@code agent.budget.max-history-chars} or the prompt no longer fits the context window.
     *
     * @param budget the shared budget ({@link AgentConfigProperties#getBudget()})
     */
    public WorkflowAgentRunner runner(AiClient aiClient,
                                      WorkflowAgentRunner.ToolDispatcher toolDispatcher,
                                      WorkflowToolSurface surface,
                                      AgentConfigProperties.BudgetConfig budget,
                                      String agentLabel) {
        return runner(aiClient, toolDispatcher, surface, budget, 0, agentLabel);
    }

    /**
     * Like {@link #runner(AiClient, WorkflowAgentRunner.ToolDispatcher, WorkflowToolSurface,
     * AgentConfigProperties.BudgetConfig, String)}, for a run whose work needs a known number of
     * rounds (one write per planned item): the round cap is
     * {@code max(agent.budget.max-rounds, requiredRounds)}.
     */
    public WorkflowAgentRunner runner(AiClient aiClient,
                                      WorkflowAgentRunner.ToolDispatcher toolDispatcher,
                                      WorkflowToolSurface surface,
                                      AgentConfigProperties.BudgetConfig budget,
                                      int requiredRounds,
                                      String agentLabel) {
        return new WorkflowAgentRunner(aiClient, toolDispatcher, surface, descriptors, systemPrompt,
                new AgentBudget(Math.max(budget.getMaxRounds(), requiredRounds), budget.getMaxContextRounds(),
                        budget.getMaxValidationRetries(), budget.getMaxTokensPerCall(),
                        budget.getMaxToolResultChars(), budget.getMaxHistoryChars(),
                        budget.getProactiveCompactionThreshold()),
                agentLabel);
    }
}
