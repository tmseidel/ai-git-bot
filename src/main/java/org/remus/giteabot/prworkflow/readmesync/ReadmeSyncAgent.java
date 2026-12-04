package org.remus.giteabot.prworkflow.readmesync;

import org.remus.giteabot.agent.shared.SystemPromptAssembler;
import org.remus.giteabot.agent.tools.ToolCatalog;
import org.remus.giteabot.ai.AiClient;
import org.remus.giteabot.prworkflow.WorkflowAgentRunner;
import org.remus.giteabot.prworkflow.WorkflowAgentSetup;
import org.remus.giteabot.prworkflow.WorkflowToolSurface;
import org.remus.giteabot.systemsettings.entity.SystemPrompt;
import org.springframework.stereotype.Component;

import java.util.Set;

/**
 * The single agent stage of the readme-sync workflow. Given the PR diff and
 * the current content of the in-scope documentation files, it applies the
 * necessary Markdown documentation changes directly into the repository
 * checkout via the {@code doc-write} / {@code doc-delete} tools.
 *
 * <p>Runs on the shared {@link WorkflowAgentRunner}, including its recovery of
 * tool calls the model narrated as text instead of emitting them.</p>
 */
@Component
public class ReadmeSyncAgent {

    public static final int BASELINE_ROUNDS = 6;
    public static final int DEFAULT_MAX_TOKENS = 8_192;

    /** The tools this workflow's own executor handles — and only these. */
    public static final Set<String> WORKFLOW_TOOLS = Set.of("doc-write", "doc-delete");

    private final ToolCatalog toolCatalog;
    private final ReadmeSyncToolExecutor toolExecutor;

    public ReadmeSyncAgent(ToolCatalog toolCatalog, ReadmeSyncToolExecutor toolExecutor) {
        this.toolCatalog = toolCatalog;
        this.toolExecutor = toolExecutor;
    }

    /**
     * @param changesApplied   number of successful {@code doc-write} /
     *                         {@code doc-delete} calls
     * @param finalAssistantText the model's final text turn (diagnostics)
     * @param budgetExhausted  whether the agent ran out of rounds
     */
    public record Result(int changesApplied, String finalAssistantText, boolean budgetExhausted) {
    }

    /**
     * Runs the readme-sync agent.
     *
     * @param aiClient     the resolved AI client for the bot
     * @param surface      the run's tool surface (own tools + read-only catalogue tools); a
     *                     {@code null} surface falls back to the workflow's own tools alone
     * @param toolContext  checkout + include-patterns binding for the doc tools
     * @param userMessage  the kickoff message (PR metadata + diff + in-scope docs)
     * @param systemPrompt operator-edited prompts (may be {@code null} → built-in default)
     * @param maxToolRounds operator-tunable cap on the number of explore/write rounds
     */
    public Result write(AiClient aiClient,
                        WorkflowToolSurface surface,
                        ReadmeSyncToolContext toolContext,
                        String userMessage,
                        SystemPrompt systemPrompt,
                        int maxToolRounds) {
        if (aiClient == null) {
            return new Result(0, "AI client unavailable", true);
        }
        WorkflowAgentSetup setup = WorkflowAgentSetup.of(aiClient, toolCatalog, surface, WORKFLOW_TOOLS,
                ReadmeSyncPromptLibrary.systemPrompt(systemPrompt, toolContext.includeGlobs().patterns()),
                SystemPromptAssembler.PromptKind.README_SYNC_AGENT);
        int maxRounds = Math.max(BASELINE_ROUNDS, Math.min(maxToolRounds, 30) + 2);
        WorkflowAgentRunner runner = setup.runner(aiClient,
                (name, args) -> toolExecutor.execute(name, args, toolContext), surface,
                maxRounds, DEFAULT_MAX_TOKENS, "readme-sync");

        WorkflowAgentRunner.Result raw = runner.run(userMessage);
        int applied = runner.successesWithNarratedRecovery(raw, WORKFLOW_TOOLS);
        return new Result(applied, raw.lastAssistantText(), raw.budgetExhausted() && applied == 0);
    }
}
