package org.remus.giteabot.agent.issueimpl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.remus.giteabot.agent.loop.AgentRunContext;
import org.remus.giteabot.agent.model.ImplementationPlan;
import org.remus.giteabot.agent.loop.LoopOutcome;
import org.remus.giteabot.agent.loop.StepDecision;
import org.remus.giteabot.agent.loop.ToolingMode;
import org.remus.giteabot.agent.session.AgentSessionService;
import org.remus.giteabot.agent.session.entity.AgentSession;
import org.remus.giteabot.agent.shared.BranchSwitcher;
import org.remus.giteabot.agent.tools.AgentToolRouter;
import org.remus.giteabot.agent.tools.model.ToolCallContext;
import org.remus.giteabot.agent.tools.ToolCatalog;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.agent.tools.model.ToolResult;
import org.remus.giteabot.ai.model.ChatTurn;
import org.remus.giteabot.ai.model.StopReason;
import org.remus.giteabot.ai.model.ToolCall;
import org.remus.giteabot.config.AgentConfigProperties;
import org.remus.giteabot.config.BotLanguages;
import org.remus.giteabot.mcp.McpOrchestrationService;
import org.remus.giteabot.mcp.McpToolCatalog;
import org.remus.giteabot.mcp.McpToolDefinition;
import org.remus.giteabot.repository.RepositoryApiClient;
import tools.jackson.databind.node.JsonNodeFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Characterization tests for {@link CodingAgentStrategy} that pin down the
 * three documented edge cases the previous {@code runToolImplementationLoop}
 * supported (Step 4B docs):
 * <ul>
 *     <li>Multi-round validation retry (legacy {@code attempt--}-style budget).</li>
 *     <li>{@code IGNORE_MCP_AFTER_VALIDATION_SUCCESS} policy.</li>
 *     <li>No success without a passing validation, unless the bot has no tool for it.</li>
 * </ul>
 */
@ExtendWith(MockitoExtension.class)
class CodingAgentStrategyTest {

    @Mock private RepositoryApiClient repositoryClient;
    @Mock private AgentSessionService sessionService;
    @Mock private Workspace workspace;
    @Mock private IssueNotificationService notificationService;
    @Mock private AgentStatusComment statusComment;
    @Mock private BranchSwitcher branchSwitcher;
    @Mock private AgentToolRouter toolRouter;

    private AgentConfigProperties agentConfig;
    private ToolCatalog toolCatalog;
    private AgentRunContext ctx;
    private AgentPromptBuilder promptBuilder;
    private AiResponseParser responseParser;

    @BeforeEach
    void setUp() {
        agentConfig = new AgentConfigProperties();
        agentConfig.getValidation().setEnabled(true);
        agentConfig.getBudget().setMaxValidationRetries(3);
        agentConfig.getValidation().setMaxToolExecutions(10);
        // Real catalog: "mvn" is validation (config default), "write-file" is FILE, etc.
        toolCatalog = new ToolCatalog(agentConfig);
        promptBuilder = new AgentPromptBuilder();
        responseParser = new AiResponseParser();
        AgentSession session = new AgentSession("o", "r", 1L, "t");
        ctx = AgentRunContext.forIssue(session, "o", "r", 1L, workspace, "main");
        lenient().when(workspace.contentFingerprint()).thenReturn(Optional.of("tree"));
        // The native tool path consults the branch switcher on every round.
        lenient().when(branchSwitcher.apply(any(), anyString(), anyList(), any()))
                .thenAnswer(inv -> new BranchSwitcher.Result("main", "main", inv.getArgument(2)));
    }

    private CodingAgentStrategy newStrategy() {
        return strategyWithTools(null);
    }

    private CodingAgentStrategy strategyWithTools(Set<String> allowedTools) {
        return new CodingAgentStrategy("sys", promptBuilder, responseParser,
                notificationService, statusComment, sessionService, branchSwitcher, toolRouter, toolCatalog,
                agentConfig, null, McpToolCatalog.empty(), allowedTools,
                (owner, repo, branch, files, tools, ws) -> "fetched-context", null);
    }

    private static ChatTurn textTurn(String text, StopReason reason) {
        return new ChatTurn(text, List.of(), reason, 0L, 0L);
    }

    /** A native round that writes a file and runs the project build. */
    private static ChatTurn nativeWriteAndValidateTurn() {
        JsonNodeFactory nodes = JsonNodeFactory.instance;
        var writeArgs = nodes.objectNode();
        writeArgs.put("path", "src/X.java");
        writeArgs.put("content", "class X {}");
        var validationArgs = nodes.objectNode();
        validationArgs.set("args", nodes.arrayNode().add("compile"));
        return new ChatTurn("", List.of(
                new ToolCall("call-1", "write-file", writeArgs),
                new ToolCall("call-2", "mvn", validationArgs)),
                StopReason.TOOL_USE, 0L, 0L);
    }

    /** A native round that only writes a file. */
    private static ChatTurn nativeWriteOnlyTurn() {
        JsonNodeFactory nodes = JsonNodeFactory.instance;
        var writeArgs = nodes.objectNode();
        writeArgs.put("path", "src/X.java");
        writeArgs.put("content", "class X {}");
        return new ChatTurn("", List.of(new ToolCall("call-1", "write-file", writeArgs)),
                StopReason.TOOL_USE, 0L, 0L);
    }

    /** A native round that only runs the project build — a read-only request's tool call. */
    private static ChatTurn nativeValidationOnlyTurn() {
        JsonNodeFactory nodes = JsonNodeFactory.instance;
        var validationArgs = nodes.objectNode();
        validationArgs.set("args", nodes.arrayNode().add("test"));
        return new ChatTurn("", List.of(new ToolCall("call-1", "mvn", validationArgs)),
                StopReason.TOOL_USE, 0L, 0L);
    }

    /** A native round that only reads the repository (rg, cat, tree). */
    private static ChatTurn nativeContextOnlyTurn() {
        JsonNodeFactory nodes = JsonNodeFactory.instance;
        var rgArgs = nodes.objectNode();
        rgArgs.put("pattern", "class X");
        var catArgs = nodes.objectNode();
        catArgs.put("path", "src/X.java");
        var treeArgs = nodes.objectNode();
        treeArgs.put("path", "src");
        return new ChatTurn("", List.of(
                new ToolCall("call-1", "rg", rgArgs),
                new ToolCall("call-2", "cat", catArgs),
                new ToolCall("call-3", "tree", treeArgs)),
                StopReason.TOOL_USE, 0L, 0L);
    }

    @Test
    void step_contextOnlyRound_addsNoWorkItem() {
        // Read-only lookups used to announce every round on the issue (seven comments in
        // 22 seconds on one run). Only rounds that change files or run validation are
        // work items of the status comment.
        lenient().when(toolRouter.execute(eq(AgentToolRouter.Mode.CODING), any(ToolCallContext.class)))
                .thenReturn(new ToolResult(true, 0, "ok", ""));
        ctx.setToolingMode(ToolingMode.NATIVE);

        StepDecision d = newStrategy().step(ctx, nativeContextOnlyTurn(), 1);

        assertThat(d).isInstanceOf(StepDecision.ContinueWithToolResults.class);
        verify(notificationService, never()).describeNativeToolPlan(any(), anyList());
        verify(statusComment, never()).add(any());
    }

    @Test
    void step_fileAndValidationRound_addsExactlyOneWorkItem() {
        when(workspace.hasUncommittedChanges()).thenReturn(true);
        when(toolRouter.execute(eq(AgentToolRouter.Mode.CODING), any(ToolCallContext.class)))
                .thenReturn(new ToolResult(true, 0, "File written", ""))
                .thenReturn(new ToolResult(true, 0, "BUILD SUCCESS", ""));
        ctx.setToolingMode(ToolingMode.NATIVE);

        newStrategy().step(ctx, nativeWriteAndValidateTurn(), 1);

        verify(notificationService, times(1)).describeNativeToolPlan(eq(""), anyList());
    }

    @Test
    void step_validationOnlyRound_addsExactlyOneWorkItem() {
        when(workspace.hasUncommittedChanges()).thenReturn(false);
        when(toolRouter.execute(eq(AgentToolRouter.Mode.CODING), any(ToolCallContext.class)))
                .thenReturn(new ToolResult(true, 0, "BUILD SUCCESS", ""));
        ctx.setToolingMode(ToolingMode.NATIVE);

        newStrategy().step(ctx, nativeValidationOnlyTurn(), 1);

        verify(notificationService, times(1)).describeNativeToolPlan(eq(""), anyList());
    }

    @Test
    void step_validationFailsThenSucceeds_continuesAndFinishesAfterRetry() {
        // Round 1: write-file + mvn — mvn fails. Round 2: write-file + mvn — mvn passes.
        String failing = """
                ```json
                {"summary":"v1","runTools":[
                    {"id":"a","tool":"write-file","args":["X.java","x"]},
                    {"id":"b","tool":"mvn","args":["compile"]}]}
                ```""";
        when(toolRouter.execute(eq(AgentToolRouter.Mode.CODING), any(ToolCallContext.class)))
                .thenReturn(new ToolResult(true, 0, "ok", ""))   // write-file
                .thenReturn(new ToolResult(false, 1, "", "compile error")) // mvn fail
                .thenReturn(new ToolResult(true, 0, "ok", ""))   // write-file
                .thenReturn(new ToolResult(true, 0, "BUILD SUCCESS", "")); // mvn pass
        when(workspace.hasUncommittedChanges()).thenReturn(true);

        CodingAgentStrategy strategy = newStrategy();

        // Round 1 -> Continue (validation failed, attempt incremented to 2)
        StepDecision d1 = strategy.step(ctx, failing, 1);
        assertThat(d1).isInstanceOf(StepDecision.Continue.class);
        // Round 2 -> Finish success (validation passed, workspace has changes)
        StepDecision d2 = strategy.step(ctx, failing, 2);
        assertThat(d2).isInstanceOf(StepDecision.Finish.class);
        assertThat(((StepDecision.Finish) d2).outcome().success()).isTrue();
    }

    @Test
    void step_ignoreMcpAfterValidationSuccessPolicy_treatsMcpFailureAsSuccess() {
        agentConfig.getValidation().setNonValidationFailurePolicy(
                AgentConfigProperties.ValidationConfig.NonValidationFailurePolicy.IGNORE_MCP_AFTER_VALIDATION_SUCCESS);
        // Build a strategy with a McpOrchestrationService + catalog that knows "mcp-tool".
        var orchestration = mock(McpOrchestrationService.class);
        var catalog = new McpToolCatalog(List.of(
                new McpToolDefinition(
                        "s", "mcp-tool", "Mcp Tool", "d", Map.of(), "s.mcp-tool")));
        when(orchestration.isMcpTool(any(), eq("mcp-tool"))).thenReturn(true);
        CodingAgentStrategy strategy = new CodingAgentStrategy("sys", promptBuilder, responseParser,
                notificationService, statusComment, sessionService, branchSwitcher, toolRouter,
                toolCatalog, agentConfig, orchestration, catalog, null,
                (a, b, c, d, e, f) -> "ctx", null);

        String response = """
                ```json
                {"summary":"x","runTools":[
                    {"id":"a","tool":"write-file","args":["F.java","x"]},
                    {"id":"b","tool":"mvn","args":["compile"]},
                    {"id":"c","tool":"mcp-tool","args":[]}]}
                ```""";
        when(toolRouter.execute(eq(AgentToolRouter.Mode.CODING), any(ToolCallContext.class)))
                .thenReturn(new ToolResult(true, 0, "ok", ""))   // write-file
                .thenReturn(new ToolResult(true, 0, "ok", ""))   // mvn pass
                .thenReturn(new ToolResult(false, 1, "", "mcp boom")); // mcp fail
        when(workspace.hasUncommittedChanges()).thenReturn(true);

        StepDecision d = strategy.step(ctx, response, 1);

        assertThat(d).isInstanceOf(StepDecision.Finish.class);
        assertThat(((StepDecision.Finish) d).outcome().success()).isTrue();
    }

    @Test
    void step_nativeTextOnlyTurnAfterWorkspaceChanges_finishesAsSuccess() {
        // Native models routinely end (or interleave) with a plain-language turn
        // that carries no tool_calls and is NOT a JSON plan. When the agent has
        // already produced workspace changes, such a turn means "I'm done" and
        // must finish successfully — not be fed to the JSON parser and hard-fail.
        agentConfig.getValidation().setEnabled(false);
        when(workspace.hasUncommittedChanges()).thenReturn(true);
        ctx.setToolingMode(ToolingMode.NATIVE);
        ChatTurn textOnly = new ChatTurn(
                "I've implemented the feature and the build passes.",
                List.of(), StopReason.END_TURN, 0L, 0L);

        StepDecision d = newStrategy().step(ctx, textOnly, 1);

        assertThat(d).isInstanceOf(StepDecision.Finish.class);
        assertThat(((StepDecision.Finish) d).outcome().success()).isTrue();
    }

    @Test
    void step_nativeBlankTurnAfterWorkspaceChanges_usesTheFallbackSummaryInTheBotLanguage() {
        agentConfig.getValidation().setEnabled(false);
        when(workspace.hasUncommittedChanges()).thenReturn(true);
        ctx.setToolingMode(ToolingMode.NATIVE);
        ChatTurn blank = new ChatTurn("", List.of(), StopReason.END_TURN, 0L, 0L);

        StepDecision english = newStrategy().step(ctx, blank, 1);
        StepDecision polish = new CodingAgentStrategy("sys", promptBuilder, responseParser, notificationService,
                statusComment, sessionService, branchSwitcher, toolRouter, toolCatalog,
                agentConfig, null, McpToolCatalog.empty(), null,
                (owner, repo, branch, files, tools, ws) -> "fetched-context", "pl").step(ctx, blank, 1);

        assertThat(summaryOf(english)).isEqualTo("Implementation produced workspace changes.");
        assertThat(summaryOf(polish))
                .isEqualTo(BotLanguages.text("pl", "notice.codingAgent.workspaceChangedSummary"))
                .isNotEqualTo(summaryOf(english));
    }

    private static String summaryOf(StepDecision decision) {
        return ((ImplementationPlan) outcomeOf(decision).payload()).getSummary();
    }

    @Test
    void step_nativeTextOnlyTurnWithoutChanges_nudgesOnceWithBothExits() {
        // A plain-language turn before any work is done (no tool_calls, no
        // workspace changes) must not fail the run, and must not loop either:
        // one nudge names both exits — call tools, or answer without tools.
        when(workspace.hasUncommittedChanges()).thenReturn(false);
        ctx.setToolingMode(ToolingMode.NATIVE);

        StepDecision d = newStrategy().step(ctx,
                textTurn("Let me think about how to approach this.", StopReason.END_TURN), 1);

        assertThat(d).isInstanceOf(StepDecision.Continue.class);
        String nudge = ((StepDecision.Continue) d).nextUserMessage();
        assertThat(nudge).contains("call the tools");
        assertThat(nudge).contains("plain text");
        assertThat(nudge).contains("no pull request is opened");
        // The nudge asks for a restatement: whatever the model wrote before it is not
        // published on its own, and a "see above" reply would be the whole answer.
        assertThat(nudge).contains("Write that answer out in full");
        assertThat(nudge).contains("do not refer back to an earlier message");
        // The legacy JSON-envelope instruction must not leak into NATIVE mode.
        assertThat(nudge).doesNotContain("runTools");
    }

    @Test
    void step_nativeAnswerAfterNudge_finishesWithAnswerPayload() {
        // The reported bug: the model answers a read-only issue and the run must
        // end by publishing that answer instead of nudging until the round cap.
        when(workspace.hasUncommittedChanges()).thenReturn(false);
        ctx.setToolingMode(ToolingMode.NATIVE);
        CodingAgentStrategy strategy = newStrategy();
        String answer = """
                The first 10 lines of docker-compose.yaml are:

                services:
                  ollama:
                    image: ollama/ollama
                """;

        assertThat(strategy.step(ctx, textTurn(answer, StopReason.END_TURN), 1))
                .isInstanceOf(StepDecision.Continue.class);

        StepDecision second = strategy.step(ctx, textTurn(answer, StopReason.END_TURN), 2);

        assertThat(second).isInstanceOf(StepDecision.Finish.class);
        LoopOutcome outcome = ((StepDecision.Finish) second).outcome();
        assertThat(outcome.success()).isTrue();
        assertThat(outcome.payload()).isInstanceOf(LoopOutcome.AgentAnswer.class);
        assertThat(((LoopOutcome.AgentAnswer) outcome.payload()).text()).isEqualTo(answer.strip());
    }

    @Test
    void step_nativeAnswerAfterNudge_publishesThePostNudgeTurn() {
        // The nudge is what offers the answer exit, so its reply is the answer that gets
        // published — a shorter restatement beats a longer earlier turn, and it never
        // resolves to the pre-nudge narration. The nudge asks for the full answer again,
        // so a complying model does not lose anything by this rule.
        when(workspace.hasUncommittedChanges()).thenReturn(false);
        ctx.setToolingMode(ToolingMode.NATIVE);
        CodingAgentStrategy strategy = newStrategy();
        String narration = "Let me look into how the Docker setup works and then decide what to change.";

        assertThat(strategy.step(ctx, textTurn(narration, StopReason.END_TURN), 1))
                .isInstanceOf(StepDecision.Continue.class);

        StepDecision second = strategy.step(ctx,
                textTurn("Nothing to change in the repository.", StopReason.END_TURN), 2);

        assertThat(((LoopOutcome.AgentAnswer) ((StepDecision.Finish) second).outcome().payload()).text())
                .isEqualTo("Nothing to change in the repository.");
    }

    @Test
    void step_nativeUnusableTurnAfterNudge_fallsBackToTheCompletePreNudgeAnswer() {
        // The reported #417 shape: the correct answer arrives one turn before the nudge,
        // which then asks for it again. When that second reply is empty or truncated the
        // earlier complete answer is published rather than failing a run that answered —
        // and when there is no complete turn at all the run still fails.
        when(workspace.hasUncommittedChanges()).thenReturn(false);
        ctx.setToolingMode(ToolingMode.NATIVE);
        String answer = "docker-compose.yaml starts with version, services, then the ollama service.";

        CodingAgentStrategy blankReply = newStrategy();
        blankReply.step(ctx, textTurn(answer, StopReason.END_TURN), 1);
        StepDecision afterBlank = blankReply.step(ctx, textTurn("", StopReason.END_TURN), 2);

        assertThat(afterBlank).isInstanceOf(StepDecision.Finish.class);
        LoopOutcome blankOutcome = ((StepDecision.Finish) afterBlank).outcome();
        assertThat(blankOutcome.success()).isTrue();
        assertThat(((LoopOutcome.AgentAnswer) blankOutcome.payload()).text()).isEqualTo(answer);

        CodingAgentStrategy truncatedReply = newStrategy();
        truncatedReply.step(ctx, textTurn(answer, StopReason.END_TURN), 1);
        StepDecision afterTruncation = truncatedReply.step(ctx,
                textTurn("docker-compose.yaml starts with version, services, then the", StopReason.MAX_TOKENS), 2);

        assertThat(afterTruncation).isInstanceOf(StepDecision.Finish.class);
        assertThat(((LoopOutcome.AgentAnswer) ((StepDecision.Finish) afterTruncation).outcome().payload()).text())
                .isEqualTo(answer);
    }

    @Test
    void step_nativeTruncatedTurnsOnly_failsWithoutPublishingAnAnswer() {
        // A MAX_TOKENS turn is truncated, so it must never be posted as the answer, and a
        // run whose every turn was truncated has no complete turn to fall back to.
        when(workspace.hasUncommittedChanges()).thenReturn(false);
        ctx.setToolingMode(ToolingMode.NATIVE);
        CodingAgentStrategy strategy = newStrategy();

        strategy.step(ctx, textTurn("The first lines are version, services, ollama, image, ports", StopReason.MAX_TOKENS), 1);
        StepDecision second = strategy.step(ctx,
                textTurn("The first lines are version, services, ollama, image, ports", StopReason.MAX_TOKENS), 2);

        assertThat(second).isInstanceOf(StepDecision.Finish.class);
        LoopOutcome outcome = ((StepDecision.Finish) second).outcome();
        assertThat(outcome.success()).isFalse();
        assertThat(outcome.payload()).isNull();
    }


    @Test
    void step_proseTurnDoesNotConsumeTheToolRoundBudget() {
        // `attempt` is the validation retry budget. A prose turn used to increment
        // it, so with a single retry configured the next real tool round was
        // rejected by `attempt > maxRetries` before executing anything.
        agentConfig.getBudget().setMaxValidationRetries(1);
        when(workspace.hasUncommittedChanges()).thenReturn(false, true);
        when(toolRouter.execute(eq(AgentToolRouter.Mode.CODING), any(ToolCallContext.class)))
                .thenReturn(new ToolResult(true, 0, "ok", ""))
                .thenReturn(new ToolResult(true, 0, "BUILD SUCCESS", ""));
        ctx.setToolingMode(ToolingMode.NATIVE);
        CodingAgentStrategy strategy = newStrategy();

        assertThat(strategy.step(ctx, textTurn("Let me think about this first.", StopReason.END_TURN), 1))
                .isInstanceOf(StepDecision.Continue.class);

        StepDecision tools = strategy.step(ctx, nativeWriteAndValidateTurn(), 2);

        verify(toolRouter, times(2)).execute(eq(AgentToolRouter.Mode.CODING), any(ToolCallContext.class));
        assertThat(tools).isInstanceOf(StepDecision.ContinueWithToolResults.class);
    }

    @Test
    void step_proseAfterAttemptedImplementationWithoutDiff_failsInsteadOfAnswering() {
        // An implementation attempt that leaves no diff must keep reporting failure:
        // answering "no changes needed" after trying to change files would hide it.
        when(workspace.hasUncommittedChanges()).thenReturn(false);
        when(toolRouter.execute(eq(AgentToolRouter.Mode.CODING), any(ToolCallContext.class)))
                .thenReturn(new ToolResult(true, 0, "ok", ""));
        ctx.setToolingMode(ToolingMode.NATIVE);
        CodingAgentStrategy strategy = newStrategy();

        assertThat(strategy.step(ctx, nativeWriteAndValidateTurn(), 1))
                .isInstanceOf(StepDecision.ContinueWithToolResults.class);
        assertThat(strategy.step(ctx, textTurn("I am not sure how to proceed.", StopReason.END_TURN), 2))
                .isInstanceOf(StepDecision.Continue.class);

        StepDecision third = strategy.step(ctx, textTurn("Still nothing to change.", StopReason.END_TURN), 3);

        assertThat(third).isInstanceOf(StepDecision.Finish.class);
        LoopOutcome outcome = ((StepDecision.Finish) third).outcome();
        assertThat(outcome.success()).isFalse();
        assertThat(outcome.payload()).isNull();
    }

    @Test
    void step_fileOnlyRoundWithoutDiffThenProse_failsInsteadOfAnswering() {
        // A file write that left no diff is still an implementation attempt, so the run
        // must report failure rather than publish "nothing needed changing".
        when(workspace.hasUncommittedChanges()).thenReturn(false);
        when(toolRouter.execute(eq(AgentToolRouter.Mode.CODING), any(ToolCallContext.class)))
                .thenReturn(new ToolResult(true, 0, "File written", ""));
        ctx.setToolingMode(ToolingMode.NATIVE);
        CodingAgentStrategy strategy = newStrategy();

        assertThat(strategy.step(ctx, nativeWriteOnlyTurn(), 1))
                .isInstanceOf(StepDecision.ContinueWithToolResults.class);
        assertThat(strategy.step(ctx, textTurn("Nothing to change after all.", StopReason.END_TURN), 2))
                .isInstanceOf(StepDecision.Continue.class);

        StepDecision third = strategy.step(ctx, textTurn("Still nothing to change.", StopReason.END_TURN), 3);

        assertThat(third).isInstanceOf(StepDecision.Finish.class);
        assertThat(((StepDecision.Finish) third).outcome().success()).isFalse();
    }

    @Test
    void step_validationOnlyRoundThenProse_answersInsteadOfFailing() {
        // "run the tests and tell me whether they pass": the model runs the suite, reports
        // the result and changes no file. A validation call is not an implementation
        // attempt, so the answer exit stays open and the report is published.
        when(workspace.hasUncommittedChanges()).thenReturn(false);
        when(toolRouter.execute(eq(AgentToolRouter.Mode.CODING), any(ToolCallContext.class)))
                .thenReturn(new ToolResult(true, 0, "BUILD SUCCESS", ""));
        ctx.setToolingMode(ToolingMode.NATIVE);
        CodingAgentStrategy strategy = newStrategy();

        assertThat(strategy.step(ctx, nativeValidationOnlyTurn(), 1))
                .isInstanceOf(StepDecision.ContinueWithToolResults.class);
        assertThat(strategy.step(ctx, textTurn("Let me check what the suite covers.", StopReason.END_TURN), 2))
                .isInstanceOf(StepDecision.Continue.class);

        String report = "The suite is green: 2133 tests, 0 failures.";
        StepDecision third = strategy.step(ctx, textTurn(report, StopReason.END_TURN), 3);

        assertThat(third).isInstanceOf(StepDecision.Finish.class);
        LoopOutcome outcome = ((StepDecision.Finish) third).outcome();
        assertThat(outcome.success()).isTrue();
        assertThat(((LoopOutcome.AgentAnswer) outcome.payload()).text()).isEqualTo(report);
    }

    @Test
    void step_mutationRoundThatFinishes_handsTheExecutedResultsToTheLoop() {
        // Without validation, the agent stops as soon as a mutation leaves a diff. Those results have
        // to travel on the decision: the loop writes the session, and an assistant turn
        // whose ids nothing answers is replayed as prose — which is why the follow-up run
        // re-applied a patch whose outcome the previous run never recorded.
        agentConfig.getValidation().setEnabled(false);
        when(workspace.hasUncommittedChanges()).thenReturn(true);
        when(toolRouter.execute(eq(AgentToolRouter.Mode.CODING), any(ToolCallContext.class)))
                .thenReturn(new ToolResult(true, 0, "File written", ""));
        ctx.setToolingMode(ToolingMode.NATIVE);

        StepDecision d = newStrategy().step(ctx, nativeWriteOnlyTurn(), 1);

        assertThat(d).isInstanceOf(StepDecision.Finish.class);
        StepDecision.Finish finish = (StepDecision.Finish) d;
        assertThat(finish.outcome().success()).isTrue();
        assertThat(finish.executedCalls()).extracting(StepDecision.ToolCallResult::toolCallId)
                .containsExactly("call-1");
        assertThat(finish.executedCalls().get(0).resultText()).contains("File written");
    }

    @Test
    void step_toolRoundBudgetExhausted_answersTheCallsItNeverRan() {
        // The give-up branch stops on a tool-call turn without running anything. Every
        // announced id still needs an answer, or the turn replays as an announcement with
        // no outcome and the next run makes the same call again.
        agentConfig.getValidation().setMaxToolExecutions(0);
        ctx.setToolingMode(ToolingMode.NATIVE);

        StepDecision d = newStrategy().step(ctx, nativeWriteOnlyTurn(), 1);

        assertThat(d).isInstanceOf(StepDecision.Finish.class);
        StepDecision.Finish finish = (StepDecision.Finish) d;
        assertThat(finish.outcome().success()).isFalse();
        assertThat(finish.executedCalls()).extracting(StepDecision.ToolCallResult::toolCallId)
                .containsExactly("call-1");
        assertThat(finish.executedCalls().get(0).resultText())
                .startsWith("not executed — ")
                .contains("tool-round budget");
    }

    @Test
    void step_attemptBudgetExhausted_answersTheCallsItNeverRan() {
        // Same contract on the validation-retry give-up: the round that trips the cap
        // announced tool calls and executed none of them.
        agentConfig.getBudget().setMaxValidationRetries(1);
        when(toolRouter.execute(eq(AgentToolRouter.Mode.CODING), any(ToolCallContext.class)))
                .thenReturn(new ToolResult(true, 0, "ok", ""))              // write-file
                .thenReturn(new ToolResult(false, 1, "", "compile error")); // mvn fails
        ctx.setToolingMode(ToolingMode.NATIVE);
        CodingAgentStrategy strategy = newStrategy();

        assertThat(strategy.step(ctx, nativeWriteAndValidateTurn(), 1))
                .isInstanceOf(StepDecision.ContinueWithToolResults.class);

        StepDecision d = strategy.step(ctx, nativeWriteAndValidateTurn(), 2);

        assertThat(d).isInstanceOf(StepDecision.Finish.class);
        StepDecision.Finish finish = (StepDecision.Finish) d;
        assertThat(finish.outcome().success()).isFalse();
        assertThat(finish.executedCalls()).extracting(StepDecision.ToolCallResult::toolCallId)
                .containsExactly("call-1", "call-2");
        assertThat(finish.executedCalls()).allSatisfy(result ->
                assertThat(result.resultText()).startsWith("not executed — ")
                        .contains("attempt budget"));
    }

    // ---- completion after a passing validation (#779) ----

    private static final ChatTurn DONE = textTurn("Moved the routes and models.", StopReason.END_TURN);

    /** Native mode with a changed workspace whose successive fingerprints are {@code fingerprints}. */
    private void nativeRunWithChanges(String first, String... next) {
        ctx.setToolingMode(ToolingMode.NATIVE);
        when(workspace.hasUncommittedChanges()).thenReturn(true);
        var stubbing = lenient().when(workspace.contentFingerprint()).thenReturn(Optional.of(first));
        for (String fingerprint : next) {
            stubbing = stubbing.thenReturn(Optional.of(fingerprint));
        }
    }

    private void toolsSucceed() {
        when(toolRouter.execute(eq(AgentToolRouter.Mode.CODING), any(ToolCallContext.class)))
                .thenReturn(new ToolResult(true, 0, "ok", ""));
    }

    private static LoopOutcome outcomeOf(StepDecision decision) {
        assertThat(decision).isInstanceOf(StepDecision.Finish.class);
        return ((StepDecision.Finish) decision).outcome();
    }

    @Test
    void step_passingValidationBetweenSteps_continuesUntilTheModelReplies() {
        agentConfig.getBudget().setMaxValidationRetries(1);
        nativeRunWithChanges("tree");
        toolsSucceed();
        CodingAgentStrategy strategy = newStrategy();

        // More green rounds than attempts: a passing validation costs none.
        for (int round = 1; round <= 3; round++) {
            StepDecision decision = strategy.step(ctx, nativeWriteAndValidateTurn(), round);
            assertThat(decision).isInstanceOf(StepDecision.ContinueWithToolResults.class);
            var next = (StepDecision.ContinueWithToolResults) decision;
            assertThat(next.results()).hasSize(2);
            assertThat(next.nextUserMessage()).contains("does not end the run", "reply without tool calls");
        }

        LoopOutcome outcome = outcomeOf(strategy.step(ctx, DONE, 4));
        assertThat(outcome.success()).isTrue();
        ImplementationPlan plan = (ImplementationPlan) outcome.payload();
        assertThat(plan.getSummary()).isEqualTo("Moved the routes and models.");
        assertThat(plan.isCompletionUnconfirmed()).isFalse();
        verify(statusComment, never()).recordNotValidated(anyBoolean());
    }

    @Test
    void step_replyWithoutAnyValidation_asksForValidationAndNeverSucceeds() {
        nativeRunWithChanges("tree");
        CodingAgentStrategy strategy = newStrategy();

        for (int round = 1; round <= 3; round++) {
            StepDecision decision = strategy.step(ctx, DONE, round);
            assertThat(((StepDecision.Continue) decision).nextUserMessage()).contains("Validation is mandatory", "Do not write a script for it");
        }

        assertThat(outcomeOf(strategy.step(ctx, DONE, 4)).success()).isFalse();
    }

    @Test
    void step_workspaceChangedAfterThePassingValidation_requiresAnotherOne() {
        // validated; validated state after the round; changed behind the bot's back; re-validated
        nativeRunWithChanges("tree", "tree", "changed");
        toolsSucceed();
        CodingAgentStrategy strategy = newStrategy();
        strategy.step(ctx, nativeWriteAndValidateTurn(), 1);

        assertThat(((StepDecision.Continue) strategy.step(ctx, DONE, 2)).nextUserMessage())
                .contains("Validation is mandatory");
        strategy.step(ctx, nativeValidationOnlyTurn(), 3);

        assertThat(outcomeOf(strategy.step(ctx, DONE, 4)).success()).isTrue();
    }

    @Test
    void step_fileWrittenAfterTheValidationOfTheSameRound_isNotValidated() {
        nativeRunWithChanges("before the write", "after the write");
        toolsSucceed();
        ChatTurn validateThenWrite = new ChatTurn("",
                nativeWriteAndValidateTurn().toolCalls().reversed(), StopReason.TOOL_USE, 0L, 0L);

        CodingAgentStrategy strategy = newStrategy();
        StepDecision decision = strategy.step(ctx, validateThenWrite, 1);

        assertThat(((StepDecision.ContinueWithToolResults) decision).nextUserMessage()).isNull();
        assertThat(((StepDecision.Continue) strategy.step(ctx, DONE, 2)).nextUserMessage())
                .contains("Validation is mandatory");
    }

    @Test
    void step_changesAndValidationInSeparateRounds_costNoAttemptAndGetNoReminder() {
        agentConfig.getBudget().setMaxValidationRetries(1);
        nativeRunWithChanges("tree");
        toolsSucceed();
        CodingAgentStrategy strategy = newStrategy();

        for (int step = 0; step < 3; step++) {
            StepDecision write = strategy.step(ctx, nativeWriteOnlyTurn(), 2 * step + 1);
            assertThat(((StepDecision.ContinueWithToolResults) write).nextUserMessage()).isNull();
            StepDecision validate = strategy.step(ctx, nativeValidationOnlyTurn(), 2 * step + 2);
            assertThat(((StepDecision.ContinueWithToolResults) validate).nextUserMessage())
                    .contains("does not end the run");
        }

        assertThat(outcomeOf(strategy.step(ctx, DONE, 7)).success()).isTrue();
    }

    @Test
    void step_failedValidationAfterAPassingOne_withdrawsTheApproval() {
        nativeRunWithChanges("tree");
        when(toolRouter.execute(eq(AgentToolRouter.Mode.CODING), any(ToolCallContext.class)))
                .thenReturn(new ToolResult(true, 0, "BUILD SUCCESS", ""))
                .thenReturn(new ToolResult(false, 1, "", "tests failed"));
        CodingAgentStrategy strategy = newStrategy();
        strategy.step(ctx, nativeValidationOnlyTurn(), 1);
        strategy.step(ctx, nativeValidationOnlyTurn(), 2);

        assertThat(strategy.step(ctx, DONE, 3)).isInstanceOf(StepDecision.Continue.class);
        assertThat(strategy.onBudgetExhausted(ctx).success()).isFalse();
    }

    @Test
    void step_truncatedReplyAfterAPassingValidation_continuesInsteadOfFinishing() {
        nativeRunWithChanges("tree");
        toolsSucceed();
        CodingAgentStrategy strategy = newStrategy();
        strategy.step(ctx, nativeWriteAndValidateTurn(), 1);

        StepDecision decision = strategy.step(ctx, textTurn("Next I will move", StopReason.MAX_TOKENS), 2);

        assertThat(((StepDecision.Continue) decision).nextUserMessage()).contains("Reply cut off");
    }

    @Test
    void step_closingReplyAsJsonEnvelope_finishesWithItsSummary() {
        nativeRunWithChanges("tree");
        toolsSucceed();
        CodingAgentStrategy strategy = newStrategy();
        strategy.step(ctx, nativeWriteAndValidateTurn(), 1);

        StepDecision decision = strategy.step(ctx,
                textTurn("{\"summary\": \"All three steps done\"}", StopReason.END_TURN), 2);

        assertThat(summaryOf(decision)).isEqualTo("All three steps done");
    }

    @Test
    void step_toolCallsAsJsonEnvelopeInNativeMode_doNotEndTheRun() {
        nativeRunWithChanges("tree");
        toolsSucceed();
        CodingAgentStrategy strategy = newStrategy();

        StepDecision unvalidated = strategy.step(ctx, textTurn("""
                {"summary":"step 1","runTools":[{"id":"a","tool":"write-file","args":["F.java","x"]}]}""",
                StopReason.END_TURN), 1);
        StepDecision validated = strategy.step(ctx, textTurn("""
                {"summary":"step 1","runTools":[{"id":"b","tool":"mvn","args":["test"]}]}""",
                StopReason.END_TURN), 2);

        assertThat(((StepDecision.Continue) unvalidated).nextUserMessage())
                .contains("Tool Execution Results").doesNotContain("Validation");
        assertThat(((StepDecision.Continue) validated).nextUserMessage()).contains("does not end the run");
        assertThat(outcomeOf(strategy.step(ctx, DONE, 3)).success()).isTrue();
    }

    @Test
    void step_botWithoutValidationTools_finishesOnTheReplyAsNotValidated() {
        nativeRunWithChanges("tree");

        assertThat(outcomeOf(strategyWithTools(Set.of("write-file")).step(ctx, DONE, 1)).success()).isTrue();

        verify(statusComment).recordNotValidated(true);
    }

    @Test
    void step_legacyBotWithoutValidationTools_finishesAsNotValidated() {
        when(workspace.hasUncommittedChanges()).thenReturn(true);
        toolsSucceed();

        StepDecision decision = strategyWithTools(Set.of("write-file")).step(ctx, LEGACY_WRITE_ONLY, 1);

        assertThat(outcomeOf(decision).success()).isTrue();
        verify(statusComment).recordNotValidated(true);
    }

    @Test
    void step_legacyRoundWithoutValidation_asksForItAndFinishesOnceItPassed() {
        when(workspace.hasUncommittedChanges()).thenReturn(true);
        toolsSucceed();
        CodingAgentStrategy strategy = newStrategy();

        StepDecision unvalidated = strategy.step(ctx, LEGACY_WRITE_ONLY, 1);
        StepDecision validated = strategy.step(ctx, LEGACY_VALIDATE_ONLY, 2);

        assertThat(((StepDecision.Continue) unvalidated).nextUserMessage())
                .contains("Tool Execution Results", "Validation is mandatory", "`runTools`");
        assertThat(outcomeOf(validated).success()).isTrue();
        verify(statusComment, never()).recordNotValidated(anyBoolean());
    }

    @Test
    void step_legacyModelThatNeverValidates_failsTheRun() {
        when(workspace.hasUncommittedChanges()).thenReturn(true);
        toolsSucceed();
        CodingAgentStrategy strategy = newStrategy();

        assertThat(strategy.step(ctx, LEGACY_WRITE_ONLY, 1)).isInstanceOf(StepDecision.Continue.class);
        for (int round = 2; round <= 3; round++) {
            StepDecision decision = strategy.step(ctx, "{\"summary\":\"All done\"}", round);
            assertThat(((StepDecision.Continue) decision).nextUserMessage())
                    .contains("Validation is mandatory", "`runTools`");
        }

        assertThat(outcomeOf(strategy.step(ctx, LEGACY_WRITE_ONLY, 4)).success()).isFalse();
    }

    @Test
    void step_legacyFileWrittenAfterTheValidationOfTheSameRound_isNotValidated() {
        when(workspace.hasUncommittedChanges()).thenReturn(true);
        when(workspace.contentFingerprint()).thenReturn(Optional.of("before the write"), Optional.of("after"));
        toolsSucceed();

        StepDecision decision = newStrategy().step(ctx, """
                {"summary":"x","runTools":[
                    {"id":"a","tool":"mvn","args":["test"]},
                    {"id":"b","tool":"write-file","args":["F.java","x"]}]}""", 1);

        assertThat(((StepDecision.Continue) decision).nextUserMessage()).contains("Validation is mandatory");
    }

    @Test
    void step_legacyValidationDisabled_isReportedAsNotValidated() {
        agentConfig.getValidation().setEnabled(false);
        when(workspace.hasUncommittedChanges()).thenReturn(true);
        toolsSucceed();

        assertThat(outcomeOf(newStrategy().step(ctx, LEGACY_WRITE_ONLY, 1)).success()).isTrue();

        verify(statusComment).recordNotValidated(false);
    }

    @Test
    void step_legacyContextRound_asksForValidationOnlyWhenTheBotHasAToolForIt() {
        String contextRequest = "{\"summary\":\"look\",\"requestFiles\":[\"A.java\"]}";

        StepDecision with = newStrategy().step(ctx, contextRequest, 1);
        StepDecision without = strategyWithTools(Set.of("write-file")).step(ctx, contextRequest, 1);

        assertThat(((StepDecision.Continue) with).nextUserMessage()).contains("include validation tools");
        assertThat(((StepDecision.Continue) without).nextUserMessage()).doesNotContain("validation");
    }

    @Test
    void step_nativeValidationDisabled_isReportedAsNotValidated() {
        agentConfig.getValidation().setEnabled(false);
        nativeRunWithChanges("tree");
        toolsSucceed();

        assertThat(outcomeOf(newStrategy().step(ctx, nativeWriteOnlyTurn(), 1)).success()).isTrue();

        verify(statusComment).recordNotValidated(false);
    }

    @Test
    void step_callToAValidationToolTheBotDoesNotHave_isNoValidationError() {
        ctx.setToolingMode(ToolingMode.NATIVE);
        when(toolRouter.execute(eq(AgentToolRouter.Mode.CODING), any(ToolCallContext.class)))
                .thenReturn(ToolResult.failure("not enabled for this bot"));

        strategyWithTools(Set.of("write-file", "npm")).step(ctx, nativeValidationOnlyTurn(), 1);

        verify(statusComment).recordValidationRound(List.of(), List.of());
    }

    /** The status comment writes "Validation passed" for what it gets here. */
    @Test
    void step_onlyValidationToolsReachTheValidationReport() {
        nativeRunWithChanges("tree");
        toolsSucceed();

        List<ToolCall> calls = new ArrayList<>(nativeWriteAndValidateTurn().toolCalls());
        calls.add(new ToolCall("call-3", "made-up-check", null));
        newStrategy().step(ctx, new ChatTurn("", calls, StopReason.TOOL_USE, 0L, 0L), 1);

        ArgumentCaptor<List<ImplementationPlan.ToolRequest>> reported = ArgumentCaptor.captor();
        verify(statusComment).recordValidationRound(reported.capture(), anyList());
        assertThat(reported.getValue()).extracting(ImplementationPlan.ToolRequest::getTool).containsExactly("mvn");
    }

    private static final String LEGACY_VALIDATE_ONLY = """
            {"summary":"validate","runTools":[{"id":"b","tool":"mvn","args":["test"]}]}""";

    private static final String LEGACY_WRITE_ONLY = """
            {"summary":"file-only","runTools":[{"id":"a","tool":"write-file","args":["F.java","x"]}]}""";

    @Test
    void budgetExhaustedAfterAPassingValidation_keepsTheChangesAsUnconfirmed() {
        agentConfig.getValidation().setMaxToolExecutions(1);
        nativeRunWithChanges("tree");
        toolsSucceed();
        CodingAgentStrategy strategy = newStrategy();
        strategy.step(ctx, nativeWriteAndValidateTurn(), 1);

        StepDecision toolRoundsExhausted = strategy.step(ctx, nativeWriteOnlyTurn(), 2);

        assertThat(((StepDecision.Finish) toolRoundsExhausted).executedCalls().getFirst().resultText())
                .startsWith("not executed");
        for (LoopOutcome outcome : List.of(outcomeOf(toolRoundsExhausted), strategy.onBudgetExhausted(ctx))) {
            assertThat(outcome.success()).isTrue();
            assertThat(((ImplementationPlan) outcome.payload()).isCompletionUnconfirmed()).isTrue();
        }
    }

    @Test
    void budgetExhaustedWithChangesSinceTheValidation_fails() {
        nativeRunWithChanges("tree", "tree", "changed");
        toolsSucceed();
        CodingAgentStrategy strategy = newStrategy();
        strategy.step(ctx, nativeWriteAndValidateTurn(), 1);

        assertThat(strategy.onBudgetExhausted(ctx).success()).isFalse();
    }
}
