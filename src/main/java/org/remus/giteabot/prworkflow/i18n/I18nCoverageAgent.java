package org.remus.giteabot.prworkflow.i18n;

import org.remus.giteabot.agent.shared.SystemPromptAssembler;
import org.remus.giteabot.agent.tools.ToolCatalog;
import org.remus.giteabot.ai.AiClient;
import org.remus.giteabot.prworkflow.WorkflowAgentRunner;
import org.remus.giteabot.prworkflow.WorkflowAgentSetup;
import org.remus.giteabot.prworkflow.WorkflowToolSurface;
import org.remus.giteabot.systemsettings.entity.SystemPrompt;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

/**
 * The single agent stage of the i18n-coverage workflow. Given the PR diff, the
 * configured baseline locale and a per-locale coverage report, it drafts the
 * missing translations and removes stale keys directly in the repository
 * checkout via the {@code i18n-write} / {@code i18n-delete} tools.
 *
 * <p>Runs on the shared {@link WorkflowAgentRunner}, including its recovery of
 * tool calls the model narrated as text instead of emitting them.</p>
 */
@Component
public class I18nCoverageAgent {

    public static final int BASELINE_ROUNDS = 6;
    public static final int DEFAULT_MAX_TOKENS = 8_192;

    /** The tools this workflow's own executor handles — and only these. */
    public static final Set<String> WORKFLOW_TOOLS = Set.of("i18n-write", "i18n-delete");

    private final ToolCatalog toolCatalog;
    private final I18nToolExecutor toolExecutor;

    public I18nCoverageAgent(ToolCatalog toolCatalog, I18nToolExecutor toolExecutor) {
        this.toolCatalog = toolCatalog;
        this.toolExecutor = toolExecutor;
    }

    /**
     * @param changesApplied     number of successful {@code i18n-write} /
     *                           {@code i18n-delete} calls
     * @param finalAssistantText the model's final text turn (diagnostics)
     * @param budgetExhausted    whether the agent ran out of rounds
     */
    public record Result(int changesApplied, String finalAssistantText, boolean budgetExhausted) {
    }

    /**
     * Runs the i18n-coverage agent.
     *
     * @param aiClient       the resolved AI client for the bot
     * @param surface        the run's tool surface (own tools + read-only catalogue tools); a
     *                       {@code null} surface falls back to the workflow's own tools alone
     * @param toolContext    checkout + include-patterns binding for the i18n tools
     * @param userMessage    the kickoff message (PR metadata + diff + coverage report)
     * @param systemPrompt   operator-edited prompts (may be {@code null} → built-in default)
     * @param includePatterns the configured i18n include patterns (for the protocol suffix)
     * @param baselineLocale the configured baseline locale (for the protocol suffix)
     * @param maxToolRounds  operator-tunable cap on the number of explore/write rounds
     */
    public Result generate(AiClient aiClient,
                           WorkflowToolSurface surface,
                           I18nCoverageToolContext toolContext,
                           String userMessage,
                           SystemPrompt systemPrompt,
                           List<String> includePatterns,
                           String baselineLocale,
                           int maxToolRounds) {
        if (aiClient == null) {
            return new Result(0, "AI client unavailable", true);
        }
        WorkflowAgentSetup setup = WorkflowAgentSetup.of(aiClient, toolCatalog, surface, WORKFLOW_TOOLS,
                I18nCoveragePromptLibrary.systemPrompt(systemPrompt, includePatterns, baselineLocale),
                SystemPromptAssembler.PromptKind.I18N_COVERAGE_AGENT);
        int maxRounds = Math.max(BASELINE_ROUNDS, Math.min(maxToolRounds, 30) + 2);
        WorkflowAgentRunner runner = setup.runner(aiClient,
                (name, args) -> toolExecutor.execute(name, args, toolContext), surface,
                maxRounds, DEFAULT_MAX_TOKENS, "i18n-coverage");

        WorkflowAgentRunner.Result raw = runner.run(userMessage);
        int applied = runner.successesWithNarratedRecovery(raw, WORKFLOW_TOOLS);
        return new Result(applied, raw.lastAssistantText(), raw.budgetExhausted() && applied == 0);
    }
}
