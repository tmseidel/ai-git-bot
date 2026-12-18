package org.remus.giteabot.agent.issueimpl;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.agent.loop.AgentRunContext;
import org.remus.giteabot.agent.loop.AgentStrategy;
import org.remus.giteabot.agent.loop.LoopOutcome;
import org.remus.giteabot.agent.loop.StepDecision;
import org.remus.giteabot.agent.loop.ToolingMode;
import org.remus.giteabot.agent.model.ImplementationPlan;
import org.remus.giteabot.agent.session.AgentSessionService;
import org.remus.giteabot.agent.shared.BranchSwitcher;
import org.remus.giteabot.agent.shared.McpTools;
import org.remus.giteabot.agent.tools.AgentToolRouter;
import org.remus.giteabot.agent.tools.ToolArguments;
import org.remus.giteabot.agent.tools.model.ToolCallContext;
import org.remus.giteabot.agent.tools.ToolCatalog;
import org.remus.giteabot.agent.tools.model.ToolRole;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.agent.tools.model.ToolResult;
import org.remus.giteabot.ai.model.ChatTurn;
import org.remus.giteabot.ai.model.StopReason;
import org.remus.giteabot.ai.model.ToolCall;
import org.remus.giteabot.ai.model.ToolDescriptor;
import org.remus.giteabot.config.AgentConfigProperties;
import org.remus.giteabot.config.BotLanguages;
import org.remus.giteabot.mcp.McpOrchestrationService;
import org.remus.giteabot.mcp.McpToolCatalog;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;

/**
 * {@link AgentStrategy} for the coding agent. Encapsulates the previously
 * inline {@code runToolImplementationLoop} logic, including:
 * <ul>
 *     <li>Separate sub-budgets for context-fetch rounds vs. tool-execution rounds
 *         (replaces the legacy {@code attempt--} hack).</li>
 *     <li>Validation-policy handling
 *         (including {@code IGNORE_MCP_AFTER_VALIDATION_SUCCESS}).</li>
 *     <li>Workspace-change detection with retry feedback.</li>
 *     <li>Branch-switcher integration during context fetches.</li>
 * </ul>
 *
 * <p>Strategies hold per-run mutable state (counters, current branch) and
 * therefore must be instantiated fresh for every loop run.</p>
 */
@Slf4j
public final class CodingAgentStrategy implements AgentStrategy {


    private final String systemPrompt;
    private final AgentPromptBuilder promptBuilder;
    private final AiResponseParser responseParser;
    private final IssueNotificationService notificationService;
    /** This run's status comment, which every work item is appended to. */
    private final AgentStatusComment statusComment;
    private final AgentSessionService sessionService;
    private final BranchSwitcher branchSwitcher;
    private final AgentToolRouter toolRouter;
    private final ToolCatalog catalog;
    private final AgentConfigProperties agentConfig;
    private final McpOrchestrationService mcpOrchestrationService;
    private final McpToolCatalog mcpToolCatalog;
    private final Set<String> allowedBuiltinTools;
    private final ContextFetcher fetchContext;
    /** The bot's response language (#689) for the fallback plan summary; {@code null} is English. */
    private final String language;

    private final int maxToolRounds;
    private final int maxRetries;
    private final int maxContextRounds;
    private int fileRequestRounds = 0;
    private int toolRounds = 0;
    private int attempt = 1;

    /**
     * Prose-only rounds already spent asking the model to either call tools or
     * answer. Bounded at 1 by construction: one nudge is enough to tell intent
     * apart from pre-work narration, and a second one would only duplicate the
     * prompt cost.
     */
    private int answerNudges = 0;

    /**
     * Complete plain-language turn recorded before the nudge, used as the fallback
     * answer when the turn <em>after</em> the nudge is unusable. See
     * {@link #nativeTextOnlyStep(AgentRunContext, ChatTurn)}.
     */
    private String answerBeforeNudge;

    /**
     * {@code true} once a round actually ran a tool that changes the workspace, i.e.
     * the agent tried to implement something. Deliberately not derived from
     * {@link #attempt}: that counter is also incremented by no-diff tool rounds and
     * validation retries, so it does not mean "an implementation was tried".
     *
     * <p>Validation runs do <em>not</em> set this: "run the tests and tell me whether
     * they pass" is a read-only request, and counting its {@code mvn}/test call would
     * close the answer exit for it. A file write that leaves no diff still counts, so
     * an attempt that produced nothing can never be reported as "no change needed".</p>
     */
    private boolean implementationAttempted = false;

    /** Functional hook so the strategy stays decoupled from the surrounding service's helpers. */
    @FunctionalInterface
    public interface ContextFetcher {
        String fetch(String owner, String repo, String branch,
                     List<String> files, List<ImplementationPlan.ToolRequest> tools,
                     Workspace workspace);
    }


    public CodingAgentStrategy(String systemPrompt,
                               AgentPromptBuilder promptBuilder,
                               AiResponseParser responseParser,
                               IssueNotificationService notificationService,
                               AgentStatusComment statusComment,
                               AgentSessionService sessionService,
                               BranchSwitcher branchSwitcher,
                               AgentToolRouter toolRouter,
                               ToolCatalog catalog,
                               AgentConfigProperties agentConfig,
                               McpOrchestrationService mcpOrchestrationService,
                               McpToolCatalog mcpToolCatalog,
                               Set<String> allowedBuiltinTools,
                               ContextFetcher contextFetcher,
                               String language) {
        this.systemPrompt = systemPrompt;
        this.promptBuilder = promptBuilder;
        this.responseParser = responseParser;
        this.notificationService = notificationService;
        this.statusComment = statusComment;
        this.sessionService = sessionService;
        this.branchSwitcher = branchSwitcher;
        this.toolRouter = toolRouter;
        this.catalog = catalog;
        this.agentConfig = agentConfig;
        this.mcpOrchestrationService = mcpOrchestrationService;
        this.mcpToolCatalog = mcpToolCatalog;
        this.allowedBuiltinTools = allowedBuiltinTools;
        this.fetchContext = contextFetcher;
        this.language = language;
        this.maxRetries =  agentConfig.getBudget().getMaxValidationRetries();
        this.maxToolRounds = agentConfig.getValidation().getMaxToolExecutions();
        this.maxContextRounds = agentConfig.getBudget().getMaxContextRounds();
    }

    @Override
    public String systemPrompt() {
        return systemPrompt;
    }

    // ---------------------------------------------------------------------
    // Step 6 follow-up: native function-calling opt-in.
    // ---------------------------------------------------------------------

    /** Coding agent advertises NATIVE; the loop falls back to LEGACY when the
     *  client doesn't support native tools (i.e. operator toggled
     *  {@code use_legacy_tool_calling=true}) or the descriptor list is empty. */
    @Override
    public ToolingMode preferredToolMode() {
        return ToolingMode.NATIVE;
    }

    /** Full coding toolbox (file mutations + repository exploration + validation
     *  + MCP), reused as JSON-schema descriptors for the provider's function
     *  calling API. */
    @Override
    public List<ToolDescriptor> toolDescriptors() {
        return catalog.nativeDescriptors(ToolRole.CODING, mcpToolCatalog, allowedBuiltinTools);
    }

    /**
     * Native-mode step: translate the model's {@code tool_calls} into the
     * existing {@link ImplementationPlan.ToolRequest} pipeline, reuse the
     * legacy execution / validation / retry logic, and report results back
     * as {@code tool}-role messages.
     */
    @Override
    public StepDecision step(AgentRunContext ctx, ChatTurn turn, int round) {
        if (!turn.hasToolCalls()) {
            // A turn with no tool_calls is either a JSON envelope (some models
            // still emit one) or a plain-language message. If it parses as a plan,
            // reuse the legacy decision logic for both modes.
            ImplementationPlan parsed = responseParser.parseAiResponse(turn.assistantText());
            if (parsed != null) {
                return step(ctx, turn.assistantText(), round);
            }
            // Non-JSON text. In NATIVE mode this is how the model signals it is
            // done narrating or answering — do NOT feed it to the JSON parser
            // (which would hard-fail the whole run and never open a PR). The
            // completion policy lives in nativeTextOnlyStep(). In LEGACY
            // mode the model is contractually expected to return JSON, so an
            // unparseable response is a genuine failure and keeps the legacy
            // hard-fail behaviour.
            if (ctx.toolingMode() == ToolingMode.NATIVE) {
                return nativeTextOnlyStep(ctx, turn);
            }
            return step(ctx, turn.assistantText(), round);
        }
        if (attempt > maxRetries) {
            log.warn("Tool implementation loop exhausted {} attempts without full success", maxRetries);
            // The calls this round announced were never run, but the round is still the
            // last one in the session: answering them keeps the turn replayable.
            return new StepDecision.Finish(LoopOutcome.fail(ctx.baseBranch()),
                    notExecuted(turn, "the implementation attempt budget for this run is exhausted"));
        }
        log.info("Tool implementation loop for issue #{}, attempt {}/{} (native, {} calls)",
                ctx.issueNumber(), attempt, maxRetries, turn.toolCalls().size());

        // 1) Resolve branch-switcher requests up-front (same precedence as legacy).
        List<ImplementationPlan.ToolRequest> requests = new ArrayList<>();
        for (ToolCall call : turn.toolCalls()) {
            requests.add(toRequest(call));
        }

        // Rounds that change files or run validation become a work item of the status
        // comment, so users see what the agent is about to do — providers often return only
        // tool_calls with empty assistantText in native mode. Rounds that only read the
        // repository (cat/rg/tree/...) are not listed: every lookup would flood the list.
        // Tool args are truncated by the notification service to keep large/sensitive
        // write-file payloads out of the comment.
        if (requests.stream().anyMatch(this::isMutationOrValidation)) {
            statusComment.add(notificationService.describeNativeToolPlan(turn.assistantText(), requests));
        }

        BranchSwitcher.Result branchSwitchResult = branchSwitcher.apply(
                ctx.workspace(), ctx.baseBranch(), requests, ctx.issueNumber());
        ctx.setBaseBranch(branchSwitchResult.selectedBranch());
        List<ImplementationPlan.ToolRequest> remaining = branchSwitchResult.remainingToolRequests();

        // 2) Distinguish read-only repository lookups (cat/rg/find/...) from rounds that
        //    change the workspace or run validation.
        boolean hasWork = remaining.stream().anyMatch(this::isMutationOrValidation);
        if (remaining.stream().anyMatch(this::isMutation)) {
            implementationAttempted = true;
        }
        if (!hasWork && fileRequestRounds < maxContextRounds && !remaining.isEmpty()) {
            fileRequestRounds++;
            log.info("AI requested native context tools (round {}/{}, {} call(s))",
                    fileRequestRounds, maxContextRounds, remaining.size());
            List<StepDecision.ToolCallResult> results = executeAndPackage(ctx, remaining, turn.toolCalls());
            return new StepDecision.ContinueWithToolResults(results, null);
        }

        // 3) Tool-execution round: respect the retry cap.
        if (toolRounds >= maxToolRounds) {
            log.warn("Reached max tool rounds ({}) — returning current result", maxToolRounds);
            return new StepDecision.Finish(LoopOutcome.fail(ctx.baseBranch()),
                    notExecuted(turn, "the tool-round budget for this run is exhausted"));
        }
        toolRounds++;

        List<ToolResult> rawResults = executeAllTools(ctx.workspace(), remaining);
        boolean hasValidationTools = hasValidationTools(remaining);
        boolean validationPassed = !hasValidationTools || allValidationToolsPassed(remaining, rawResults);

        // 4) Report the validation results in the status comment (mirror legacy behaviour).
        recordValidationRound(remaining, rawResults);

        // 5) Always report tool results back to the model via tool-role messages so
        //    Anthropic/OpenAI/Google can correlate call ids; the assistant turn after
        //    a tool round is implicit (no user message).
        List<StepDecision.ToolCallResult> packaged = packageResults(remaining, rawResults, turn.toolCalls());

        // 6) Decide whether to finish, retry, or simply hand back the results for another round.
        if (hasBlockingNonValidationToolFailures(remaining, rawResults, validationPassed)) {
            log.info("Non-validation tools failed on attempt {}; asking AI to correct (native)", attempt);
            attempt++;
            return new StepDecision.ContinueWithToolResults(packaged, null);
        }
        if (!agentConfig.getValidation().isEnabled() || !hasValidationTools || validationPassed) {
            if (hasValidationTools && validationPassed) {
                log.info("All validation tools passed on attempt {} (native)", attempt);
            }
            if (ctx.workspace().hasUncommittedChanges()) {
                // Validation is mandatory: if validation is enabled but the model
                // never called a build/test tool, do NOT finish silently. Hand the
                // tool results back together with an explicit instruction to run
                // the project's build (mvn / gradle / npm / ...). This counts as
                // an attempt so we don't loop forever.
                if (agentConfig.getValidation().isEnabled() && !hasValidationTools) {
                    log.info("Workspace changed but no validation tool was called on attempt {}; "
                                    + "asking AI to run the project build (native)", attempt);
                    attempt++;
                    return new StepDecision.ContinueWithToolResults(packaged,
                            promptBuilder.buildMissingValidationFeedback());
                }
                ImplementationPlan plan = ImplementationPlan.builder()
                        .summary(turn.assistantText() == null || turn.assistantText().isBlank()
                                ? BotLanguages.text(language, "notice.codingAgent.workspaceChangedSummary")
                                : turn.assistantText())
                        .toolRequests(remaining)
                        .build();
                sessionService.recordPlan(ctx.session(), plan.getSummary(), turn.assistantText());
                // The round already ran its tools; hand the results to the loop so the
                // session keeps the pair instead of the announcement alone.
                return new StepDecision.Finish(LoopOutcome.success(ctx.baseBranch(), plan), packaged);
            }
            log.info("Native tool round produced no Git-detectable workspace changes; continuing");
            attempt++;
            return new StepDecision.ContinueWithToolResults(packaged, null);
        }
        attempt++;
        return new StepDecision.ContinueWithToolResults(packaged, null);
    }

    /**
     * Native-mode turn without tool calls and without a JSON envelope. Such a
     * turn is either an answer to a task that needs no repository change or
     * pre-work narration, and the two are only told apart by giving the model
     * one explicit chance to choose.
     *
     * <p>Policy (see {@code doc/development-archive/answer-only-completion-architecture.md}):</p>
     * <ol>
     *     <li>workspace changed — the run is done; finish on the unchanged PR path;</li>
     *     <li>clean workspace, no nudge spent — nudge once, naming both exits
     *         (call tools, or answer without tools) and demanding a full restatement;
     *         the turn itself is only remembered as the fallback for step 3;</li>
     *     <li>clean workspace, no implementation attempted yet — finish with the
     *         <em>post-nudge</em> turn, or with the complete turn recorded before the
     *         nudge when the post-nudge turn is empty or truncated; the caller posts
     *         that text as an issue comment and opens no pull request;</li>
     *     <li>otherwise — fail. This is also the branch's budget guard: it can
     *         return {@code Continue} at most once, so a model that neither works
     *         nor answers can no longer run the loop to its round cap.</li>
     * </ol>
     *
     * <p>Prose turns never touch {@link #attempt}: a chatty model must not be able
     * to exhaust the validation budget of a later, genuine tool round.</p>
     */
    private StepDecision nativeTextOnlyStep(AgentRunContext ctx, ChatTurn turn) {
        if (ctx.workspace().hasUncommittedChanges()) {
            ImplementationPlan plan = ImplementationPlan.builder()
                    .summary(turn.assistantText() == null || turn.assistantText().isBlank()
                            ? BotLanguages.text(language, "notice.codingAgent.workspaceChangedSummary")
                            : turn.assistantText())
                    .build();
            sessionService.recordPlan(ctx.session(), plan.getSummary(), turn.assistantText());
            return new StepDecision.Finish(LoopOutcome.success(ctx.baseBranch(), plan));
        }

        if (answerNudges == 0) {
            answerNudges++;
            answerBeforeNudge = completeText(turn);
            log.info("Native turn for issue #{} carried no tool calls and no workspace change; "
                    + "asking for tools or a final answer", ctx.issueNumber());
            return new StepDecision.Continue(promptBuilder.buildNativeNoToolCallFeedback());
        }
        // The nudge offers the answer exit, so its reply is the answer. When that
        // reply is unusable the earlier complete turn is published instead of
        // failing a run that already produced an answer.
        String answer = completeText(turn);
        if (answer == null) {
            answer = answerBeforeNudge;
        }
        if (!implementationAttempted && answer != null) {
            log.info("Coding agent answered issue #{} without repository changes ({} chars, stopReason={})",
                    ctx.issueNumber(), answer.length(), turn.stopReason());
            return new StepDecision.Finish(LoopOutcome.answered(ctx.baseBranch(), answer));
        }
        log.warn("Native turn for issue #{} stayed without tool calls and without a usable answer "
                        + "(nudges={}, implementationAttempted={}, stopReason={}); failing the run",
                ctx.issueNumber(), answerNudges, implementationAttempted, turn.stopReason());
        return new StepDecision.Finish(LoopOutcome.fail(ctx.baseBranch()));
    }

    /**
     * The stripped text of a plain-language turn that is a complete answer, or
     * {@code null} when the turn is empty or truncated ({@link StopReason#MAX_TOKENS}).
     * A half sentence or a blank reply is never published as the issue's answer.
     */
    private static String completeText(ChatTurn turn) {
        String text = turn.assistantText();
        if (turn.stopReason() != StopReason.END_TURN || text == null || text.isBlank()) {
            return null;
        }
        return text.strip();
    }

    /**
     * Convert a single native {@link ToolCall} into a positional-args
     * {@link ImplementationPlan.ToolRequest} compatible with the existing
     * {@link AgentToolRouter}. The JSON-to-positional mapping itself lives in
     * {@link ToolArguments} because the code-execution bridge needs the identical one.
     */
    private ImplementationPlan.ToolRequest toRequest(ToolCall call) {
        return ImplementationPlan.ToolRequest.builder()
                .id(call.id() == null || call.id().isBlank()
                        ? UUID.randomUUID().toString()
                        : call.id())
                .tool(call.name())
                .args(ToolArguments.toPositional(call.name(), call.args(),
                        catalog.schemaOf(call.name()).orElse(null)))
                .build();
    }

    /**
     * Decide whether a tool request is work rather than a read-only repository lookup:
     * it changes the workspace or validates a change. Keeps validation-only rounds on
     * the tool-execution path instead of the context-fetch path.
     */
    private boolean isMutationOrValidation(ImplementationPlan.ToolRequest req) {
        return catalog.mutatesWorkspace(req.getTool()) || catalog.isValidation(req.getTool());
    }

    /**
     * Decide whether a tool request changes the workspace.
     *
     * <p>Validation runs are deliberately excluded: "run the tests and tell me whether
     * they pass" is a read-only request, so a {@code mvn}/test call must not close the
     * answer exit. A file write that leaves no diff still counts as an attempt. Uploads are
     * excluded for the same reason: they read the workspace, they do not change it.</p>
     */
    private boolean isMutation(ImplementationPlan.ToolRequest req) {
        return catalog.mutatesWorkspace(req.getTool());
    }

    /**
     * Hands the round's validation results (the non-silent built-in tools) to the status comment,
     * which lists a passing round and keeps a failing one for the end of the run.
     */
    private void recordValidationRound(List<ImplementationPlan.ToolRequest> requests, List<ToolResult> results) {
        List<ImplementationPlan.ToolRequest> shownRequests = new ArrayList<>();
        List<ToolResult> shownResults = new ArrayList<>();
        for (int i = 0; i < requests.size(); i++) {
            ImplementationPlan.ToolRequest req = requests.get(i);
            if (!catalog.isSilent(req.getTool()) && !isMcpTool(req.getTool())) {
                shownRequests.add(req);
                shownResults.add(results.get(i));
            }
        }
        statusComment.recordValidationRound(shownRequests, shownResults);
    }

    /**
     * Answers every call the round announced with a synthetic "not executed" result.
     *
     * <p>A give-up branch ends the loop on a tool-call turn without running the calls.
     * Left unanswered, the assistant turn loses its payload when the session is
     * replayed (providers reject a {@code tool_calls} block without a matching
     * {@code tool_result}), so the follow-up run reads the turn as an announcement
     * with no outcome and repeats the call. The writer's wrap-up round already
     * answers refused calls this way.</p>
     */
    private static List<StepDecision.ToolCallResult> notExecuted(ChatTurn turn, String reason) {
        List<StepDecision.ToolCallResult> results = new ArrayList<>(turn.toolCalls().size());
        for (ToolCall call : turn.toolCalls()) {
            results.add(new StepDecision.ToolCallResult(call.id(), "not executed — " + reason));
        }
        return results;
    }

    /** Execute {@code requests} and turn the results into
     *  {@link StepDecision.ToolCallResult} entries keyed by the original
     *  {@link ToolCall#id()} so providers can correlate. */
    private List<StepDecision.ToolCallResult> executeAndPackage(AgentRunContext ctx,
                                                                List<ImplementationPlan.ToolRequest> requests,
                                                                List<ToolCall> originalCalls) {
        List<ToolResult> raw = executeAllTools(ctx.workspace(), requests);
        return packageResults(requests, raw, originalCalls);
    }

    private List<StepDecision.ToolCallResult> packageResults(List<ImplementationPlan.ToolRequest> requests,
                                                             List<ToolResult> rawResults,
                                                             List<ToolCall> originalCalls) {
        List<StepDecision.ToolCallResult> out = new ArrayList<>(rawResults.size());
        // Map request id -> result text, then iterate originalCalls so every call id
        // gets a tool-result message (some providers reject unmatched ids).
        Map<String, String> byId = new HashMap<>();
        for (int i = 0; i < requests.size(); i++) {
            byId.put(requests.get(i).getId(), rawResults.get(i).formatForAi());
        }
        for (ToolCall call : originalCalls) {
            String text = byId.getOrDefault(call.id(),
                    "[branch-switcher handled inline — no separate result]");
            out.add(new StepDecision.ToolCallResult(call.id(), text));
        }
        return out;
    }

    @Override
    public StepDecision step(AgentRunContext ctx, String aiResponse, int round) {
        // Sub-budget exhausted? -> fail.
        if (attempt > maxRetries) {
            log.warn("Tool implementation loop exhausted {} attempts without full success", maxRetries);
            return new StepDecision.Finish(LoopOutcome.fail(ctx.baseBranch()));
        }
        log.info("Tool implementation loop for issue #{}, attempt {}/{}",
                ctx.issueNumber(), attempt, maxRetries);

        // Null (not listed) for rounds that neither change files nor run validation, as in native mode.
        statusComment.add(notificationService.describeAiThinking(aiResponse));

        ImplementationPlan plan = responseParser.parseAiResponse(aiResponse);
        if (plan == null) {
            log.warn("Failed to parse AI response on attempt {}", attempt);
            return new StepDecision.Finish(LoopOutcome.fail(ctx.baseBranch()));
        }
        // Step 7.1 — persist the latest parsed plan on the session so PR-body
        // and follow-up comment generation no longer need to re-parse the
        // entire conversation history.
        sessionService.recordPlan(ctx.session(), plan.getSummary(), aiResponse);

        // 1) Context-only request (no tool requests yet): fetch and continue without spending an attempt.
        if (plan.hasContextRequests() && !plan.hasToolRequest() && fileRequestRounds < maxContextRounds) {
            fileRequestRounds++;
            log.info("AI requesting additional context (round {}/{})", fileRequestRounds, maxContextRounds);
            BranchSwitcher.Result branchSwitchResult = branchSwitcher.apply(
                    ctx.workspace(), ctx.baseBranch(), plan.getRequestTools(), ctx.issueNumber());
            ctx.setBaseBranch(branchSwitchResult.selectedBranch());
            String fetched = fetchContext.fetch(ctx.owner(), ctx.repo(), ctx.baseBranch(),
                    plan.getRequestFiles(), branchSwitchResult.remainingToolRequests(), ctx.workspace());
            String ctxMsg = "Here is the requested repository context:\n" + fetched
                    + "\n\nNow implement the issue using `runTools`. "
                    + "Use write-file/patch-file for changes and include validation tools.";
            return new StepDecision.Continue(ctxMsg);
        }

        // 2) No tool requests at all -> ask AI to provide them. Counts as an attempt (legacy behaviour).
        if (!plan.hasToolRequest()) {
            log.info("AI provided no runTools on attempt {}", attempt);
            attempt++;
            return new StepDecision.Continue(promptBuilder.buildMissingToolFeedback());
        }

        // 3) Guard against runaway tool rounds.
        if (toolRounds >= maxToolRounds) {
            log.warn("Reached max tool rounds ({}) — returning current result", maxToolRounds);
            return new StepDecision.Finish(LoopOutcome.fail(ctx.baseBranch()));
        }
        toolRounds++;

        // 4) Execute the requested tools.
        List<ImplementationPlan.ToolRequest> requests = plan.getEffectiveToolRequests();
        if (requests.stream().anyMatch(this::isMutation)) {
            implementationAttempted = true;
        }
        List<ToolResult> results = executeAllTools(ctx.workspace(), requests);
        boolean hasValidationTools = hasValidationTools(requests);
        boolean validationPassed = !hasValidationTools || allValidationToolsPassed(requests, results);

        // 5) Report the validation results in the status comment.
        recordValidationRound(requests, results);

        // 6) Blocking non-validation failures -> retry with feedback.
        if (hasBlockingNonValidationToolFailures(requests, results, validationPassed)) {
            log.info("One or more non-validation tools failed on attempt {}; asking AI to correct", attempt);
            attempt++;
            return new StepDecision.Continue(promptBuilder.buildMultiToolFeedback(requests, results));
        }

        // 7) Validation disabled or no validation tools -> success-after-changes.
        if (!agentConfig.getValidation().isEnabled() || !hasValidationTools) {
            return finalizeOrRetry(ctx, plan, requests, results);
        }

        // 8) Validation passed -> success-after-changes.
        if (validationPassed) {
            log.info("All validation tools passed on attempt {}", attempt);
            return finalizeOrRetry(ctx, plan, requests, results);
        }

        // 9) Validation failed -> feedback, retry.
        attempt++;
        return new StepDecision.Continue(promptBuilder.buildMultiToolFeedback(requests, results));
    }

    @Override
    public LoopOutcome onBudgetExhausted(AgentRunContext ctx) {
        log.warn("AgentLoop budget exhausted for issue #{}", ctx.issueNumber());
        return LoopOutcome.fail(ctx.baseBranch());
    }

    private StepDecision finalizeOrRetry(AgentRunContext ctx,
                                         ImplementationPlan plan,
                                         List<ImplementationPlan.ToolRequest> requests,
                                         List<ToolResult> results) {
        if (ctx.workspace().hasUncommittedChanges()) {
            return new StepDecision.Finish(LoopOutcome.success(ctx.baseBranch(), plan));
        }
        log.info("Tool execution produced no Git-detectable workspace changes; asking AI to correct");
        attempt++;
        return new StepDecision.Continue(buildNoWorkspaceChangesFeedback(requests, results));
    }

    private String buildNoWorkspaceChangesFeedback(List<ImplementationPlan.ToolRequest> requests,
                                                   List<ToolResult> results) {
        return promptBuilder.buildMultiToolFeedback(requests, results)
                + "\n\nNo file changes are currently present in the git workspace. "
                + "Your previous file tools either failed, made no effective change, or only created empty directories. "
                + "Inspect the files with context tools if needed, then use write-file or patch-file so Git has actual changes to commit.";
    }

    private List<ToolResult> executeAllTools(Workspace workspace,
                                             List<ImplementationPlan.ToolRequest> requests) {
        List<ToolResult> results = new ArrayList<>();
        for (ImplementationPlan.ToolRequest req : requests) {
            results.add(toolRouter.execute(AgentToolRouter.Mode.CODING,
                    new ToolCallContext(null, null, null, workspace, req)));
        }
        return results;
    }

    private boolean hasValidationTools(List<ImplementationPlan.ToolRequest> requests) {
        return requests.stream().anyMatch(r -> catalog.isValidation(r.getTool()));
    }

    private boolean allValidationToolsPassed(List<ImplementationPlan.ToolRequest> requests,
                                             List<ToolResult> results) {
        return IntStream.range(0, requests.size())
                .filter(i -> catalog.isValidation(requests.get(i).getTool()))
                .allMatch(i -> results.get(i).success());
    }

    private boolean hasNonValidationToolFailures(List<ImplementationPlan.ToolRequest> requests,
                                                 List<ToolResult> results) {
        return IntStream.range(0, requests.size())
                .filter(i -> !catalog.isValidation(requests.get(i).getTool()))
                .anyMatch(i -> !results.get(i).success());
    }

    private boolean hasBlockingNonValidationToolFailures(List<ImplementationPlan.ToolRequest> requests,
                                                         List<ToolResult> results,
                                                         boolean validationPassed) {
        if (!hasNonValidationToolFailures(requests, results)) {
            return false;
        }
        AgentConfigProperties.ValidationConfig.NonValidationFailurePolicy policy =
                agentConfig.getValidation().getNonValidationFailurePolicy();
        if (policy == AgentConfigProperties.ValidationConfig.NonValidationFailurePolicy.IGNORE_MCP_AFTER_VALIDATION_SUCCESS
                && validationPassed
                && hasOnlyMcpNonValidationFailures(requests, results)) {
            log.info("Ignoring MCP non-validation tool failures because validation passed");
            return false;
        }
        return true;
    }

    private boolean hasOnlyMcpNonValidationFailures(List<ImplementationPlan.ToolRequest> requests,
                                                    List<ToolResult> results) {
        return IntStream.range(0, requests.size())
                .filter(i -> !catalog.isValidation(requests.get(i).getTool()))
                .filter(i -> !results.get(i).success())
                .allMatch(i -> isMcpTool(requests.get(i).getTool()));
    }

    private boolean isMcpTool(String toolName) {
        return McpTools.isMcpTool(mcpOrchestrationService, mcpToolCatalog, toolName);
    }
}







