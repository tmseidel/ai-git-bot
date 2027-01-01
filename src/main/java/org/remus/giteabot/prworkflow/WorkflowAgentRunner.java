package org.remus.giteabot.prworkflow;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.agent.issueimpl.AiResponseParser;
import org.remus.giteabot.agent.loop.AgentBudget;
import org.remus.giteabot.agent.loop.HistoryCompactor;
import org.remus.giteabot.agent.loop.TokenUsageTracker;
import org.remus.giteabot.agent.loop.ToolingMode;
import org.remus.giteabot.agent.model.ImplementationPlan;
import org.remus.giteabot.ai.AiAuditContext;
import org.remus.giteabot.ai.AiClient;
import org.remus.giteabot.ai.JsonReplyScope;
import org.remus.giteabot.ai.model.AiMessage;
import org.remus.giteabot.ai.model.ChatTurn;
import org.remus.giteabot.ai.model.ToolCall;
import org.remus.giteabot.ai.model.ToolDescriptor;
import org.remus.giteabot.util.TextSupport;
import org.remus.giteabot.workflowrun.WorkflowRunCancelledException;
import org.springframework.web.client.HttpClientErrorException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Lightweight chat-and-dispatch loop shared by the PR-workflow agents (E2E planner, author and
 * runner, unit-test author, readme-sync, i18n-coverage).
 *
 * <p>This is intentionally a separate, simpler runner than
 * {@link org.remus.giteabot.agent.loop.AgentLoop}: the coding/writer loop is tied to
 * {@code AgentSession} persistence, the {@code AgentToolRouter}, branch switching and an
 * {@code AgentRunContext} that assumes a cloned source-repository workspace. The workflow agents
 * have none of these — they only dispatch their own {@code PR_WORKFLOW} tools (plus the read-only
 * catalogue tools of the {@link WorkflowToolSurface}) and care about chat turns and tool results.
 * The loop mirrors the agent loop's tooling-mode resolution: native function calling when the
 * provider supports it, transparent legacy-envelope fallback otherwise.</p>
 *
 * <p>What differs per workflow — the executor and its context — comes in as a
 * {@link ToolDispatcher}. The limits (rounds, tokens per call, history characters) come from the
 * shared {@code agent.budget.*} settings, see {@link WorkflowAgentSetup#runner}.</p>
 */
@Slf4j
public final class WorkflowAgentRunner {

    private static final int MAX_AI_ATTEMPTS = 2;

    /** Executes one of the workflow's own tools with named arguments and returns its textual result. */
    @FunctionalInterface
    public interface ToolDispatcher {
        String execute(String toolName, Map<String, Object> args);
    }

    private final AiClient aiClient;
    private final ToolDispatcher toolDispatcher;
    /**
     * The run's tool surface: the workflow's own tools plus the read-only catalogue tools. A
     * {@code null} surface (tests that build the runner directly) means own-tools-only.
     */
    private final WorkflowToolSurface surface;
    private final List<ToolDescriptor> toolDescriptors;
    private final String systemPrompt;
    private final AgentBudget budget;
    private final String agentLabel;
    private final HistoryCompactor compactor;
    private final TokenUsageTracker tokenTracker;
    /**
     * Tool name → ordered argument-property names (required first, then optional, schema order) —
     * used to zip the legacy envelope's positional {@code args} array back to a named map.
     */
    private final Map<String, List<String>> argOrderByTool;
    /** Tool name → property name → JSON schema type, used to coerce legacy positional args. */
    private final Map<String, Map<String, String>> argTypeByTool;
    private final AiResponseParser legacyEnvelopeParser = new AiResponseParser();

    /**
     * @param budget the run's limits; the history is compacted before an AI call once it exceeds
     *               {@code maxHistoryChars} or the prompt no longer fits the model's context window
     */
    public WorkflowAgentRunner(AiClient aiClient,
                               ToolDispatcher toolDispatcher,
                               WorkflowToolSurface surface,
                               List<ToolDescriptor> toolDescriptors,
                               String systemPrompt,
                               AgentBudget budget,
                               String agentLabel) {
        this.aiClient = aiClient;
        this.toolDispatcher = toolDispatcher;
        this.surface = surface;
        this.toolDescriptors = toolDescriptors == null ? List.of() : List.copyOf(toolDescriptors);
        this.systemPrompt = systemPrompt;
        this.budget = budget;
        this.agentLabel = agentLabel == null ? "workflow-agent" : agentLabel;
        this.compactor = new HistoryCompactor(budget.maxHistoryChars(), 4);
        this.tokenTracker = new TokenUsageTracker(budget.proactiveCompactionThreshold());
        this.argOrderByTool = WorkflowAgentRunnerSupport.buildArgOrderIndex(this.toolDescriptors);
        this.argTypeByTool = WorkflowAgentRunnerSupport.buildArgTypeIndex(this.toolDescriptors);
    }

    /** One executed tool call with the textual result returned to the model. */
    public record ToolInvocation(String toolName, Map<String, Object> args, String result) {

        /** Whether the executor reported success (its result starts with {@code OK}). */
        public boolean succeeded() {
            return result != null && result.startsWith("OK");
        }
    }

    /**
     * Result of one {@link #run(String)} call.
     *
     * @param lastAssistantText final assistant text (empty when the model only emitted tool calls
     *                          in the last round)
     * @param toolInvocations   every tool that was dispatched, in order
     * @param rounds            number of round-trips actually consumed
     * @param budgetExhausted   {@code true} when the loop hit {@link AgentBudget#maxRounds()} without a
     *                          text-only assistant turn
     */
    public record Result(String lastAssistantText,
                         List<ToolInvocation> toolInvocations,
                         int rounds,
                         boolean budgetExhausted) {
        public Result {
            toolInvocations = toolInvocations == null ? List.of() : List.copyOf(toolInvocations);
        }

        /** Number of successful calls of {@code toolNames} (lower-case, matched case-insensitively). */
        public int successCount(Set<String> toolNames) {
            return countSucceeded(toolInvocations, toolNames);
        }
    }

    /**
     * Runs the loop. Returns when the model produces a text-only turn (final answer) or the loop
     * runs out of rounds.
     *
     * <p>Like the coding agent's loop, it stops at a round boundary when an operator cancelled the
     * run (#764): before each round's AI call and once more when it ends.</p>
     *
     * @throws RuntimeException when an AI call fails (after the retries): the workflow fails
     *         instead of mistaking the failure for an agent with nothing to do
     * @throws WorkflowRunCancelledException when an operator cancelled the run
     */
    public Result run(String initialUserMessage) {
        Result result = runRounds(initialUserMessage);
        WorkflowRunCancelledException.throwIfRequested();
        return result;
    }

    private Result runRounds(String initialUserMessage) {
        ToolingMode mode = WorkflowAgentRunnerSupport.resolveMode(aiClient, toolDescriptors);
        // Legacy mode sends no tool descriptors: the tools are described in the prompt.
        List<ToolDescriptor> tools = mode == ToolingMode.NATIVE ? toolDescriptors : List.of();
        List<AiMessage> history = new ArrayList<>();
        AiMessage taskMessage = AiMessage.builder().role("user").content(initialUserMessage).build();
        String currentMessage = initialUserMessage;
        List<ToolInvocation> invocations = new ArrayList<>();
        String lastAssistantText = "";
        tokenTracker.useContextWindow(aiClient.contextWindowTokens());
        tokenTracker.warnIfLittleRoomForHistory(agentLabel,
                HistoryCompactor.promptChars(List.of(), systemPrompt, initialUserMessage, tools));

        for (int round = 1; round <= budget.maxRounds(); round++) {
            WorkflowRunCancelledException.throwIfRequested();
            int freed = compactor.compact(history);
            if (freed > 0) {
                log.debug("[{}] round {}: compacted history, freed {} chars", agentLabel, round, freed);
            }
            tokenTracker.useContextWindow(aiClient.contextWindowTokens());
            fitIntoContextWindow(history, currentMessage, taskMessage, tools, round);
            HistoryCompactor.restoreTask(history, currentMessage, taskMessage);
            ChatTurn turn = callAiWithRetry(history, currentMessage, taskMessage, tools);
            tokenTracker.record(turn, HistoryCompactor.promptChars(history, systemPrompt, currentMessage, tools));
            lastAssistantText = turn.assistantText() == null ? "" : turn.assistantText();
            log.debug("[{}] round {}/{}: assistantTextLen={} toolCalls={} stopReason={}",
                    agentLabel, round, budget.maxRounds(),
                    lastAssistantText.length(), turn.toolCalls().size(), turn.stopReason());

            // -------- LEGACY mode: parse JSON envelope, dispatch, feed back ----
            if (mode != ToolingMode.NATIVE) {
                ImplementationPlan plan = legacyEnvelopeParser.parseAiResponse(lastAssistantText);
                List<ImplementationPlan.ToolRequest> requests = plan == null
                        ? List.of() : plan.getEffectiveToolRequests();
                if (requests.isEmpty()) {
                    // No tools requested → terminal turn (model either signalled
                    // DONE / empty runTools or produced unparseable text).
                    return new Result(lastAssistantText, invocations, round, false);
                }
                // Record assistant turn + user-side tool-result message so the
                // model can continue the dialogue in the next round.
                if (currentMessage != null && !currentMessage.isEmpty()) {
                    history.add(AiMessage.builder().role("user").content(currentMessage).build());
                }
                history.add(AiMessage.builder().role("assistant").content(lastAssistantText).build());

                StringBuilder feedback = new StringBuilder("## Tool Execution Results\n\n");
                for (ImplementationPlan.ToolRequest req : requests) {
                    Map<String, Object> args = positionalToNamedArgs(req.getTool(), req.getArgs());
                    String result = surface != null && !surface.handles(req.getTool())
                            ? surface.executeRouted(req.getTool(), req.getArgs())
                            : toolDispatcher.execute(req.getTool(), args);
                    invocations.add(new ToolInvocation(req.getTool(), args, result));
                    feedback.append("### `").append(req.getId() == null ? "?" : req.getId())
                            .append("` (").append(req.getTool()).append(")\n")
                            .append(result == null ? "(no output)" : result)
                            .append("\n\n");
                }
                currentMessage = feedback.toString();
                continue;
            }

            // -------- NATIVE mode ------------------------------------------------
            if (!turn.hasToolCalls()) {
                return new Result(lastAssistantText, invocations, round, false);
            }

            // Append the user/assistant turn pair before processing tool calls.
            if (currentMessage != null && !currentMessage.isEmpty()) {
                history.add(AiMessage.builder().role("user").content(currentMessage).build());
            }
            history.add(turn.toAssistantMessage());

            // Dispatch every tool call to the executor and feed results back.
            for (ToolCall call : turn.toolCalls()) {
                Map<String, Object> args = WorkflowAgentRunnerSupport.extractArgs(call.args());
                String result = surface != null && !surface.handles(call.name())
                        ? surface.executeRouted(call.name(), call.args())
                        : toolDispatcher.execute(call.name(), args);
                invocations.add(new ToolInvocation(call.name(), args, result));
                history.add(AiMessage.builder()
                        .role("tool")
                        .toolCallId(call.id())
                        .toolResult(result)
                        .build());
            }
            // Default to an empty user message so the model continues from tool results.
            currentMessage = "";
        }

        log.warn("[{}] exhausted {} rounds without a terminal text turn", agentLabel, budget.maxRounds());
        AiAuditContext.markRoundLimitReached();
        return new Result(lastAssistantText, invocations, budget.maxRounds(), true);
    }

    /**
     * The number of successful calls of {@code toolNames} in {@code result}; when there are none,
     * the calls the model narrated in its final text are {@link #executeNarratedToolCalls executed}
     * and their successes counted instead.
     */
    public int successesWithNarratedRecovery(Result result, Set<String> toolNames) {
        int successes = result.successCount(toolNames);
        if (successes > 0) {
            return successes;
        }
        return countSucceeded(executeNarratedToolCalls(result.lastAssistantText(), toolNames), toolNames);
    }

    private static int countSucceeded(List<ToolInvocation> invocations, Set<String> toolNames) {
        return (int) invocations.stream()
                .filter(i -> i.toolName() != null && toolNames.contains(i.toolName().toLowerCase(Locale.ROOT)))
                .filter(ToolInvocation::succeeded)
                .count();
    }

    /**
     * Recovery for the "narrated tool call" failure mode: some models (and any model when the
     * prompt grows large) describe their tool invocations as plain text — fenced JSON, leaked
     * {@code <function_calls><invoke ...>} XML or {@code <tool_call>} blocks — instead of emitting
     * them, so {@link #run} sees a text-only turn and dispatches nothing. A second LLM round can
     * fail exactly the same way, so the calls are parsed from {@code assistantText} with
     * {@link NarratedToolCallParser} and executed directly through the workflow's dispatcher; the
     * payloads are fully present in the text.
     *
     * <p>Callers use this when the run dispatched none of the calls they expected. Only calls of
     * {@code toolNames} (lower-case, matched case-insensitively) are executed — the caller decides
     * which tools are safe to replay.</p>
     *
     * @return the executed calls, in order (check {@link ToolInvocation#succeeded()})
     */
    public List<ToolInvocation> executeNarratedToolCalls(String assistantText, Set<String> toolNames) {
        List<ToolInvocation> executed = new ArrayList<>();
        for (NarratedToolCallParser.Call call : NarratedToolCallParser.parse(assistantText)) {
            String name = call.name() == null ? "" : call.name().toLowerCase(Locale.ROOT);
            if (!toolNames.contains(name)) {
                continue;
            }
            String result = toolDispatcher.execute(name, call.args());
            executed.add(new ToolInvocation(name, call.args(), result));
            log.warn("[{}] executed narrated `{}` call (path={}): {}",
                    agentLabel, name, call.args().get("path"), TextSupport.abbreviate(result, 160));
        }
        if (!executed.isEmpty()) {
            log.warn("[{}] recovered {} narrated tool call(s) from assistant text after the run "
                    + "dispatched none", agentLabel, executed.size());
        } else if (NarratedToolCallParser.looksLikeNarratedCall(assistantText, toolNames)) {
            log.warn("[{}] assistant text contains narrated tool-call markers but no calls could be "
                    + "recovered — see DEBUG-level AI response dump", agentLabel);
        }
        return executed;
    }

    /**
     * Zips the legacy envelope's positional {@code args} array back to the named-parameter map the
     * executors expect, using the property order recorded in {@link #argOrderByTool} and coercing
     * each value to its schema type. Extra args beyond the schema are dropped (the executor would
     * reject them anyway); missing args are simply absent from the map so the executor's own
     * required-argument validation can surface a clean error to the model.
     */
    Map<String, Object> positionalToNamedArgs(String toolName, List<String> positional) {
        Map<String, Object> out = new LinkedHashMap<>();
        List<String> order = argOrderByTool.getOrDefault(toolName, List.of());
        if (positional == null || positional.isEmpty() || order.isEmpty()) {
            return out;
        }
        Map<String, String> types = argTypeByTool.getOrDefault(toolName, Map.of());
        int n = Math.min(positional.size(), order.size());
        for (int i = 0; i < n; i++) {
            String prop = order.get(i);
            out.put(prop, WorkflowAgentRunnerSupport.coerceByType(positional.get(i), types.get(prop)));
        }
        return out;
    }

    /**
     * Shrinks the history when the next prompt would be over the compaction threshold of the model's
     * context window: shortens the tool results the model has already seen, and compacts the history
     * if that is not enough.
     */
    private void fitIntoContextWindow(List<AiMessage> history, String currentMessage, AiMessage taskMessage,
                                      List<ToolDescriptor> tools, int round) {
        if (!tokenTracker.exceedsThreshold(
                HistoryCompactor.promptChars(history, systemPrompt, currentMessage, tools))) {
            return;
        }
        HistoryCompactor.shortenReadMessages(history, budget.maxToolResultChars(), taskMessage);
        if (!tokenTracker.exceedsThreshold(
                HistoryCompactor.promptChars(history, systemPrompt, currentMessage, tools))) {
            return;
        }
        int otherPromptChars = HistoryCompactor.promptChars(List.of(), systemPrompt, currentMessage, tools);
        int freed = compactor.compactToWindow(history, currentMessage, taskMessage, otherPromptChars, tokenTracker);
        log.info("[{}] round {}: prompt too large for the context window, compaction removed {} history chars",
                agentLabel, round, freed);
    }

    /**
     * Calls the AI, retrying once after aggressively compacting the in-memory history (keeping only
     * the last 2 compaction units) when the provider rejects the request because the prompt
     * exceeds its context window. Any other error, or a second prompt-too-long rejection, is
     * re-thrown.
     */
    private ChatTurn callAiWithRetry(List<AiMessage> history, String currentMessage, AiMessage taskMessage,
                                     List<ToolDescriptor> tools) {
        for (int attempt = 1; attempt <= MAX_AI_ATTEMPTS; attempt++) {
            try {
                if (attempt > 1) {
                    // A retry repeats the round's AI call; the audit log keeps its round number.
                    AiAuditContext.markRetry();
                }
                if (!tools.isEmpty()) {
                    return aiClient.chat(history, currentMessage, tools, systemPrompt, budget.maxTokensPerCall());
                }
                // In legacy mode the reply is the runTools JSON envelope.
                return JsonReplyScope.expectJson(() -> aiClient.chat(history, currentMessage,
                        tools, systemPrompt, budget.maxTokensPerCall()));
            } catch (HttpClientErrorException e) {
                if (!aiClient.isPromptTooLongError(e) || attempt == MAX_AI_ATTEMPTS) {
                    throw e;
                }
                log.warn("[{}] AI call failed with prompt-too-long error on attempt {}/{}. "
                                + "Aggressively compacting history and retrying. Error: {}",
                        agentLabel, attempt, MAX_AI_ATTEMPTS, e.getMessage());
                HistoryCompactor.shortenReadMessages(history, budget.maxToolResultChars(), taskMessage);
                compactor.compactAggressively(history);
                HistoryCompactor.restoreTask(history, currentMessage, taskMessage);
            }
        }
        // Unreachable, but keeps the compiler happy
        throw new IllegalStateException("callAiWithRetry: exceeded max retries");
    }
}
