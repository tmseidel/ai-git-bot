package org.remus.giteabot.agent.loop;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.remus.giteabot.agent.session.AgentSessionService;
import org.remus.giteabot.agent.session.entity.AgentSession;
import org.remus.giteabot.agent.session.model.PendingMessage;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.ai.AiAuditContext;
import org.remus.giteabot.ai.TestAuditRuns;
import org.remus.giteabot.ai.AiClient;
import org.remus.giteabot.ai.JsonReplyScope;
import org.remus.giteabot.ai.model.AiMessage;
import org.remus.giteabot.ai.model.ChatTurn;
import org.remus.giteabot.ai.model.StopReason;
import org.remus.giteabot.ai.model.ToolCall;
import org.remus.giteabot.ai.model.ToolDescriptor;
import org.remus.giteabot.workflowrun.WorkflowRunCancelledException;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageNotWritableException;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;

import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

/**
 * Characterization tests for {@link AgentLoop}: round budget, history/session
 * synchronisation, Continue vs Finish dispatch. The native tool-call exchange and
 * the choice of transport are grouped in the nested classes.
 */
@ExtendWith({MockitoExtension.class, OutputCaptureExtension.class})
class AgentLoopTest {

    /** The budget of the text-mode tests: five rounds, 8000 output tokens. */
    private static final AgentBudget BUDGET = new AgentBudget(5, 3, 3, 8000, 8_000, 120_000, 0.7);

    /** The budget of the native-tool tests: three rounds, 4000 output tokens. */
    private static final AgentBudget NATIVE_BUDGET = new AgentBudget(3, 2, 2, 4000, 8_000, 120_000, 0.7);

    @Mock private AiClient aiClient;
    @Mock private AgentSessionService sessionService;

    private AgentRunContext ctx;

    @BeforeEach
    void setUp() {
        AgentSession session = new AgentSession("owner", "repo", 42L, "title");
        session.setId(1L); // persisted session — the loop flushes id-bearing sessions
        ctx = AgentRunContext.forIssue(session, "owner", "repo", 42L, Workspace.unmanaged(Path.of("/tmp/ws")), "main");
        // lenient: the transient-session test below uses its own id-less session.
        lenient().when(sessionService.toAiMessages(session)).thenReturn(List.of());
    }

    private AgentLoop loop() {
        return new AgentLoop(aiClient, sessionService, BUDGET);
    }

    @Test
    void run_strategyFinishesImmediately_singleAiCall() {
        AgentLoop loop = loop();
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), anyString(), eq(8000)))
                .thenReturn(new ChatTurn("ai-final", List.of(), StopReason.END_TURN, 100, 7));

        AgentStrategy strategy = new AgentStrategy() {
            @Override public String systemPrompt() { return "sys"; }
            @Override public StepDecision step(AgentRunContext c, String r, int round) {
                assertThat(round).isEqualTo(1);
                return new StepDecision.Finish(LoopOutcome.success(c.baseBranch(), "payload"));
            }
            @Override public LoopOutcome onBudgetExhausted(AgentRunContext c) {
                throw new AssertionError("budget should not be exhausted");
            }
        };

        LoopOutcome outcome = loop.run(ctx, "go", strategy);

        assertThat(outcome.success()).isTrue();
        assertThat(outcome.payload()).isEqualTo("payload");
        verify(aiClient).chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt());
        // The round is flushed once with both the initial user message and the
        // assistant response, instead of one transaction per message.
        verify(sessionService).flushMessages(any(), eq(List.of(
                new PendingMessage("user", "go"),
                new PendingMessage("assistant", "ai-final"))), eq(100L), eq(7L));
    }

    /**
     * Stop agent (#764): a cancellation requested while a round runs lets that round finish (its AI
     * call and its step), but no further round starts.
     */
    @Test
    void run_cancelRequestedDuringARound_finishesTheRoundButStartsNoFurtherOne() {
        AgentLoop loop = loop();
        AtomicBoolean cancelRequested = new AtomicBoolean();
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt()))
                .thenAnswer(inv -> {
                    cancelRequested.set(true); // the operator clicks while the model answers
                    return ChatTurn.text("first-ai");
                });
        AtomicInteger steps = new AtomicInteger();
        AgentStrategy strategy = new AgentStrategy() {
            @Override public String systemPrompt() { return "sys"; }
            @Override public StepDecision step(AgentRunContext c, String r, int round) {
                steps.incrementAndGet();
                return new StepDecision.Continue("next");
            }
            @Override public LoopOutcome onBudgetExhausted(AgentRunContext c) {
                throw new AssertionError("a cancelled run must not run out of rounds");
            }
        };

        try (var run = TestAuditRuns.openCancellable(cancelRequested::get)) {
            assertThatThrownBy(() -> loop.run(ctx, "go", strategy))
                    .isInstanceOf(WorkflowRunCancelledException.class);
            assertThat(run.isCancelled()).isTrue();
        }

        verify(aiClient, times(1)).chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt());
        assertThat(steps).hasValue(1);
        // The finished round is still recorded in the session.
        verify(sessionService).flushMessages(any(), anyList(), anyLong(), anyLong());
    }

    /** A cancellation requested during the final round still stops the run: its caller publishes nothing. */
    @Test
    void run_cancelRequestedDuringTheFinalRound_stopsTheRunInsteadOfReturningItsOutcome() {
        AgentLoop loop = loop();
        AtomicBoolean cancelRequested = new AtomicBoolean();
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt()))
                .thenAnswer(inv -> {
                    cancelRequested.set(true);
                    return ChatTurn.text("final");
                });

        try (var run = TestAuditRuns.openCancellable(cancelRequested::get)) {
            assertThatThrownBy(() -> loop.run(ctx, "go", finishingStrategy()))
                    .isInstanceOf(WorkflowRunCancelledException.class);
        }
    }

    /** A run cancelled before its first round never calls the AI. */
    @Test
    void run_cancelRequestedBeforeTheFirstRound_makesNoAiCall() {
        AgentLoop loop = loop();

        try (var run = TestAuditRuns.openCancellable(() -> true)) {
            assertThatThrownBy(() -> loop.run(ctx, "go", finishingStrategy()))
                    .isInstanceOf(WorkflowRunCancelledException.class);
        }

        verify(aiClient, never()).chat(anyList(), anyString(), anyList(), anyString(), anyInt());
    }

    /** Without a cancellation request the checks change nothing. */
    @Test
    void run_withoutACancelRequest_runsToItsOutcome() {
        AgentLoop loop = loop();
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt()))
                .thenReturn(ChatTurn.text("final"));

        try (var run = TestAuditRuns.openCancellable(() -> false)) {
            assertThat(loop.run(ctx, "go", finishingStrategy()).success()).isTrue();
            assertThat(run.isCancelled()).isFalse();
        }
    }

    @Test
    void run_transientSession_neverPersists() {
        // A session with no id (e.g. the read-only review agent) must never be
        // written to the database; the loop is purely an in-memory conversation.
        AgentSession transientSession = new AgentSession("owner", "repo", 42L, "title");
        AgentRunContext transientCtx = AgentRunContext.forIssue(
                transientSession, "owner", "repo", 42L, Workspace.unmanaged(Path.of("/tmp/ws")), "main");
        when(sessionService.toAiMessages(transientSession)).thenReturn(List.of());

        AgentLoop loop = loop();
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt()))
                .thenReturn(ChatTurn.text("review-text"));

        LoopOutcome outcome = loop.run(transientCtx, "go", finishingStrategy());

        assertThat(outcome.success()).isTrue();
        verify(sessionService, never()).flushMessages(any(), anyList(), anyLong(), anyLong());
    }

    @Test
    void run_strategyContinuesOnce_thenFinishes_synchronizesHistoryBetweenCalls() {
        AgentLoop loop = loop();
        // Snapshot the history list passed to each call (Mockito captures a live reference).
        List<List<AiMessage>> historySnapshots = new ArrayList<>();
        List<String> userMessages = new ArrayList<>();
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt()))
                .thenAnswer(inv -> {
                    historySnapshots.add(List.copyOf(inv.getArgument(0)));
                    userMessages.add(inv.getArgument(1));
                    return ChatTurn.text(historySnapshots.size() == 1 ? "first-ai" : "second-ai");
                });

        AtomicInteger calls = new AtomicInteger();
        AgentStrategy strategy = new AgentStrategy() {
            @Override public String systemPrompt() { return "sys"; }
            @Override public StepDecision step(AgentRunContext c, String r, int round) {
                int n = calls.incrementAndGet();
                if (n == 1) return new StepDecision.Continue("follow-up-prompt");
                return new StepDecision.Finish(LoopOutcome.success(c.baseBranch(), null));
            }
            @Override public LoopOutcome onBudgetExhausted(AgentRunContext c) { return LoopOutcome.fail(c.baseBranch()); }
        };

        loop.run(ctx, "kickoff", strategy);

        // First call: empty history, user="kickoff"
        assertThat(historySnapshots.get(0)).isEmpty();
        assertThat(userMessages.getFirst()).isEqualTo("kickoff");
        // Second call: history contains the kickoff/first-ai pair, user="follow-up-prompt"
        assertThat(historySnapshots.get(1)).hasSize(2);
        assertThat(historySnapshots.get(1).get(0).getRole()).isEqualTo("user");
        assertThat(historySnapshots.get(1).get(0).getContent()).isEqualTo("kickoff");
        assertThat(historySnapshots.get(1).get(1).getRole()).isEqualTo("assistant");
        assertThat(historySnapshots.get(1).get(1).getContent()).isEqualTo("first-ai");
        assertThat(userMessages.get(1)).isEqualTo("follow-up-prompt");

        // The first round is flushed as a single batch containing the kickoff
        // user message, the assistant turn, and the follow-up user prompt.
        verify(sessionService).flushMessages(any(), eq(List.of(
                new PendingMessage("user", "kickoff"),
                new PendingMessage("assistant", "first-ai"),
                new PendingMessage("user", "follow-up-prompt"))), anyLong(), anyLong());
    }

    @Test
    void run_retryAfterTransientFailure_keepsTheRoundOfTheAuditRun() {
        AgentLoop loop = loop();
        List<Integer> roundsDuringCalls = new ArrayList<>();
        AtomicInteger aiCalls = new AtomicInteger();
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt()))
                .thenAnswer(inv -> {
                    // What the outermost (auditing) client does for every logical call.
                    AiAuditContext.beginCall();
                    roundsDuringCalls.add(AiAuditContext.currentRun().getRound());
                    if (aiCalls.incrementAndGet() == 1) {
                        throw new ResourceAccessException("Read timed out");
                    }
                    return ChatTurn.text("ai-" + aiCalls.get());
                });

        AtomicInteger steps = new AtomicInteger();
        AgentStrategy strategy = new AgentStrategy() {
            @Override public String systemPrompt() { return "sys"; }
            @Override public StepDecision step(AgentRunContext c, String r, int round) {
                if (steps.incrementAndGet() == 1) return new StepDecision.Continue("follow-up");
                return new StepDecision.Finish(LoopOutcome.success(c.baseBranch(), null));
            }
            @Override public LoopOutcome onBudgetExhausted(AgentRunContext c) { return LoopOutcome.fail(c.baseBranch()); }
        };

        try (var run = TestAuditRuns.openUnstored("issue-writer", null)) {
            loop.run(ctx, "kickoff", strategy);
            assertThat(run.isRoundLimitReached()).isFalse();
        }

        // The retried call stays in round 1; the follow-up is round 2.
        assertThat(roundsDuringCalls).containsExactly(1, 1, 2);
    }

    @Test
    void run_budgetExhausted_invokesStrategyHook_returnsItsOutcome() {
        AgentLoop loop = new AgentLoop(aiClient, sessionService,
                new AgentBudget(2, 3, 3, 8000,
                        8_000, 120_000, 0.7));
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt()))
                .thenReturn(ChatTurn.text("a"), ChatTurn.text("b"));

        AgentStrategy strategy = new AgentStrategy() {
            @Override public String systemPrompt() { return "sys"; }
            @Override public StepDecision step(AgentRunContext c, String r, int round) {
                return new StepDecision.Continue("again-" + round);
            }
            @Override public LoopOutcome onBudgetExhausted(AgentRunContext c) {
                return LoopOutcome.fail("dead-branch");
            }
        };

        LoopOutcome outcome;
        try (var run = TestAuditRuns.openUnstored("issue-writer", null)) {
            outcome = loop.run(ctx, "go", strategy);
            assertThat(run.isRoundLimitReached()).isTrue();
        }

        assertThat(outcome.success()).isFalse();
        assertThat(outcome.selectedBranch()).isEqualTo("dead-branch");
        verify(aiClient, times(2)).chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt());
    }

    @Test
    void run_brokenPipeDuringAiRequest_retriesOnceAndSucceeds() {
        AgentLoop loop = loop();
        HttpMessageNotWritableException brokenPipe = new HttpMessageNotWritableException(
                "Could not write JSON", new SocketException("Broken pipe"));
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt()))
                .thenThrow(brokenPipe)
                .thenReturn(ChatTurn.text("ai-final"));

        LoopOutcome outcome = loop.run(ctx, "go", finishingStrategy());

        assertThat(outcome.success()).isTrue();
        verify(aiClient, times(2)).chat(anyList(), eq("go"), eq(List.of()), eq("sys"), eq(8000));
    }

    @Test
    void run_nonNetworkSerializationFailure_doesNotRetry() {
        AgentLoop loop = loop();
        HttpMessageNotWritableException serializationFailure =
                new HttpMessageNotWritableException("Could not write JSON");
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt()))
                .thenThrow(serializationFailure);

        assertThatThrownBy(() -> loop.run(ctx, "go", finishingStrategy()))
                .isSameAs(serializationFailure);
        verify(aiClient).chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "temporary failure", "maximum context length"})
    void run_http408_retriesOnceWithExistingHistory(String body) {
        List<AiMessage> history = List.of(
                AiMessage.builder().role("user").content("earlier question").build(),
                AiMessage.builder().role("assistant").content("earlier answer").build(),
                AiMessage.builder().role("user").content("inspect the change").build(),
                AiMessage.builder().role("assistant")
                        .toolCalls(List.of(new ToolCall("read_1", "cat", null))).build(),
                AiMessage.builder().role("tool").toolCallId("read_1")
                        .toolResult("existing file contents").build());
        when(sessionService.toAiMessages(ctx.session())).thenReturn(history);
        when(aiClient.supportsNativeTools()).thenReturn(true);
        lenient().when(aiClient.isPromptTooLongError(any())).thenCallRealMethod();
        HttpClientErrorException failure = new HttpClientErrorException(HttpStatus.REQUEST_TIMEOUT,
                "Request Timeout", body.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
        List<List<AiMessage>> attempts = new ArrayList<>();
        when(aiClient.chat(anyList(), eq("go"), anyList(), eq("sys"), eq(8000)))
                .thenAnswer(invocation -> {
                    attempts.add(List.copyOf(invocation.getArgument(0)));
                    if (attempts.size() == 1) throw failure;
                    return ChatTurn.text("ai-final");
                });
        AgentLoop loop = new AgentLoop(aiClient, sessionService,
                // A prompt-length misclassification would compact this history.
                new AgentBudget(1, 3, 3, 8000, 8_000, 32, 0.7));

        LoopOutcome outcome = loop.run(ctx, "go", new AgentStrategy() {
            @Override public String systemPrompt() { return "sys"; }
            @Override public ToolingMode preferredToolMode() { return ToolingMode.NATIVE; }
            @Override public List<ToolDescriptor> toolDescriptors() {
                return List.of(new ToolDescriptor("cat", "read", null));
            }
            @Override public StepDecision step(AgentRunContext c, String r, int round) {
                assertThat(round).isEqualTo(1);
                return new StepDecision.Finish(LoopOutcome.success(c.baseBranch(), r));
            }
            @Override public LoopOutcome onBudgetExhausted(AgentRunContext c) {
                throw new AssertionError("retry must not consume another round");
            }
        });

        assertThat(outcome.success()).isTrue();
        assertThat(outcome.payload()).isEqualTo("ai-final");
        assertThat(attempts).containsExactly(history, history);
        verify(sessionService).flushMessages(any(), eq(List.of(
                new PendingMessage("user", "go"), new PendingMessage("assistant", "ai-final"))),
                anyLong(), anyLong());
    }

    @Test
    void run_http408FailsAgain_surfacesFailureAfterOneRetry() {
        AgentLoop loop = loop();
        HttpClientErrorException failure = new HttpClientErrorException(HttpStatus.REQUEST_TIMEOUT);
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt()))
                .thenThrow(failure);

        assertThatThrownBy(() -> loop.run(ctx, "go", finishingStrategy())).isSameAs(failure);

        verify(aiClient, times(2)).chat(anyList(), eq("go"), eq(List.of()), eq("sys"), eq(8000));
        verify(sessionService, never()).flushMessages(any(), anyList(), anyLong(), anyLong());
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 401, 429})
    void run_otherHttpErrors_doesNotRetry(int status) {
        AgentLoop loop = loop();
        HttpClientErrorException failure = new HttpClientErrorException(HttpStatus.valueOf(status));
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt()))
                .thenThrow(failure);

        assertThatThrownBy(() -> loop.run(ctx, "go", finishingStrategy())).isSameAs(failure);

        verify(aiClient).chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt());
    }

    @Test
    void transientNetworkFailure_requiresKnownNetworkFailure() {
        assertThat(AgentLoop.isTransientNetworkFailure(
                new RuntimeException(new SocketException("Connection reset by peer")))).isTrue();
        assertThat(AgentLoop.isTransientNetworkFailure(
                new RuntimeException(new SocketException("Permission denied")))).isFalse();
        assertThat(AgentLoop.isTransientNetworkFailure(
                new RuntimeException("broken pipe"))).isFalse();
    }

    @Test
    void transientNetworkFailure_streamingTransportFailuresAreRetried() {
        // A mid-stream read timeout (per-chunk stall detector) and a malformed
        // stream line both surface as ResourceAccessException and must be
        // retried, matching the streaming clients' contract.
        assertThat(AgentLoop.isTransientNetworkFailure(
                new ResourceAccessException("I/O error on POST request to \"/api/chat\": Read timed out",
                        new SocketTimeoutException("Read timed out")))).isTrue();
        assertThat(AgentLoop.isTransientNetworkFailure(
                new ResourceAccessException("Malformed Ollama stream line: Unexpected token"))).isTrue();
        assertThat(AgentLoop.isTransientNetworkFailure(
                new ResourceAccessException("I/O error on POST request to \"/completion\": Connection reset",
                        new SocketException("Connection reset")))).isTrue();
    }

    // ------------------------------------------------------------------ compaction

    private static final String TASK = "## Issue\n**Title**: Add pagination";

    /** #789: a 30,000 token window never compacted, because the kept history was only bounded by maxHistoryChars. */
    @ParameterizedTest
    @CsvSource({"4, false", "2, false", "4, true"}) // English text; code or Chinese; switch to a fallback
    void run_smallContextWindow_staysWithinItAndKeepsTheTask(int charsPerToken, boolean onlyFallbackIsSmall) {
        int contextWindow = 30_000;
        String systemPrompt = "s".repeat(8_000);
        when(aiClient.supportsNativeTools()).thenReturn(true);
        List<List<AiMessage>> requests = new ArrayList<>();
        List<Integer> promptTokens = new ArrayList<>();
        when(aiClient.contextWindowTokens()).thenAnswer(invocation ->
                onlyFallbackIsSmall && requests.size() < 5 ? 200_000 : contextWindow);
        when(aiClient.chat(anyList(), anyString(), anyList(), anyString(), anyInt())).thenAnswer(invocation -> {
            List<AiMessage> history = List.copyOf(invocation.getArgument(0));
            requests.add(history);
            promptTokens.add(HistoryCompactor.promptChars(history, systemPrompt, invocation.getArgument(1),
                    invocation.getArgument(2)) / charsPerToken);
            return new ChatTurn("", List.of(new ToolCall("call_" + requests.size(), "cat", null)),
                    StopReason.TOOL_USE, promptTokens.getLast(), 10L);
        });
        AgentStrategy strategy = new AgentStrategy() {
            @Override public String systemPrompt() { return systemPrompt; }
            @Override public ToolingMode preferredToolMode() { return ToolingMode.NATIVE; }
            @Override public List<ToolDescriptor> toolDescriptors() {
                return List.of(new ToolDescriptor("cat", "read", null));
            }
            @Override public StepDecision step(AgentRunContext c, String r, int round) {
                throw new AssertionError("the native path must be used");
            }
            @Override public StepDecision step(AgentRunContext c, ChatTurn turn, int round) {
                return new StepDecision.ContinueWithToolResults(List.of(new StepDecision.ToolCallResult(
                        turn.toolCalls().getFirst().id(), "x".repeat(4_000))), null);
            }
            @Override public LoopOutcome onBudgetExhausted(AgentRunContext c) {
                return LoopOutcome.success(c.baseBranch(), null);
            }
        };

        new AgentLoop(aiClient, sessionService,
                new AgentBudget(60, 3, 3, 8000, 8_000, 180_000, 0.7)).run(ctx, TASK, strategy);

        assertThat(requests).hasSize(60);
        assertThat(promptTokens).allSatisfy(tokens -> assertThat(tokens).isLessThan(contextWindow));
        assertThat(requests).allSatisfy(history -> assertThat(
                history.isEmpty() || history.stream().anyMatch(m -> TASK.equals(m.getContent()))).isTrue());
        // Each compaction makes room for several rounds instead of trimming a little every round.
        long compactions = Stream.iterate(1, i -> i < requests.size(), i -> i + 1)
                .filter(i -> requests.get(i).size() < requests.get(i - 1).size()).count();
        assertThat(compactions).isBetween(2L, 25L);
    }

    /** Without native tool calling the results are user messages, which compaction alone kept in full. */
    @Test
    void run_smallContextWindowWithoutNativeTools_staysWithinItAndKeepsTheTask() {
        int contextWindow = 30_000;
        int charsPerToken = 2;
        String systemPrompt = "s".repeat(8_000);
        List<Integer> promptTokens = new ArrayList<>();
        when(aiClient.contextWindowTokens()).thenReturn(contextWindow);
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt())).thenAnswer(invocation -> {
            List<AiMessage> history = invocation.getArgument(0);
            String message = invocation.getArgument(1);
            if (history.isEmpty()) {
                assertThat(message).isEqualTo(TASK);
            } else {
                assertThat(history).anyMatch(m -> TASK.equals(m.getContent()));
                assertThat(message).isEqualTo(LONG_FEEDBACK);
            }
            promptTokens.add(HistoryCompactor.promptChars(history, systemPrompt, message, List.of()) / charsPerToken);
            return new ChatTurn("{}", List.of(), StopReason.END_TURN, promptTokens.getLast(), 10L);
        });

        new AgentLoop(aiClient, sessionService, new AgentBudget(40, 3, 3, 8000, 8_000, 180_000, 0.7))
                .run(ctx, TASK, longFeedbackEveryRound(systemPrompt));

        assertThat(promptTokens).hasSize(40).allSatisfy(tokens -> assertThat(tokens).isLessThan(contextWindow));
        assertThat(promptTokens).anySatisfy(tokens -> assertThat(tokens).isGreaterThan(contextWindow / 2));
    }

    @Test
    void run_promptTooLongWithoutNativeTools_retriesWithTheReadResultsShortened() {
        when(aiClient.isPromptTooLongError(any())).thenReturn(true);
        List<List<String>> requests = new ArrayList<>();
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt())).thenAnswer(invocation -> {
            List<String> contents = new ArrayList<>(invocation.<List<AiMessage>>getArgument(0).stream()
                    .map(AiMessage::getContent).toList());
            contents.add(invocation.getArgument(1));
            requests.add(contents);
            if (requests.size() == 3) {
                throw new HttpClientErrorException(HttpStatus.BAD_REQUEST, "too long");
            }
            return ChatTurn.text("{}");
        });

        new AgentLoop(aiClient, sessionService, new AgentBudget(3, 3, 3, 8000, 8_000, 180_000, 0.7))
                .run(ctx, TASK, longFeedbackEveryRound("sys"));

        assertThat(requests.get(2)).containsExactly(TASK, "{}", LONG_FEEDBACK, "{}", LONG_FEEDBACK);
        List<String> retried = requests.get(3);
        assertThat(retried).hasSize(5);
        assertThat(retried.getFirst()).isEqualTo(TASK);
        assertThat(retried.get(2)).startsWith("Review tool results:").contains("chars truncated")
                .hasSizeLessThan(8_100);
        assertThat(retried.getLast()).isEqualTo(LONG_FEEDBACK);
    }

    private static final String LONG_FEEDBACK = "Review tool results:\n" + "x".repeat(16_000);

    private static AgentStrategy longFeedbackEveryRound(String systemPrompt) {
        return new AgentStrategy() {
            @Override public String systemPrompt() { return systemPrompt; }
            @Override public StepDecision step(AgentRunContext c, String r, int round) {
                return new StepDecision.Continue(LONG_FEEDBACK);
            }
            @Override public LoopOutcome onBudgetExhausted(AgentRunContext c) {
                return LoopOutcome.success(c.baseBranch(), null);
            }
        };
    }

    @Test
    void run_firstMessageThatFillsMostOfTheContextWindow_isLogged(CapturedOutput output) {
        when(aiClient.contextWindowTokens()).thenReturn(200_000);
        when(aiClient.chat(anyList(), anyString(), anyList(), anyString(), anyInt())).thenReturn(ChatTurn.text("done"));

        loop().run(ctx, "x".repeat(300_000), new AgentStrategy() {
            @Override public String systemPrompt() { return "sys"; }
            @Override public StepDecision step(AgentRunContext c, String r, int round) {
                return new StepDecision.Finish(LoopOutcome.success(c.baseBranch(), r));
            }
            @Override public LoopOutcome onBudgetExhausted(AgentRunContext c) {
                throw new AssertionError("budget should not be exhausted");
            }
        });

        assertThat(output).contains(
                "AgentLoop for issue #42: the system prompt, tool descriptions and first message take up about 75");
    }

    @Test
    void run_promptTooLong_retriesWithTheLastExchangesAndTheTaskWithoutPersistingACopy() {
        when(aiClient.isPromptTooLongError(any())).thenReturn(true);
        List<List<AiMessage>> requests = new ArrayList<>();
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt()))
                .thenAnswer(invocation -> {
                    requests.add(List.copyOf(invocation.getArgument(0)));
                    if (requests.size() == 4) {
                        throw new HttpClientErrorException(HttpStatus.BAD_REQUEST, "too long");
                    }
                    return ChatTurn.text("answer-" + requests.size());
                });

        // The history budget is far from reached: the provider's limit is what counts here.
        LoopOutcome outcome = loop().run(ctx, TASK, new AgentStrategy() {
            @Override public String systemPrompt() { return "sys"; }
            @Override public StepDecision step(AgentRunContext c, String r, int round) {
                return round < 4
                        ? new StepDecision.Continue("next-" + round)
                        : new StepDecision.Finish(LoopOutcome.success(c.baseBranch(), r));
            }
            @Override public LoopOutcome onBudgetExhausted(AgentRunContext c) {
                throw new AssertionError("budget should not be exhausted");
            }
        });

        assertThat(outcome.success()).isTrue();
        assertThat(requests.get(3)).hasSize(6);
        List<AiMessage> retried = requests.get(4);
        assertThat(retried).hasSize(4);
        assertThat(retried.getFirst().getContent()).isEqualTo(TASK);
        assertThat(retried.get(1).getContent()).contains("aggressively compacted");
        assertThat(retried.subList(2, 4)).extracting(AiMessage::getContent).containsExactly("next-2", "answer-3");
        verify(sessionService, times(1)).flushMessages(any(),
                argThat(messages -> messages.contains(new PendingMessage("user", TASK))), anyLong(), anyLong());
    }

    /**
     * Verifies that {@link AgentLoop} correctly forwards native tool-call results
     * back to the AI provider as a properly-structured conversation history:
     * <ul>
     *   <li>The previous {@code assistant} turn carries its {@code tool_calls} so
     *       providers can correlate {@code tool_result} blocks by id (Anthropic +
     *       OpenAI reject mismatched ids).</li>
     *   <li>Each {@link StepDecision.ToolCallResult} becomes a separate
     *       {@code tool}-role {@link AiMessage} with the right {@code toolCallId}.</li>
     *   <li>No spurious empty user message is inserted between rounds when the
     *       strategy provides no follow-up text.</li>
     *   <li>The flushed batch carries the same payload, so the exchange can be
     *       replayed by a follow-up run.</li>
     * </ul>
     */
    @Nested
    class NativeToolResults {

        @Test
        void continueWithToolResults_emitsAssistantWithToolCallsAndOneToolMessagePerResult() {
            when(aiClient.supportsNativeTools()).thenReturn(true);

            // Round 1: model emits two tool_calls.
            ToolCall call1 = new ToolCall("call_aaa", "cat", null);
            ToolCall call2 = new ToolCall("call_bbb", "rg",  null);
            ChatTurn round1 = new ChatTurn("inspecting…", List.of(call1, call2), StopReason.TOOL_USE, 0L, 0L);
            // Round 2: model returns final text and we Finish.
            ChatTurn round2 = new ChatTurn("done", List.of(), StopReason.END_TURN, 0L, 0L);

            when(aiClient.chat(anyList(), anyString(), anyList(), anyString(), anyInt()))
                    .thenReturn(round1, round2);

            AtomicInteger callCount = new AtomicInteger();
            AgentStrategy strategy = nativeStrategy(List.of(new ToolDescriptor("cat", "read", null),
                    new ToolDescriptor("rg", "search", null)), (c, turn) -> {
                if (callCount.incrementAndGet() == 1) {
                    return new StepDecision.ContinueWithToolResults(List.of(
                            new StepDecision.ToolCallResult("call_aaa", "file content of cat"),
                            new StepDecision.ToolCallResult("call_bbb", "rg found 3 matches")
                    ), null);
                }
                return new StepDecision.Finish(LoopOutcome.success(c.baseBranch(), null));
            });

            LoopOutcome outcome = nativeLoop().run(ctx, "go", strategy);

            assertThat(outcome.success()).isTrue();

            // Capture the history passed into round 2 — that's where the assistant+toolCalls and
            // the two tool-role messages from round 1 must show up.
            @SuppressWarnings("unchecked")
            ArgumentCaptor<List<AiMessage>> historyCaptor = ArgumentCaptor.forClass(List.class);
            verify(aiClient, times(2))
                    .chat(historyCaptor.capture(), anyString(), anyList(), anyString(), anyInt());

            List<AiMessage> round2History = historyCaptor.getAllValues().get(1);
            // Expect: user("go"), assistant(toolCalls=[call_aaa, call_bbb]), tool(call_aaa), tool(call_bbb)
            assertThat(round2History).hasSize(4);
            assertThat(round2History.get(0).getRole()).isEqualTo("user");
            assertThat(round2History.get(0).getContent()).isEqualTo("go");

            AiMessage assistant = round2History.get(1);
            assertThat(assistant.getRole()).isEqualTo("assistant");
            assertThat(assistant.getToolCalls()).extracting(ToolCall::id)
                    .containsExactly("call_aaa", "call_bbb");

            AiMessage toolA = round2History.get(2);
            assertThat(toolA.getRole()).isEqualTo("tool");
            assertThat(toolA.getToolCallId()).isEqualTo("call_aaa");
            assertThat(toolA.getToolResult()).isEqualTo("file content of cat");

            AiMessage toolB = round2History.get(3);
            assertThat(toolB.getRole()).isEqualTo("tool");
            assertThat(toolB.getToolCallId()).isEqualTo("call_bbb");
            assertThat(toolB.getToolResult()).isEqualTo("rg found 3 matches");

            // The first round is flushed as one batch; the session log receives the
            // tool results too (textual mirror for post-hoc review) plus the native
            // payload that lets a later run replay the pair, with no spurious
            // follow-up user message since the strategy supplied none.
            verify(sessionService).flushMessages(any(), eq(List.of(
                    new PendingMessage("user", "go"),
                    new PendingMessage("assistant", "inspecting…",
                            new PendingMessage.ToolPayload(List.of(call1, call2), null)),
                    new PendingMessage("tool", "[call_aaa] file content of cat",
                            new PendingMessage.ToolPayload(null, "call_aaa")),
                    new PendingMessage("tool", "[call_bbb] rg found 3 matches",
                            new PendingMessage.ToolPayload(null, "call_bbb")))),
                    anyLong(), anyLong());
        }

        @Test
        void finishOnAToolCallRound_persistsTheAssistantTurnWithTheResultsItRan() {
            when(aiClient.supportsNativeTools()).thenReturn(true);

            // The coding agent's normal ending: one round announces a patch, runs it, sees a
            // diff and stops. The loop is the only writer of the session, so a Finish that
            // drops the results leaves the turn answered by nothing.
            ToolCall call = new ToolCall("call_aaa", "patch-file", null);
            ChatTurn round1 = new ChatTurn("", List.of(call), StopReason.TOOL_USE, 0L, 0L);
            when(aiClient.chat(anyList(), anyString(), anyList(), anyString(), anyInt()))
                    .thenReturn(round1);

            AgentStrategy strategy = nativeStrategy(List.of(new ToolDescriptor("patch-file", "patch", null)),
                    (c, turn) -> new StepDecision.Finish(LoopOutcome.success(c.baseBranch(), null),
                            List.of(new StepDecision.ToolCallResult("call_aaa",
                                    "patched tests/e2e/features/Feature.feature (EXACT)"))));

            LoopOutcome outcome = nativeLoop().run(ctx, "go", strategy);

            assertThat(outcome.success()).isTrue();
            // One AI call, one flush: the terminal round carries the pair in its own batch.
            verify(aiClient, times(1))
                    .chat(anyList(), anyString(), anyList(), anyString(), anyInt());
            verify(sessionService).flushMessages(any(), eq(List.of(
                    new PendingMessage("user", "go"),
                    new PendingMessage("assistant", "",
                            new PendingMessage.ToolPayload(List.of(call), null)),
                    new PendingMessage("tool", "[call_aaa] patched tests/e2e/features/Feature.feature (EXACT)",
                            new PendingMessage.ToolPayload(null, "call_aaa")))),
                    anyLong(), anyLong());
        }

        @Test
        void continueWithToolResults_deliversTheFollowUpTextAsTheNextUserTurn() {
            when(aiClient.supportsNativeTools()).thenReturn(true);

            ToolCall call = new ToolCall("call_aaa", "cat", null);
            ChatTurn round1 = new ChatTurn("reading", List.of(call), StopReason.TOOL_USE, 0L, 0L);
            ChatTurn round2 = new ChatTurn("final answer", List.of(), StopReason.END_TURN, 0L, 0L);
            when(aiClient.chat(anyList(), anyString(), anyList(), anyString(), anyInt()))
                    .thenReturn(round1, round2);

            AtomicInteger callCount = new AtomicInteger();
            AgentStrategy strategy = nativeStrategy(List.of(new ToolDescriptor("cat", "read", null)), (c, turn) -> {
                if (callCount.incrementAndGet() == 1) {
                    // The writer's wrap-up round: the calls are refused and the follow
                    // slot carries the instruction the model has to answer.
                    return new StepDecision.ContinueWithToolResults(List.of(
                            new StepDecision.ToolCallResult("call_aaa",
                                    "not executed — the repository-context budget is exhausted")),
                            "## Context rounds exhausted\n\nReturn your final answer now.");
                }
                return new StepDecision.Finish(LoopOutcome.success(c.baseBranch(), null));
            });

            nativeLoop().run(ctx, "go", strategy);

            // The model only learns about the wrap-up round through this second request:
            // the skipped result, the assistant turn it answers, and the instruction as
            // the next user turn.
            @SuppressWarnings("unchecked")
            ArgumentCaptor<List<AiMessage>> historyCaptor = ArgumentCaptor.forClass(List.class);
            ArgumentCaptor<String> messageCaptor = ArgumentCaptor.forClass(String.class);
            verify(aiClient, times(2)).chat(historyCaptor.capture(), messageCaptor.capture(),
                    anyList(), anyString(), anyInt());

            // The wrap-up instruction is the request's user message — that is how the model
            // learns that the budget is spent and that it has to answer now.
            assertThat(messageCaptor.getAllValues().get(1)).contains("Context rounds exhausted");
            List<AiMessage> round2History = historyCaptor.getAllValues().get(1);
            assertThat(round2History).extracting(AiMessage::getRole)
                    .containsExactly("user", "assistant", "tool");
            assertThat(round2History.get(1).getToolCalls()).extracting(ToolCall::id).containsExactly("call_aaa");
            assertThat(round2History.get(2).getToolResult())
                    .isEqualTo("not executed — the repository-context budget is exhausted");

            // The round is also written to the session log, wrap-up included, so a
            // follow-up run replays the instruction that ended the refused exchange.
            verify(sessionService).flushMessages(any(), eq(List.of(
                    new PendingMessage("user", "go"),
                    new PendingMessage("assistant", "reading",
                            new PendingMessage.ToolPayload(List.of(call), null)),
                    new PendingMessage("tool", "[call_aaa] not executed — the repository-context budget is exhausted",
                            new PendingMessage.ToolPayload(null, "call_aaa")),
                    new PendingMessage("user", "## Context rounds exhausted\n\nReturn your final answer now."))),
                    anyLong(), anyLong());
        }
    }

    /**
     * {@link AgentLoop} picks the right transport (native vs. legacy) based on
     * strategy preference and client capability.
     */
    @Nested
    class ToolModeSelection {

        @Test
        void run_nativeStrategyAndCapableClient_callsChatWithTools() {
            when(aiClient.supportsNativeTools()).thenReturn(true);
            when(aiClient.chat(anyList(), anyString(), anyList(), anyString(), anyInt()))
                    .thenReturn(new ChatTurn("done", List.of(), StopReason.END_TURN, 0L, 0L));

            ToolDescriptor descriptor = new ToolDescriptor("ping", "ping the server", null);

            LoopOutcome outcome = nativeLoop().run(ctx, "go", reportingStrategy(List.of(descriptor)));

            assertThat(outcome.success()).isTrue();
            assertThat(outcome.payload()).isEqualTo("native");
            verify(aiClient, times(1))
                    .chat(anyList(), anyString(), anyList(), anyString(), anyInt());
            verify(aiClient, never())
                    .chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt());
        }

        /** A legacy client, or a native strategy without descriptors, gets a typed text turn. */
        @ParameterizedTest(name = "client supports native tools: {0}, descriptors: {1}")
        @MethodSource("legacyFallbacks")
        void run_nativeStrategyFallsBack_usesTypedTextTurnAndLegacyHandler(
                boolean clientSupportsNativeTools, List<ToolDescriptor> descriptors) {
            when(aiClient.supportsNativeTools()).thenReturn(clientSupportsNativeTools);
            when(aiClient.chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt()))
                    .thenReturn(ChatTurn.text("plain text"));

            LoopOutcome outcome = nativeLoop().run(ctx, "go", reportingStrategy(descriptors));

            assertThat(outcome.payload()).isEqualTo("legacy");
            verify(aiClient).chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt());
        }

        /** Only legacy turns expect the JSON envelope, so only they may be constrained to JSON. */
        @ParameterizedTest(name = "client supports native tools: {0}")
        @ValueSource(booleans = {true, false})
        void run_marksOnlyLegacyTurnsAsJsonReplies(boolean clientSupportsNativeTools) {
            when(aiClient.supportsNativeTools()).thenReturn(clientSupportsNativeTools);
            List<Boolean> jsonExpected = new ArrayList<>();
            when(aiClient.chat(anyList(), anyString(), anyList(), anyString(), anyInt()))
                    .thenAnswer(invocation -> {
                        jsonExpected.add(JsonReplyScope.isActive());
                        return ChatTurn.text("done");
                    });

            nativeLoop().run(ctx, "go", reportingStrategy(List.of(new ToolDescriptor("ping", "ping", null))));

            assertThat(jsonExpected).containsExactly(!clientSupportsNativeTools);
            assertThat(JsonReplyScope.isActive()).isFalse();
        }

        static Stream<Arguments> legacyFallbacks() {
            return Stream.of(
                    Arguments.of(false, List.of(new ToolDescriptor("ping", "ping", null))),
                    Arguments.of(true, List.of()));
        }

        @Test
        void run_chatTurnWithToolCalls_isForwardedToStrategy() {
            when(aiClient.supportsNativeTools()).thenReturn(true);
            ToolCall call = new ToolCall("call_1", "ping", null);
            when(aiClient.chat(anyList(), anyString(), anyList(), anyString(), anyInt()))
                    .thenReturn(new ChatTurn("intermediate", List.of(call), StopReason.TOOL_USE, 0L, 0L));

            AtomicReference<ChatTurn> seen = new AtomicReference<>();
            AgentStrategy strategy = nativeStrategy(List.of(new ToolDescriptor("ping", "ping", null)), (c, turn) -> {
                seen.set(turn);
                return new StepDecision.Finish(LoopOutcome.success(c.baseBranch(), null));
            });

            nativeLoop().run(ctx, "go", strategy);

            assertThat(seen.get()).isNotNull();
            assertThat(seen.get().assistantText()).isEqualTo("intermediate");
            assertThat(seen.get().toolCalls()).hasSize(1);
            assertThat(seen.get().toolCalls().getFirst().id()).isEqualTo("call_1");
        }

        /** A native strategy whose payload names the step that ran: {@code native} or {@code legacy}. */
        private static AgentStrategy reportingStrategy(List<ToolDescriptor> descriptors) {
            return new AgentStrategy() {
                @Override public String systemPrompt() { return "sys"; }
                @Override public StepDecision step(AgentRunContext c, String r, int round) {
                    return new StepDecision.Finish(LoopOutcome.success(c.baseBranch(), "legacy"));
                }
                @Override public StepDecision step(AgentRunContext c, ChatTurn turn, int round) {
                    return new StepDecision.Finish(LoopOutcome.success(c.baseBranch(), "native"));
                }
                @Override public LoopOutcome onBudgetExhausted(AgentRunContext c) {
                    return LoopOutcome.fail(c.baseBranch());
                }
                @Override public ToolingMode preferredToolMode() { return ToolingMode.NATIVE; }
                @Override public List<ToolDescriptor> toolDescriptors() { return descriptors; }
            };
        }
    }

    private AgentLoop nativeLoop() {
        return new AgentLoop(aiClient, sessionService, NATIVE_BUDGET);
    }

    /** A text-mode strategy that finishes on the first response with it as the payload. */
    private static AgentStrategy finishingStrategy() {
        return new AgentStrategy() {
            @Override public String systemPrompt() { return "sys"; }
            @Override public StepDecision step(AgentRunContext c, String r, int round) {
                return new StepDecision.Finish(LoopOutcome.success(c.baseBranch(), r));
            }
            @Override public LoopOutcome onBudgetExhausted(AgentRunContext c) {
                throw new AssertionError("budget should not be exhausted");
            }
        };
    }

    /** What a native strategy does with a turn; {@link #nativeStrategy} supplies the rest. */
    @FunctionalInterface
    private interface TurnStep {
        StepDecision step(AgentRunContext context, ChatTurn turn);
    }

    /**
     * A strategy preferring native tools with the given descriptors: every turn goes to
     * {@code onTurn}, the text step must never run, and an exhausted budget fails.
     */
    private static AgentStrategy nativeStrategy(List<ToolDescriptor> descriptors, TurnStep onTurn) {
        return new AgentStrategy() {
            @Override public String systemPrompt() { return "sys"; }
            @Override public ToolingMode preferredToolMode() { return ToolingMode.NATIVE; }
            @Override public List<ToolDescriptor> toolDescriptors() { return descriptors; }
            @Override public StepDecision step(AgentRunContext c, ChatTurn turn, int round) {
                return onTurn.step(c, turn);
            }
            @Override public StepDecision step(AgentRunContext c, String aiResponse, int round) {
                throw new AssertionError("text step should not be called in NATIVE mode");
            }
            @Override public LoopOutcome onBudgetExhausted(AgentRunContext c) {
                return LoopOutcome.fail(c.baseBranch());
            }
        };
    }
}
