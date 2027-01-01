package org.remus.giteabot.prworkflow;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.remus.giteabot.agent.tools.ToolCatalog;
import org.remus.giteabot.ai.AiClient;
import org.remus.giteabot.ai.model.AiMessage;
import org.remus.giteabot.ai.model.ChatTurn;
import org.remus.giteabot.ai.model.StopReason;
import org.remus.giteabot.ai.model.ToolCall;
import org.remus.giteabot.config.AgentConfigProperties;
import org.remus.giteabot.prworkflow.cveimpact.CveImpactAgent;
import org.remus.giteabot.prworkflow.cveimpact.CveImpactToolContext;
import org.remus.giteabot.prworkflow.cveimpact.CveImpactToolExecutor;
import org.remus.giteabot.prworkflow.e2e.agents.TestAuthorAgent;
import org.remus.giteabot.prworkflow.e2e.agents.TestPlan;
import org.remus.giteabot.prworkflow.e2e.agents.TestPlannerAgent;
import org.remus.giteabot.prworkflow.e2e.agents.TestRunnerAgent;
import org.remus.giteabot.prworkflow.e2e.entity.PrTestSuite;
import org.remus.giteabot.prworkflow.e2e.model.E2eTestFramework;
import org.remus.giteabot.prworkflow.e2e.tools.PrWorkflowToolContext;
import org.remus.giteabot.prworkflow.e2e.tools.PrWorkflowToolExecutor;
import org.remus.giteabot.prworkflow.i18n.I18nCoverageAgent;
import org.remus.giteabot.prworkflow.i18n.I18nCoverageToolContext;
import org.remus.giteabot.prworkflow.i18n.I18nToolExecutor;
import org.remus.giteabot.prworkflow.readmesync.ReadmeSyncAgent;
import org.remus.giteabot.prworkflow.readmesync.ReadmeSyncToolContext;
import org.remus.giteabot.prworkflow.readmesync.ReadmeSyncToolExecutor;
import org.remus.giteabot.prworkflow.unittest.agents.UnitTestAuthorAgent;
import org.remus.giteabot.prworkflow.unittest.model.UnitTestFramework;
import org.remus.giteabot.prworkflow.unittest.tools.UnitTestToolContext;
import org.remus.giteabot.prworkflow.unittest.tools.UnitTestToolExecutor;
import org.remus.giteabot.util.GlobSet;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Every PR-workflow agent runs within the shared {@code agent.budget.*} limits (#607): the round
 * cap is {@code agent.budget.max-rounds}, every AI call passes
 * {@code agent.budget.max-tokens-per-call}, and the history is compacted once it exceeds
 * {@code agent.budget.max-history-chars}. Only the E2E author raises the cap, when its plan has more
 * journeys than the configured rounds can write.
 *
 * <p>The stub AI never finishes — it calls a tool every round — so the number of AI calls is the
 * round cap. Each tool result is long, so an uncompacted history grows by that much per round.</p>
 */
class WorkflowAgentBudgetTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String LONG_RESULT = "OK: " + "x".repeat(3_000);
    private static final String COMPACTED_MARKER = "[Earlier conversation compacted";

    private static final int MAX_ROUNDS = 10;
    private static final int MAX_TOKENS = 1_234;
    private static final int MAX_HISTORY_CHARS = 5_000;

    /** The executors are mocks, so nothing is written to the workspace. */
    private static final Path WORKSPACE = Path.of("unused-workspace");
    private static final ToolCatalog CATALOG = new ToolCatalog(new AgentConfigProperties());
    private static final PrWorkflowToolContext E2E_CONTEXT = new PrWorkflowToolContext(new PrTestSuite(), WORKSPACE,
            E2eTestFramework.PLAYWRIGHT, "https://preview.example.com", "acme", "shop", 1L, null);

    /** One agent run against the given configuration and AI client. */
    @FunctionalInterface
    interface AgentRun {
        void run(AgentConfigProperties config, AiClient ai);
    }

    /**
     * @param nativeTools whether the agent talks to the model with native tool calls (the tool-free
     *                    planner uses the legacy envelope)
     */
    record Case(String agent, String tool, boolean nativeTools, AgentRun run) {
        @Override
        public String toString() {
            return agent;
        }
    }

    /** What the AI saw on one call. */
    record Call(Integer maxTokens, int historyChars, boolean compacted) {
    }

    static Stream<Case> agents() {
        TestPlan plan = plan(1);
        return Stream.of(
                new Case("e2e planner", "noop", false, (config, ai) ->
                        new TestPlannerAgent(e2eExecutor(), config).plan(ai, E2eTestFramework.PLAYWRIGHT,
                                new TestPlannerAgent.PlannerInput("title", "body", "diff"), null)),
                new Case("e2e author", "pr-test-write", true, (config, ai) ->
                        new TestAuthorAgent(CATALOG, e2eExecutor(), config).write(ai, null, E2E_CONTEXT, plan, null)),
                new Case("e2e runner", "pr-test-run", true, (config, ai) ->
                        new TestRunnerAgent(CATALOG, e2eExecutor(), config).execute(ai, null, E2E_CONTEXT, plan, 3, null)),
                new Case("unit-test author", "unit-test-write", true, (config, ai) -> {
                    UnitTestToolExecutor executor = mock(UnitTestToolExecutor.class);
                    when(executor.execute(anyString(), anyMap(), any())).thenReturn(LONG_RESULT);
                    new UnitTestAuthorAgent(CATALOG, executor, config).write(ai, null,
                            new UnitTestToolContext(null, WORKSPACE, UnitTestFramework.MAVEN, 5), "go", null);
                }),
                new Case("readme sync", "doc-write", true, (config, ai) -> {
                    ReadmeSyncToolExecutor executor = mock(ReadmeSyncToolExecutor.class);
                    when(executor.execute(anyString(), anyMap(), any())).thenReturn(LONG_RESULT);
                    new ReadmeSyncAgent(CATALOG, executor, config).write(ai, null,
                            new ReadmeSyncToolContext(WORKSPACE, GlobSet.of(List.of("README.md"))), "go", null);
                }),
                new Case("i18n coverage", "i18n-write", true, (config, ai) -> {
                    I18nToolExecutor executor = mock(I18nToolExecutor.class);
                    when(executor.execute(anyString(), anyMap(), any())).thenReturn(LONG_RESULT);
                    new I18nCoverageAgent(CATALOG, executor, config).generate(ai, null,
                            new I18nCoverageToolContext(WORKSPACE, GlobSet.of(List.of("i18n/*.json"))), "go", null,
                            List.of("i18n/*.json"), "en");
                }),
                new Case("cve impact", CveImpactToolExecutor.VERDICT, true, (config, ai) -> {
                    CveImpactToolExecutor executor = mock(CveImpactToolExecutor.class);
                    when(executor.execute(anyString(), anyMap(), any())).thenReturn(LONG_RESULT);
                    new CveImpactAgent(CATALOG, executor, config).assess(ai, null,
                            mock(CveImpactToolContext.class), "go");
                }));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("agents")
    void theConfiguredMaxRoundsAreTheRoundCap(Case agent) {
        assertThat(run(agent, MAX_ROUNDS)).hasSize(MAX_ROUNDS);
        // 3: the one-journey E2E author needs a write and a final turn (see the per-journey test)
        assertThat(run(agent, 3)).hasSize(3);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("agents")
    void everyCallPassesTheConfiguredMaxTokens(Case agent) {
        List<Call> calls = run(agent, MAX_ROUNDS);

        assertThat(calls).isNotEmpty().allSatisfy(call -> assertThat(call.maxTokens()).isEqualTo(MAX_TOKENS));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("agents")
    void aLongRunSendsACompactedHistory(Case agent) {
        List<Call> calls = run(agent, MAX_ROUNDS);

        assertThat(calls).hasSize(MAX_ROUNDS);
        Call last = calls.getLast();
        assertThat(last.compacted()).isTrue();
        // Uncompacted, the last call would carry one long tool result per earlier round.
        assertThat(last.historyChars()).isLessThan((MAX_ROUNDS - 1) * LONG_RESULT.length());
        assertThat(calls.getFirst().compacted()).isFalse();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("agents")
    void aSmallContextWindowCompactsTheHistoryBelowTheConfiguredLimit(Case agent) {
        assertThat(run(agent, MAX_ROUNDS, 180_000, 200_000).getLast().compacted()).isFalse();
        assertThat(run(agent, MAX_ROUNDS, 180_000, 4_000).getLast().compacted()).isTrue();
    }

    @Test
    void theE2eAuthorGetsARoundPerJourneyWhenThePlanExceedsTheConfiguredRounds() {
        int journeys = MAX_ROUNDS + 3;
        Case author = new Case("e2e author", "pr-test-write", true, (config, ai) ->
                new TestAuthorAgent(CATALOG, e2eExecutor(), config).write(ai, null, E2E_CONTEXT, plan(journeys), null));

        // One write per journey plus a final turn.
        assertThat(run(author, MAX_ROUNDS)).hasSize(journeys + 2);
    }

    private static TestPlan plan(int journeys) {
        List<TestPlan.Journey> list = new ArrayList<>();
        for (int i = 1; i <= journeys; i++) {
            list.add(new TestPlan.Journey("j" + i, "Journey " + i, List.of("visit /"), List.of("see logo"),
                    "tests/j" + i + ".spec.ts"));
        }
        return new TestPlan("playwright", list, 1);
    }

    private static PrWorkflowToolExecutor e2eExecutor() {
        PrWorkflowToolExecutor executor = mock(PrWorkflowToolExecutor.class);
        when(executor.execute(anyString(), anyMap(), any())).thenReturn(LONG_RESULT);
        return executor;
    }

    private static AgentConfigProperties config(int maxRounds, int maxHistoryChars) {
        AgentConfigProperties config = new AgentConfigProperties();
        config.getBudget().setMaxRounds(maxRounds);
        config.getBudget().setMaxTokensPerCall(MAX_TOKENS);
        config.getBudget().setMaxHistoryChars(maxHistoryChars);
        return config;
    }

    /** Runs the agent against an AI that calls {@code agent.tool()} every round. */
    private static List<Call> run(Case agent, int maxRounds) {
        return run(agent, maxRounds, MAX_HISTORY_CHARS, 200_000);
    }

    private static List<Call> run(Case agent, int maxRounds, int maxHistoryChars, int contextWindow) {
        List<Call> calls = new ArrayList<>();
        AiClient ai = mock(AiClient.class);
        when(ai.contextWindowTokens()).thenReturn(contextWindow);
        when(ai.supportsNativeTools()).thenReturn(agent.nativeTools());
        when(ai.chat(anyList(), any(), anyList(), any(), any())).thenAnswer(inv -> {
            calls.add(call(inv.getArgument(0), inv.getArgument(4)));
            if (!agent.nativeTools()) {
                // Legacy envelope: the tool request comes back as JSON text.
                return ChatTurn.text("{\"summary\":\"go on\",\"runTools\":[{\"id\":\"t" + calls.size()
                        + "\",\"tool\":\"" + agent.tool() + "\",\"args\":[]}]}");
            }
            return new ChatTurn("", List.of(new ToolCall("c" + calls.size(), agent.tool(),
                    JSON.readTree("{\"path\":\"README.md\",\"content\":\"x\"}"))), StopReason.TOOL_USE, 0, 0);
        });

        agent.run().run(config(maxRounds, maxHistoryChars), ai);
        return calls;
    }

    private static Call call(List<AiMessage> history, Integer maxTokens) {
        int chars = 0;
        boolean compacted = false;
        for (AiMessage message : history) {
            chars += length(message.getContent()) + length(message.getToolResult());
            compacted |= message.getContent() != null && message.getContent().startsWith(COMPACTED_MARKER);
        }
        return new Call(maxTokens, chars, compacted);
    }

    private static int length(String text) {
        return text == null ? 0 : text.length();
    }
}
