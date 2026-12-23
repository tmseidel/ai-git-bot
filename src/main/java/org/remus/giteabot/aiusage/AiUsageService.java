package org.remus.giteabot.aiusage;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.ai.AiAuditContext;
import org.remus.giteabot.ai.AuditRun;
import org.remus.giteabot.ai.model.AuditTrigger;
import org.remus.giteabot.ai.model.StopReason;
import org.remus.giteabot.ai.model.TokenPrices;
import org.remus.giteabot.aiusage.entity.AiInteraction;
import org.remus.giteabot.aiusage.entity.AiToolCall;
import org.remus.giteabot.config.AiUsageProperties;
import org.remus.giteabot.util.TextSupport;
import org.remus.giteabot.workflowrun.WorkflowRunCancellationService;
import org.remus.giteabot.workflowrun.WorkflowRunRepository;
import org.remus.giteabot.workflowrun.entity.WorkflowRun;
import org.remus.giteabot.workflowrun.model.RunStatus;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.math.BigDecimal;
import java.time.Instant;

/**
 * Records the audit log of AI provider interactions; the Workflow runs page reads it through
 * {@link org.remus.giteabot.workflowrun.WorkflowRunQueryService}.
 *
 * <p>Recording: every request to the provider becomes an {@link AiInteraction} of the
 * open {@link AuditRun} on the calling thread (see {@link AiAuditContext}). The run's
 * {@link WorkflowRun} row is created when the run is opened ({@link #openRun}), so runs that never
 * call the AI are listed as well. Only facts are stored; totals
 * are computed from the rows when they are read. Persistence problems are logged but never
 * propagated, so auditing can never break the actual AI workflow.</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiUsageService implements AuditRun.Sink {

    /** Error message of runs and interactions that were still running when the application stopped. */
    static final String INTERRUPTED_MESSAGE = "Interrupted by restart";

    private static final int MAX_ERROR_MESSAGE_LENGTH = 2000;
    private static final int MAX_STACK_TRACE_LENGTH = 100_000;

    /**
     * Tool arguments are always stored (unlike the raw payloads, they carry no conversation
     * context), but a single call can carry a whole file, so they are capped.
     */
    private static final int MAX_TOOL_ARGUMENTS_LENGTH = 65_535;

    private final AiInteractionRepository interactionRepository;
    private final AiToolCallRepository toolCallRepository;
    private final WorkflowRunRepository runRepository;
    private final WorkflowRunCancellationService cancellationService;
    private final AiUsageProperties usageProperties;

    // ------------------------------------------------------------------ recording

    /**
     * Opens a workflow run on this thread ({@link AiAuditContext#openRun}) and stores it as
     * {@link RunStatus#RUNNING} right away, whether or not it will call the AI, so skipped runs and
     * runs that fail before their first AI call are listed too. A run whose row could not be stored
     * is not recorded at all.
     *
     * @param workflowType the workflow key (e.g. {@code agentic-review})
     * @param trigger      the bot and the pull request / issue it works on
     */
    public AuditRun openRun(String workflowType, AuditTrigger trigger) {
        return AiAuditContext.openRun(workflowType, trigger, this);
    }

    /**
     * A request to the provider is about to be sent: starts the next attempt of the open run and
     * stores it as running. Every AI call is made inside a workflow run, so a call while no stored
     * run is open is not recorded.
     */
    public void attemptStarted(String aiIntegrationName) {
        attemptStarted(aiIntegrationName, null);
    }

    /**
     * As {@link #attemptStarted(String)}, with the integration's token prices in effect now: the
     * attempt's cost is computed with them when it ends and stored with its tokens.
     */
    public void attemptStarted(String aiIntegrationName, TokenPrices prices) {
        AuditRun run = AiAuditContext.currentRun();
        if (run == null) {
            return;
        }
        run.beginAttempt();
        run.setAttemptPrices(prices);
        if (!run.isPersisted()) {
            return;
        }
        try {
            AiInteraction interaction = new AiInteraction();
            interaction.setWorkflowRun(runRepository.getReferenceById(run.getRunId()));
            interaction.setRoundNumber(run.getRound());
            interaction.setAttempt(run.getAttempt());
            interaction.setAiIntegrationName(aiIntegrationName);
            interaction.setStatus(RunStatus.RUNNING);
            interaction.setStartedAt(run.getAttemptStartedAt());
            run.setInteractionId(interactionRepository.save(interaction).getId());
        } catch (Exception e) {
            log.warn("Failed to persist the start of an AI interaction: {}", e.getMessage());
        }
    }

    /**
     * The provider client parsed the token usage of the current attempt; it is stored when the
     * attempt ends. Every client the factory builds reports usage inside an attempt
     * ({@link org.remus.giteabot.ai.RetryAiClient}), so usage reported outside one is
     * ignored.
     *
     * <p>{@code inputTokens} is the total processed input (for cache-capable providers: uncached +
     * cache write + cache read); the two cache fields carry the breakdown.</p>
     */
    public void usageReported(long inputTokens, long outputTokens,
                              long cacheCreationInputTokens, long cacheReadInputTokens,
                              String rawRequest, String rawResponse) {
        AuditRun run = AiAuditContext.currentRun();
        if (run == null || !run.isAttemptOpen()) {
            return;
        }
        run.setPendingUsage(new AuditRun.PendingUsage(inputTokens, outputTokens,
                cacheCreationInputTokens, cacheReadInputTokens,
                truncateRawPayload(rawRequest), truncateRawPayload(rawResponse)));
    }

    /** The current attempt returned normally. */
    public void attemptSucceeded(StopReason stopReason) {
        attemptFinished(RunStatus.SUCCEEDED, stopReason, null);
    }

    /** The current attempt threw {@code error}. */
    public void attemptFailed(Throwable error) {
        attemptFinished(RunStatus.ERROR, null, error);
    }

    private void attemptFinished(RunStatus status, StopReason stopReason, Throwable error) {
        AuditRun run = AiAuditContext.currentRun();
        if (run == null || !run.isAttemptOpen()) {
            return;
        }
        run.endAttempt();
        long durationMs = run.attemptModelTimeMs();
        AuditRun.PendingUsage usage = run.getPendingUsage() != null ? run.getPendingUsage()
                : new AuditRun.PendingUsage(0, 0, 0, 0, null, null);
        try {
            if (run.getInteractionId() != null) {
                TokenPrices prices = run.getAttemptPrices();
                BigDecimal cost = prices == null ? null : prices.cost(usage.inputTokens(), usage.outputTokens(),
                        usage.cacheCreationInputTokens(), usage.cacheReadInputTokens());
                interactionRepository.finish(run.getInteractionId(), status, durationMs,
                        stopReason != null ? stopReason.name() : null,
                        usage.inputTokens(), usage.outputTokens(),
                        usage.cacheCreationInputTokens(), usage.cacheReadInputTokens(),
                        error != null ? TextSupport.truncate(errorMessageOf(error), MAX_ERROR_MESSAGE_LENGTH) : null,
                        error != null ? TextSupport.truncate(stackTraceOf(error), MAX_STACK_TRACE_LENGTH) : null,
                        usage.rawRequest(), usage.rawResponse(), cost);
            }
        } catch (Exception e) {
            log.warn("Failed to persist the end of an AI interaction: {}", e.getMessage());
        }
    }

    /**
     * The open run has to wait for a free slot of its AI integration (parallel worker limit): it is
     * {@link RunStatus#QUEUED} from now on, so the wait is visible on the Workflow runs page.
     */
    public void runQueued() {
        AuditRun run = AiAuditContext.currentRun();
        if (run == null || !run.isPersisted()) {
            return;
        }
        try {
            runRepository.queue(run.getRunId(), Instant.now());
        } catch (Exception e) {
            log.warn("Failed to persist a queued workflow run: {}", e.getMessage());
        }
    }

    /** The open run got its AI integration's slot after waiting: a queued run is running from now on. */
    public void runAdmitted() {
        AuditRun run = AiAuditContext.currentRun();
        if (run == null || !run.isPersisted()) {
            return;
        }
        try {
            runRepository.admit(run.getRunId(), Instant.now());
        } catch (Exception e) {
            log.warn("Failed to persist the start of queued workflow run {}: {}", run.getRunId(), e.getMessage());
        }
    }

    /** Stores the row of a run that starts now. */
    @Override
    public Long runStarted(AuditRun run) {
        try {
            return runRepository.save(newRunningRun(run)).getId();
        } catch (Exception e) {
            log.warn("Failed to persist the start of a workflow run: {}", e.getMessage());
            return null;
        }
    }

    private static WorkflowRun newRunningRun(AuditRun run) {
        AuditTrigger trigger = run.getTrigger();
        WorkflowRun entity = new WorkflowRun();
        entity.setWorkflowType(run.getWorkflowType());
        entity.setBotId(trigger.botId());
        entity.setBotName(trigger.botName());
        entity.setAiIntegrationName(trigger.aiIntegrationName());
        entity.setGitIntegrationName(trigger.gitIntegrationName());
        entity.setRepoOwner(trigger.repoOwner());
        entity.setRepoName(trigger.repoName());
        entity.setTriggerKind(trigger.triggerKind());
        entity.setTriggerNumber(trigger.triggerNumber());
        entity.setState(RunStatus.RUNNING);
        entity.setStartedAt(Instant.now());
        return entity;
    }

    /**
     * Persists the end of a run. The workflow reports its own failure ({@link AuditRun#fail}); a run
     * an operator cancelled ends as {@link RunStatus#CANCELLED} without an error, whatever the
     * workflow reported. A run that already ended (cancelled while queued) keeps its state.
     */
    @Override
    public void runFinished(AuditRun run) {
        String failure = run.isCancelled() ? null : run.getFailureMessage();
        RunStatus state = run.isCancelled() ? RunStatus.CANCELLED
                : failure != null ? RunStatus.ERROR : RunStatus.SUCCEEDED;
        try {
            runRepository.finish(run.getRunId(), state,
                    Instant.now(), TextSupport.truncate(failure, MAX_ERROR_MESSAGE_LENGTH), run.isRoundLimitReached());
        } catch (Exception e) {
            log.warn("Failed to persist the end of workflow run {}: {}", run.getRunId(), e.getMessage());
        } finally {
            cancellationService.runEnded(run.getRunId());
        }
    }

    /** Whether an operator asked to cancel the run ({@link WorkflowRunCancellationService}). */
    @Override
    public boolean cancelRequested(AuditRun run) {
        return cancellationService.isRequested(run.getRunId());
    }

    @Override
    public void toolCallFinished(AuditRun run, AuditRun.ToolCallRecord record) {
        Long interactionId = run.getInteractionId();
        if (interactionId == null) {
            return;
        }
        try {
            AiToolCall call = new AiToolCall();
            call.setInteraction(interactionRepository.getReferenceById(interactionId));
            call.setSequence(run.nextToolSequence());
            call.setSource(TextSupport.truncate(record.source(), 255));
            call.setToolName(TextSupport.truncate(record.toolName() != null ? record.toolName() : "unknown", 255));
            call.setDurationMs(record.durationMs());
            call.setSuccess(record.success());
            call.setErrorMessage(record.success() ? null
                    : TextSupport.truncate(record.errorMessage(), MAX_ERROR_MESSAGE_LENGTH));
            call.setArguments(TextSupport.truncate(record.arguments(), MAX_TOOL_ARGUMENTS_LENGTH));
            toolCallRepository.save(call);
        } catch (Exception e) {
            log.warn("Failed to persist tool call '{}': {}", record.toolName(), e.getMessage());
        }
    }

    /**
     * Runs and interactions still marked queued or running belong to a previous process that stopped
     * before finishing them; they will never finish.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void failInterruptedRuns() {
        try {
            int interactions = interactionRepository.failAllRunning(INTERRUPTED_MESSAGE);
            int runs = runRepository.failAllIn(RunStatus.ACTIVE, Instant.now(), INTERRUPTED_MESSAGE);
            if (runs > 0 || interactions > 0) {
                log.info("Marked {} workflow run(s) and {} AI interaction(s) interrupted by the restart as failed",
                        runs, interactions);
            }
        } catch (Exception e) {
            log.warn("Failed to mark interrupted workflow runs as failed: {}", e.getMessage());
        }
    }

    // ------------------------------------------------------------------ housekeeping and totals

    /** Removes every finished run with its interactions and tool calls. Queued and running runs are kept. */
    @Transactional
    public void clearUsage() {
        toolCallRepository.deleteAllOfRunsIn(RunStatus.FINISHED);
        interactionRepository.deleteAllOfRunsIn(RunStatus.FINISHED);
        runRepository.deleteAllIn(RunStatus.FINISHED);
    }

    /**
     * Number of failed AI calls started after the given instant (dashboard badge): the last
     * attempt of each round that failed. A failed attempt that a retry recovered from does not
     * count, and neither does a failed call the workflow went on from.
     */
    @Transactional(readOnly = true)
    public long countErrorsSince(Instant after) {
        return interactionRepository.countFailedCallsStartedAfter(after);
    }

    /** Total input tokens consumed across all recorded AI interactions. */
    @Transactional(readOnly = true)
    public long totalInputTokens() {
        return interactionRepository.sumInputTokens();
    }

    /** Total output tokens consumed across all recorded AI interactions. */
    @Transactional(readOnly = true)
    public long totalOutputTokens() {
        return interactionRepository.sumOutputTokens();
    }

    private boolean rawPayloadsEnabled() {
        return usageProperties != null && usageProperties.isRawPayloadsEnabled();
    }

    private static String errorMessageOf(Throwable error) {
        return error.getMessage() != null ? error.getMessage() : error.getClass().getName();
    }

    private static String stackTraceOf(Throwable error) {
        StringWriter writer = new StringWriter();
        error.printStackTrace(new PrintWriter(writer));
        return writer.toString();
    }

    private String truncateRawPayload(String value) {
        if (value == null || !rawPayloadsEnabled()) {
            return null;
        }
        return TextSupport.truncate(value, usageProperties.getEffectiveMaxRawPayloadLength());
    }
}
