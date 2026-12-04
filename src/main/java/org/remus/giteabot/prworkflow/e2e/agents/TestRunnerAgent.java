package org.remus.giteabot.prworkflow.e2e.agents;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.agent.shared.SystemPromptAssembler;
import org.remus.giteabot.agent.tools.ToolCatalog;
import org.remus.giteabot.ai.AiClient;
import org.remus.giteabot.prworkflow.WorkflowAgentRunner;
import org.remus.giteabot.prworkflow.WorkflowAgentSetup;
import org.remus.giteabot.prworkflow.WorkflowToolSurface;
import org.remus.giteabot.prworkflow.e2e.model.E2eTestFramework;
import org.remus.giteabot.prworkflow.e2e.tools.PrWorkflowToolContext;
import org.remus.giteabot.prworkflow.e2e.tools.PrWorkflowToolExecutor;
import org.remus.giteabot.systemsettings.entity.SystemPrompt;
import org.springframework.stereotype.Component;

import java.util.Set;

/**
 * Third stage of the E2E workflow: executes the just-authored test files
 * against the preview deployment and reports the outcome. The runner agent
 * has access to four tools:
 *
 * <ul>
 *     <li>{@code preview-url}</li>
 *     <li>{@code preview-status}</li>
 *     <li>{@code pr-test-run}</li>
 *     <li>{@code attach-artifact}</li>
 * </ul>
 *
 * <p>Per-case status updates happen inside {@code pr-test-run} (the
 * executor parses the Playwright JSON reporter and writes back into
 * {@code PrTestCase} rows). The agent's responsibility is to choose
 * whether to retry and to surface optional artefacts on the PR — the
 * authoritative outcome is re-read from the database by the
 * {@code PlaywrightTestSuiteRunner} after this agent returns.</p>
 */
@Slf4j
@Component
public class TestRunnerAgent {

    public static final int DEFAULT_MAX_TOKENS = 4_096;
    /** Extra rounds on top of {@code maxRetries} for the preview probe + final summary. */
    public static final int OVERHEAD_ROUNDS = 4;

    /** The tools this workflow's own executor handles — and only these. */
    public static final Set<String> WORKFLOW_TOOLS = Set.of(
            "preview-url", "preview-status", "pr-test-run", "attach-artifact");

    /**
     * The narrated calls worth replaying: {@code pr-test-run} is idempotent (it shells out to the
     * test framework and updates the PrTestCase rows from the real reporter output).
     * {@code attach-artifact} is skipped because its paths are almost always fabricated in the
     * narrated-call failure mode; {@code preview-url} / {@code preview-status} are informational.
     */
    private static final Set<String> REPLAYABLE_TOOLS = Set.of("pr-test-run");

    private final ToolCatalog toolCatalog;
    private final PrWorkflowToolExecutor toolExecutor;

    public TestRunnerAgent(ToolCatalog toolCatalog,
                           PrWorkflowToolExecutor toolExecutor) {
        this.toolCatalog = toolCatalog;
        this.toolExecutor = toolExecutor;
    }

    public Result execute(AiClient aiClient,
                          WorkflowToolSurface surface,
                          PrWorkflowToolContext toolContext,
                          TestPlan plan,
                          int maxRetries,
                          SystemPrompt systemPrompt) {
        if (aiClient == null) {
            return new Result(0, 0, "AI client unavailable", true);
        }
        WorkflowAgentSetup setup = WorkflowAgentSetup.of(aiClient, toolCatalog, surface, WORKFLOW_TOOLS,
                E2ePromptLibrary.runnerSystemPromptOrDefault(systemPrompt, toolContext.framework()),
                SystemPromptAssembler.PromptKind.E2E_TEST_RUNNER);
        int maxRounds = Math.max(2, maxRetries) + OVERHEAD_ROUNDS;
        WorkflowAgentRunner runner = setup.runner(aiClient,
                (name, args) -> toolExecutor.execute(name, args, toolContext), surface,
                maxRounds, DEFAULT_MAX_TOKENS, "test-runner");

        WorkflowAgentRunner.Result raw = runner.run(renderUserMessage(toolContext.framework(), plan, maxRetries));

        int runs = 0;
        int artifacts = 0;
        for (WorkflowAgentRunner.ToolInvocation inv : raw.toolInvocations()) {
            String name = inv.toolName() == null ? "" : inv.toolName().toLowerCase();
            if ("pr-test-run".equals(name)) runs++;
            else if ("attach-artifact".equals(name)) artifacts++;
        }

        // Narrated tool calls: without a real test run every PrTestCase row stays PENDING and the
        // suite is reported as ERROR, even though the model "claimed" (in text) to have run it.
        // A replayed run counts whatever its outcome — it is the run that populates the rows.
        if (runs == 0) {
            runs = runner.executeNarratedToolCalls(raw.lastAssistantText(), REPLAYABLE_TOOLS).size();
        }

        if (raw.budgetExhausted()) {
            log.warn("TestRunnerAgent: budget exhausted after {} pr-test-run / {} attach-artifact calls",
                    runs, artifacts);
        }
        return new Result(runs, artifacts, raw.lastAssistantText(), raw.budgetExhausted());
    }

    public record Result(int prTestRunInvocations,
                         int attachedArtifacts,
                         String finalAssistantText,
                         boolean budgetExhausted) {
    }

    private static String renderUserMessage(E2eTestFramework framework, TestPlan plan, int maxRetries) {
        StringBuilder sb = new StringBuilder(1024);
        sb.append("Framework: ").append(framework.key()).append('\n');
        sb.append("Per-case retry budget: ").append(maxRetries).append('\n');
        sb.append("Journeys to execute (").append(plan.journeys().size()).append("):\n");
        for (TestPlan.Journey j : plan.journeys()) {
            sb.append("  - ").append(j.id()).append(": ").append(j.title()).append('\n');
        }
        sb.append("\nProceed with the steps documented in your system prompt.");
        return sb.toString();
    }
}
