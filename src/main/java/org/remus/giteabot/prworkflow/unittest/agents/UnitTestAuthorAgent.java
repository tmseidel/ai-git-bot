package org.remus.giteabot.prworkflow.unittest.agents;

import org.remus.giteabot.agent.shared.SystemPromptAssembler;
import org.remus.giteabot.agent.tools.ToolCatalog;
import org.remus.giteabot.ai.AiClient;
import org.remus.giteabot.prworkflow.WorkflowAgentRunner;
import org.remus.giteabot.prworkflow.WorkflowAgentSetup;
import org.remus.giteabot.prworkflow.WorkflowToolSurface;
import org.remus.giteabot.prworkflow.unittest.tools.UnitTestToolContext;
import org.remus.giteabot.prworkflow.unittest.tools.UnitTestToolExecutor;
import org.remus.giteabot.systemsettings.entity.SystemPrompt;
import org.springframework.stereotype.Component;

import java.util.Set;

/**
 * The single agent stage of the unit-test-author workflow. Given the PR diff
 * and the changed production files, it writes focused unit tests directly into
 * the repository checkout via the {@code unit-test-write} tool.
 *
 * <p>Runs on the shared {@link WorkflowAgentRunner}, including its recovery of
 * tool calls the model narrated as text instead of emitting them; unlike the
 * E2E author it works on the real checkout and persists {@code UnitTestCase} rows.</p>
 */
@Component
public class UnitTestAuthorAgent {

    public static final int BASELINE_ROUNDS = 6;
    public static final int DEFAULT_MAX_TOKENS = 8_192;

    /** The tools this workflow's own executor handles — and only these. */
    public static final Set<String> WORKFLOW_TOOLS = Set.of("unit-test-write");

    private final ToolCatalog toolCatalog;
    private final UnitTestToolExecutor toolExecutor;

    public UnitTestAuthorAgent(ToolCatalog toolCatalog, UnitTestToolExecutor toolExecutor) {
        this.toolCatalog = toolCatalog;
        this.toolExecutor = toolExecutor;
    }

    /**
     * @param filesWritten       number of successful {@code unit-test-write} calls
     * @param finalAssistantText the model's final text turn (diagnostics)
     * @param budgetExhausted    whether the agent ran out of rounds
     */
    public record Result(int filesWritten, String finalAssistantText, boolean budgetExhausted) {
        public boolean wroteAnything() {
            return filesWritten > 0;
        }
    }

    /**
     * Runs the author agent.
     *
     * @param aiClient     the resolved AI client for the bot
     * @param surface      the run's tool surface (own tools + read-only catalogue tools); a
     *                     {@code null} surface falls back to the workflow's own tools alone
     * @param toolContext  suite + checkout + framework binding for the writer tool
     * @param userMessage  the kickoff message (PR metadata + diff + changed files)
     * @param systemPrompt operator-edited prompts (may be {@code null} → defaults)
     * @param maxTestCases hard upper bound on the number of files to generate
     */
    public Result write(AiClient aiClient,
                        WorkflowToolSurface surface,
                        UnitTestToolContext toolContext,
                        String userMessage,
                        SystemPrompt systemPrompt,
                        int maxTestCases) {
        if (aiClient == null) {
            return new Result(0, "AI client unavailable", true);
        }
        WorkflowAgentSetup setup = WorkflowAgentSetup.of(aiClient, toolCatalog, surface, WORKFLOW_TOOLS,
                UnitTestPromptLibrary.authorSystemPromptOrDefault(systemPrompt, toolContext.framework()),
                SystemPromptAssembler.PromptKind.UNIT_TEST_AUTHOR_AGENT);
        int maxRounds = Math.max(BASELINE_ROUNDS, Math.min(maxTestCases, 12) + 2);
        WorkflowAgentRunner runner = setup.runner(aiClient,
                (name, args) -> toolExecutor.execute(name, args, toolContext), surface,
                maxRounds, DEFAULT_MAX_TOKENS, "unit-test-author");

        WorkflowAgentRunner.Result raw = runner.run(userMessage);
        int writes = runner.successesWithNarratedRecovery(raw, WORKFLOW_TOOLS);

        boolean exhausted = raw.budgetExhausted() && writes == 0;
        return new Result(writes, raw.lastAssistantText(), exhausted);
    }
}

