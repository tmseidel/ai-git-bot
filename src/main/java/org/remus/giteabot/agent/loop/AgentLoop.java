package org.remus.giteabot.agent.loop;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.agent.session.AgentSessionService;
import org.remus.giteabot.agent.session.model.PendingMessage;
import org.remus.giteabot.agent.shared.AgentMetricsHolder;
import org.remus.giteabot.ai.AiAuditContext;
import org.remus.giteabot.ai.AiClient;
import org.remus.giteabot.ai.JsonReplyScope;
import org.remus.giteabot.ai.model.AiMessage;
import org.remus.giteabot.ai.model.ChatTurn;
import org.remus.giteabot.ai.model.ToolDescriptor;
import org.remus.giteabot.util.Throwables;
import org.remus.giteabot.workflowrun.WorkflowRunCancelledException;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;

import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Generic agent loop that owns the chat/history/session-sync mechanics shared
 * by every agent flavour. The agent-specific decision logic lives in an
 * {@link AgentStrategy}.
 *
 * <p>Step 6: every round publishes the
 * {@code agent.tool_call.mode_total{mode, provider}} counter and the
 * {@code agent.tool_call.latency_seconds{mode, provider}} timer via
 * {@link AgentMetricsHolder}. When the strategy requests
 * {@link ToolingMode#NATIVE} <em>and</em> the resolved
 * {@link AiClient#supportsNativeTools()} returns {@code true} <em>and</em>
 * the strategy supplies non-empty {@link AgentStrategy#toolDescriptors()},
 * the loop forwards the structured {@link ChatTurn} to
 * {@link AgentStrategy#step(AgentRunContext, ChatTurn, int)}. Otherwise it calls
 * the same {@link AiClient#chat chat} API with no descriptors
 * and forwards the turn to {@link AgentStrategy#stepLegacy}, preserving
 * completion metadata for the legacy text protocol.</p>
 */
@Slf4j
public final class AgentLoop {

    /** The activity reported before every AI call; progress comments translate it (#680). */
    public static final String WAITING_FOR_MODEL = "Waiting for model";

    private final AiClient aiClient;
    private final AgentSessionService sessionService;
    private final AgentBudget budget;
    private final String providerTag;
    private final HistoryCompactor compactor;
    private final TokenUsageTracker tokenTracker;

    public AgentLoop(AiClient aiClient, AgentSessionService sessionService, AgentBudget budget) {
        this.aiClient = aiClient;
        this.sessionService = sessionService;
        this.budget = budget;
        this.providerTag = aiClient == null ? "unknown"
                : aiClient.getClass().getSimpleName().toLowerCase(Locale.ROOT);
        this.compactor = new HistoryCompactor(budget.maxHistoryChars(), 4);
        this.tokenTracker = new TokenUsageTracker(budget.proactiveCompactionThreshold());
    }

    public AgentBudget budget() {
        return budget;
    }

    /**
     * Runs the loop until the strategy returns {@link StepDecision.Finish} or
     * the {@link AgentBudget#maxRounds()} cap is reached.
     *
     * <p>An operator can cancel the run on the Workflow runs page (#764). The request is checked at
     * every round boundary: before each round's AI call and once more when the loop ends, so the
     * round in progress (its AI call and tool calls) completes, but no further round starts and the
     * caller publishes nothing of the cancelled run.</p>
     *
     * @throws WorkflowRunCancelledException when an operator cancelled the run
     */
    public LoopOutcome run(AgentRunContext ctx, String initialUserMessage, AgentStrategy strategy) {
        LoopOutcome outcome = runRounds(ctx, initialUserMessage, strategy);
        WorkflowRunCancelledException.throwIfRequested();
        return outcome;
    }

    private LoopOutcome runRounds(AgentRunContext ctx, String initialUserMessage, AgentStrategy strategy) {
        String systemPrompt = strategy.systemPrompt();
        List<AiMessage> history = new ArrayList<>(sessionService.toAiMessages(ctx.session()));
        // Messages produced during a round are accumulated here and persisted in a
        // single transaction at the round boundary (see flushRound) instead of one
        // transaction per message.
        List<PendingMessage> pending = new ArrayList<>();
        pending.add(new PendingMessage("user", initialUserMessage));
        String currentMessage = initialUserMessage;
        AiMessage closingReminder = null;
        // The task of this run: compaction may drop anything but this message.
        AiMessage taskMessage = AiMessage.builder().role("user").content(initialUserMessage).build();

        ToolingMode resolvedMode = resolveMode(strategy);
        ctx.setToolingMode(resolvedMode);
        List<ToolDescriptor> tools = resolvedMode == ToolingMode.NATIVE
                ? strategy.toolDescriptors() : List.of();
        log.debug("AgentLoop starting for issue #{}: provider={}, mode={}, tools={}",
                ctx.issueNumber(), providerTag, resolvedMode, tools.size());
        tokenTracker.useContextWindow(aiClient.contextWindowTokens());
        tokenTracker.warnIfLittleRoomForHistory("AgentLoop for issue #" + ctx.issueNumber(),
                HistoryCompactor.promptChars(List.of(), systemPrompt, initialUserMessage, tools));

        for (int round = 1; round <= budget.maxRounds(); round++) {
            WorkflowRunCancelledException.throwIfRequested();
            if (ctx.progressConsumer() != null) {
                ctx.progressConsumer().accept(new AgentRunContext.ProgressUpdate(
                        round, WAITING_FOR_MODEL, 0));
            }
            // The closing rounds keep their descriptors: empty the list and every client
            // falls back to its plain-text message shape, which cannot carry the tool
            // exchanges those rounds replay (see the writer's wrap-up round).
            log.debug("AgentLoop round {}/{} for issue #{}: calling AI (history={} msgs, prompt={} chars, mode={}, tools={})",
                    round, budget.maxRounds(), ctx.issueNumber(), history.size(),
                    currentMessage == null ? 0 : currentMessage.length(), resolvedMode, tools.size());

            AgentMetricsHolder.recordToolCallMode(modeTag(resolvedMode), providerTag);

            if (closingReminder == null) {
                String reminder = strategy.roundBudgetReminder(budget.maxRounds() - round + 1, resolvedMode);
                if (reminder != null && !reminder.isBlank()) {
                    closingReminder = AiMessage.builder().role("user").content(reminder).build();
                    pending.add(new PendingMessage("user", reminder));
                }
            }
            if (closingReminder != null && !history.contains(closingReminder)) {
                history.add(closingReminder);
            }
            HistoryCompactor.restoreTask(history, currentMessage, taskMessage);
            long started = System.nanoTime();
            ChatTurn turn;
            try {
                turn = callAiWithRetry(history, currentMessage, tools, systemPrompt, round, closingReminder,
                        taskMessage);
            } finally {
                AgentMetricsHolder.recordLatency(modeTag(resolvedMode), providerTag,
                        Duration.ofNanos(System.nanoTime() - started));
            }

            String aiResponse = turn.assistantText();
            log.debug("AgentLoop round {}/{} for issue #{}: AI returned {} chars, {} tool_call(s), reason={}",
                    round, budget.maxRounds(), ctx.issueNumber(),
                    aiResponse == null ? 0 : aiResponse.length(),
                    turn.toolCalls().size(), turn.stopReason());
            pending.add(new PendingMessage("assistant", aiResponse,
                    turn.toolCalls().isEmpty() ? null
                            : new PendingMessage.ToolPayload(turn.toolCalls(), null)));

            // Track token usage (accumulated in-memory on the session; persisted by
            // flushRound) and trigger tool-message truncation when the context
            // budget is exceeded. Two-stage: (1) head+tail truncate tool message
            // content (in-memory and persisted); (2) if the total history still
            // exceeds the context window after truncation, compact it.
            // Compute total prompt character count from the full request shape:
            // history (content + toolResult) + systemPrompt + currentMessage
            // + native tool descriptors. When the provider reports actual
            // inputTokens, those take precedence in TokenUsageTracker.record().
            int promptChars = HistoryCompactor.promptChars(history, systemPrompt, currentMessage, tools);
            tokenTracker.record(ctx.session(), turn, promptChars);
            // The call may have switched to the fallback integration, or back.
            tokenTracker.useContextWindow(aiClient.contextWindowTokens());
            if (tokenTracker.shouldCompactProactively(ctx.session())) {
                log.info("AgentLoop round {}/{} for issue #{}: context budget exceeded (usage: {}%),"
                                + " truncating tool messages",
                        round, budget.maxRounds(), ctx.issueNumber(),
                        String.format("%.1f", tokenTracker.usageFraction(ctx.session()) * 100));
                int maxResultChars = budget.maxToolResultChars();
                // Stage 1: shorten the messages in-memory. The model has just read all of them,
                // the current one included; that one is added to the history below.
                HistoryCompactor.shortenMessages(history, maxResultChars, taskMessage, closingReminder);
                currentMessage = HistoryCompactor.shorten(currentMessage, maxResultChars,
                        taskMessage, closingReminder);
                // Mirror truncation on persisted tool messages
                if (ctx.session().getId() != null) {
                    sessionService.truncateToolMessages(ctx.session().getId(), maxResultChars);
                }
                // Stage 2: if the total history still exceeds the context
                // window budget after truncation, compact messages.
                // Include toolResult (not just content) and tool descriptors
                // in the estimation — these are part of every API call.
                int otherPromptChars = HistoryCompactor.promptChars(List.of(), systemPrompt, currentMessage, tools);
                int promptCharsLeft = HistoryCompactor.promptChars(history, systemPrompt, currentMessage, tools);
                if (tokenTracker.exceedsThreshold(promptCharsLeft)) {
                    log.info("AgentLoop round {}/{} for issue #{}: still over budget after tool truncation"
                                    + " ({} chars > {} threshold), compacting messages",
                            round, budget.maxRounds(), ctx.issueNumber(),
                            promptCharsLeft, tokenTracker.thresholdChars());
                    int freed = compactor.compactToWindow(history, currentMessage, taskMessage,
                            otherPromptChars, tokenTracker);
                    log.info("AgentLoop round {}/{} for issue #{}: compaction removed {} of {} history chars",
                            round, budget.maxRounds(), ctx.issueNumber(), freed,
                            promptCharsLeft - otherPromptChars);
                }
            }

            StepDecision decision;
            long stepStartNanos = System.nanoTime();
            try {
                decision = resolvedMode == ToolingMode.NATIVE
                        ? strategy.step(ctx, turn, round)
                        : strategy.stepLegacy(ctx, turn, round);
            } catch (RuntimeException e) {
                log.error("AgentLoop round {}/{} for issue #{}: strategy.step threw {}: {}",
                        round, budget.maxRounds(), ctx.issueNumber(),
                        e.getClass().getSimpleName(), e.getMessage(), e);
                throw e;
            }
            long stepDurationMs = (System.nanoTime() - stepStartNanos) / 1_000_000;
            if (ctx.auditToolCallConsumer() != null
                    && decision instanceof StepDecision.ContinueWithToolResults(
                            List<StepDecision.ToolCallResult> results, String follow)) {
                Long inTokens = turn.inputTokensReported() ? turn.inputTokens() : null;
                Long outTokens = turn.outputTokensReported() ? turn.outputTokens() : null;
                var toolCalls = turn.toolCalls();
                for (int i = 0; i < Math.min(results.size(), toolCalls.size()); i++) {
                    var tc = toolCalls.get(i);
                    var r = results.get(i);
                    String args = tc.args() != null ? tc.args().toString() : "{}";
                    AgentMetricsHolder.recordToolCall(providerTag);
                    ctx.auditToolCallConsumer().accept(new AgentRunContext.ToolCallRecord(
                            tc.name() != null ? tc.name() : "unknown",
                            args,
                            r.resultText() != null ? r.resultText() : "",
                            true,
                            stepDurationMs,
                            inTokens,
                            outTokens,
                            round));
                }
            }
            if (decision instanceof StepDecision.Finish(
                    LoopOutcome outcome, List<StepDecision.ToolCallResult> executedCalls
            )) {
                log.debug("AgentLoop round {}/{} for issue #{}: strategy decided FINISH ({} executed call(s))",
                        round, budget.maxRounds(), ctx.issueNumber(), executedCalls.size());
                // The terminal round may have run tools before deciding to stop. Its results
                // belong to the assistant turn already buffered above, and the session only
                // keeps the pair when they are flushed in the same batch — a turn whose ids
                // stay unanswered is replayed as prose, which is how a follow-up run ends up
                // repeating an edit whose outcome the previous run never recorded.
                for (StepDecision.ToolCallResult result : executedCalls) {
                    pending.add(new PendingMessage("tool",
                            "[" + result.toolCallId() + "] " + result.resultText(),
                            new PendingMessage.ToolPayload(null, result.toolCallId())));
                }
                flushRound(ctx, pending);
                return outcome;
            }
            // The user message that drove this round and the assistant turn must always be
            // recorded in the in-flight history so the next AI call sees them. For native
            // rounds the assistant turn additionally carries the tool_calls payload so the
            // following tool-role messages can correlate by id (Anthropic/OpenAI both reject
            // tool messages whose call id is unknown to the preceding assistant message).
            if (currentMessage != null && !currentMessage.isEmpty()) {
                history.add(AiMessage.builder().role("user").content(currentMessage).build());
            }
            history.add(turn.toAssistantMessage());

            if (decision instanceof StepDecision.ContinueWithToolResults(
                    List<StepDecision.ToolCallResult> results, String follow
            )) {
                log.debug("AgentLoop round {}/{} for issue #{}: strategy decided CONTINUE_WITH_TOOL_RESULTS ({} results)",
                        round, budget.maxRounds(), ctx.issueNumber(), results.size());
                for (StepDecision.ToolCallResult r : results) {
                    history.add(AiMessage.builder()
                            .role("tool")
                            .toolCallId(r.toolCallId())
                            .toolResult(r.resultText())
                            .build());
                    // The row keeps a textual marker for post-hoc review and carries the
                    // native call id, so a follow-up run can rebuild the pair for the
                    // provider instead of replaying an orphaned tool message.
                    pending.add(new PendingMessage("tool",
                            "[" + r.toolCallId() + "] " + r.resultText(),
                            new PendingMessage.ToolPayload(null, r.toolCallId())));
                }
                currentMessage = (follow == null || follow.isEmpty()) ? "" : follow;
                if (!currentMessage.isEmpty()) {
                    pending.add(new PendingMessage("user", currentMessage));
                }
                flushRound(ctx, pending);
                continue;
            }

            log.debug("AgentLoop round {}/{} for issue #{}: strategy decided CONTINUE",
                    round, budget.maxRounds(), ctx.issueNumber());
            String next = ((StepDecision.Continue) decision).nextUserMessage();
            currentMessage = next;
            pending.add(new PendingMessage("user", currentMessage));
            flushRound(ctx, pending);
        }

        log.warn("AgentLoop exhausted {} rounds without final decision (issue #{})",
                budget.maxRounds(), ctx.issueNumber());
        AiAuditContext.markRoundLimitReached();
        return strategy.onBudgetExhausted(ctx);
    }

    /**
     * Persists the round's accumulated messages and the session's current
     * cumulative token counts in a single transaction, then clears the pending
     * buffer. A no-op when there is nothing to flush.
     *
     * <p>The context's session reference is intentionally <em>not</em> rebound to
     * the returned managed entity: {@link AgentSessionService#flushMessages}
     * re-fetches the row by id every round and the in-memory cumulative token
     * totals accumulate on the stable session reference, so rebinding would only
     * churn object identity (and risk lazy-loading a detached proxy) for no
     * functional gain.</p>
     */
    private void flushRound(AgentRunContext ctx, List<PendingMessage> pending) {
        if (pending.isEmpty()) {
            return;
        }
        // Transient sessions (e.g. the read-only review agent) have no id and are
        // never persisted; drop the buffer without touching the database.
        if (ctx.session().getId() == null) {
            pending.clear();
            return;
        }
        // Pass an immutable snapshot: the caller clears the live buffer right
        // after this returns, and the service must not alias the loop's state.
        sessionService.flushMessages(
                ctx.session().getId(),
                List.copyOf(pending),
                ctx.session().getTotalInputTokens(),
                ctx.session().getTotalOutputTokens());
        pending.clear();
    }

    private ToolingMode resolveMode(AgentStrategy strategy) {
        boolean clientSupportsNative = aiClient != null && aiClient.supportsNativeTools();
        ToolingMode resolved = ToolingMode.resolve(
                strategy.preferredToolMode(),
                clientSupportsNative,
                !strategy.toolDescriptors().isEmpty());
        if (strategy.preferredToolMode() == ToolingMode.NATIVE && resolved == ToolingMode.LEGACY) {
            if (!clientSupportsNative) {
                log.debug("Strategy requested NATIVE tools but client {} does not support them; "
                        + "falling back to LEGACY", providerTag);
            } else {
                log.debug("Strategy requested NATIVE tools but supplied no descriptors; falling back to LEGACY");
            }
        }
        return resolved;
    }

    private static String modeTag(ToolingMode mode) {
        return mode == ToolingMode.NATIVE ? "native" : "legacy";
    }

    /**
     * Calls the AI with a bounded retry for recoverable provider failures.
     * When the provider rejects the request because the prompt exceeds its
     * context window, this method aggressively compacts the in-memory history
     * (keeping only the last 2 compaction units) and retries once.
     * Transient network failures are also retried once without modifying the
     * conversation: socket write failures (broken pipe, connection reset,
     * connection aborted) and streaming transport failures wrapped in
     * {@link ResourceAccessException} (read timeout, mid-stream connection
     * drop, malformed stream line — see {@link
     * org.remus.giteabot.ai.StreamingLineReader}), and HTTP 408 request timeouts.
     *
     * <p>All other failures, and any failure on the second attempt, are
     * re-thrown to the caller.</p>
     *
     * @return the {@link ChatTurn} from the successful AI call
     * @throws RuntimeException if the failure is not retryable or the retry fails
     */
    private ChatTurn callAiWithRetry(List<AiMessage> history, String currentMessage,
                                     List<ToolDescriptor> tools, String systemPrompt, int round,
                                     AiMessage closingReminder, AiMessage taskMessage) {
        int maxAttempts = 2;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                if (attempt > 1) {
                    // A retry repeats the round's AI call; the audit log keeps its round number.
                    AiAuditContext.markRetry();
                }
                if (tools.isEmpty()) {
                    // Legacy protocol: the reply is the strategy's JSON envelope.
                    return JsonReplyScope.expectJson(() -> aiClient.chat(history, currentMessage, tools,
                            systemPrompt, budget.maxTokensPerCall()));
                }
                return aiClient.chat(history, currentMessage, tools, systemPrompt,
                        budget.maxTokensPerCall());
            } catch (RuntimeException e) {
                boolean promptTooLong = e instanceof HttpClientErrorException clientError
                        && clientError.getStatusCode().value() != HttpStatus.REQUEST_TIMEOUT.value()
                        && aiClient.isPromptTooLongError(clientError);
                boolean transientNetworkFailure = isTransientNetworkFailure(e);

                if (attempt == maxAttempts || (!promptTooLong && !transientNetworkFailure)) {
                    throw e;
                }

                if (promptTooLong) {
                    log.warn("AgentLoop: AI call failed with prompt-too-long error on attempt {}/{}. "
                            + "Aggressively compacting history and retrying. Error: {}",
                            attempt, maxAttempts, e.getMessage());
                    HistoryCompactor.shortenReadMessages(history, budget.maxToolResultChars(),
                            taskMessage, closingReminder);
                    // Aggressive compaction: keep only the last 2 compaction units
                    compactor.compactAggressively(history);
                    if (closingReminder != null && !history.contains(closingReminder)) {
                        history.add(closingReminder);
                    }
                    HistoryCompactor.restoreTask(history, currentMessage, taskMessage);
                } else {
                    log.warn("AgentLoop: AI call failed with a transient network error on attempt {}/{}. "
                            + "Retrying without changing history. Error: {}",
                            attempt, maxAttempts, e.getMessage());
                }
            }
        }
        // Unreachable, but keeps the compiler happy
        throw new IllegalStateException("callAiWithRetry: exceeded max retries");
    }

    static boolean isTransientNetworkFailure(Throwable error) {
        return Throwables.hasCause(error, AgentLoop::isTransientNetworkCause);
    }

    private static boolean isTransientNetworkCause(Throwable cause) {
        // Streaming transport failures surface as ResourceAccessException
        // (read timeout / mid-stream drop / malformed line — see
        // StreamingLineReader); a retry is the intended recovery, so treat
        // the whole family as transient rather than matching the message.
        return switch (cause) {
            case HttpClientErrorException clientError ->
                    clientError.getStatusCode().value() == HttpStatus.REQUEST_TIMEOUT.value();
            case ResourceAccessException resourceAccessException -> true;
            case SocketTimeoutException socketTimeoutException -> true;
            case SocketException socketException -> {
                String message = socketException.getMessage();
                if (message == null) {
                    yield false;
                }
                String normalized = message.toLowerCase(Locale.ROOT);
                yield normalized.contains("broken pipe")
                        || normalized.contains("connection reset")
                        || normalized.contains("connection aborted");
            }
            default -> false;
        };
    }
}
