package org.remus.giteabot.ai;

import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.ai.model.AuditTrigger;
import org.remus.giteabot.ai.model.TokenPrices;

import java.time.Instant;

/**
 * The thread-local state of one workflow run while it executes: which workflow and trigger it
 * belongs to, the current round and attempt, and the interaction the next tool calls attach to.
 *
 * <p>Opened with {@link AiAuditContext#openRun} and closed with try-with-resources; while open, it
 * receives the thread's AI interactions. Opening a run stores it right away through its
 * {@link Sink}, so a workflow that never calls the AI is recorded as well. Closing a stored run
 * reports its outcome to the sink.</p>
 *
 * <p>Round numbering: every logical AI call ({@link #beginCall}) starts a new round, unless the
 * caller announced it as a retry of the previous call ({@link #markRetry}). Every request sent to
 * the provider ({@link #beginAttempt}) is a new attempt within the current round, so provider
 * retries keep the round number as well.</p>
 */
@Slf4j
@Getter
public final class AuditRun implements AutoCloseable {

    /** Stores a run when it opens and persists what happens to it. Implementations never throw. */
    public interface Sink {

        /** A run opens: store it and return its id, or {@code null} when it could not be stored. */
        Long runStarted(AuditRun run);

        /** The run was closed; persist its end time, state and flags. */
        void runFinished(AuditRun run);

        /** A tool call of the current interaction finished. */
        void toolCallFinished(AuditRun run, ToolCallRecord record);

        /**
         * Whether the operator asked this run to cancel (polled by the running loop at its round
         * boundaries). The request comes from another thread, so it is read from where the run is
         * stored; a sink that stores nothing never cancels.
         */
        default boolean cancelRequested(AuditRun run) {
            return false;
        }
    }

    /** One finished tool call, as reported by {@link ToolCallAudit}. */
    public record ToolCallRecord(String source,
                                 String toolName,
                                 long durationMs,
                                 boolean success,
                                 String errorMessage,
                                 String arguments) {
    }

    /** Token usage and raw payloads reported by the provider client during the current attempt. */
    public record PendingUsage(long inputTokens,
                               long outputTokens,
                               long cacheCreationInputTokens,
                               long cacheReadInputTokens,
                               String rawRequest,
                               String rawResponse) {
    }

    private final String workflowType;
    private final AuditTrigger trigger;

    private Long runId;
    private Sink sink;

    private int round;
    private int attempt;
    private boolean retryPending;
    @Setter
    private Long interactionId;
    private int toolSequence;
    private Instant attemptStartedAt;
    private long attemptStartNanos;
    /** Time spent in HTTP exchanges with the provider during the current attempt ({@link ProviderExchangeTimer}). */
    private long attemptExchangeNanos;
    private boolean attemptOpen;
    @Setter
    private PendingUsage pendingUsage;
    @Setter
    private TokenPrices attemptPrices;

    private boolean roundLimitReached;
    private String failureMessage;
    /** Set once the operator's cancel request was seen; stays true for the rest of the run. */
    private boolean cancelRequested;

    AuditRun(String workflowType, AuditTrigger trigger) {
        this.workflowType = workflowType;
        this.trigger = trigger;
    }

    /** Starts a logical AI call: the next round, or the same round when a retry was announced. */
    public void beginCall() {
        if (retryPending) {
            retryPending = false;
            return;
        }
        round++;
        attempt = 0;
    }

    /** Announces that the next logical AI call repeats the previous one and keeps its round. */
    public void markRetry() {
        retryPending = true;
    }

    /** Starts one request to the provider within the current round. */
    public void beginAttempt() {
        attempt++;
        attemptStartedAt = Instant.now();
        attemptStartNanos = System.nanoTime();
        attemptExchangeNanos = 0;
        attemptOpen = true;
        pendingUsage = null;
        attemptPrices = null;
        interactionId = null;
        toolSequence = 0;
    }

    /** Milliseconds since {@link #beginAttempt}. */
    public long attemptElapsedMs() {
        return (System.nanoTime() - attemptStartNanos) / 1_000_000;
    }

    /** Adds the duration of one HTTP exchange with the provider to the current attempt. */
    public void addExchangeNanos(long nanos) {
        attemptExchangeNanos += nanos;
    }

    /**
     * The model time of the current attempt: the time spent in HTTP exchanges with the provider, or,
     * when no exchange was measured (the request failed before it was sent, or the client was not
     * built from {@link AiRestClientBuilders}, e.g. a test double), the milliseconds since
     * {@link #beginAttempt}.
     */
    public long attemptModelTimeMs() {
        return attemptExchangeNanos > 0 ? attemptExchangeNanos / 1_000_000 : attemptElapsedMs();
    }

    /** Ends the current attempt; the interaction stays current for the tool calls that follow. */
    public void endAttempt() {
        attemptOpen = false;
    }

    /** The sequence number of the next tool call of the current interaction (1-based). */
    public int nextToolSequence() {
        return ++toolSequence;
    }

    /** The agent loop ran out of rounds before the model finished. */
    public void markRoundLimitReached() {
        this.roundLimitReached = true;
    }

    /** Marks the run as failed; the first message wins. */
    public void fail(String message) {
        if (failureMessage == null) {
            failureMessage = message != null && !message.isBlank() ? message : "Failed";
        }
    }

    /** Called once the run row exists; from now on the sink receives the run's events. */
    public void attach(Long runId, Sink sink) {
        this.runId = runId;
        this.sink = sink;
    }

    public boolean isPersisted() {
        return runId != null;
    }

    /**
     * Whether the operator asked this run to cancel (the Workflow runs page). Polled at the round
     * boundaries of the agent loop, so it reaches the loop from the thread that made the request;
     * once seen, it stays {@code true} until the run ends.
     */
    public boolean cancelRequested() {
        if (!cancelRequested && sink != null && runId != null) {
            cancelRequested = sink.cancelRequested(this);
        }
        return cancelRequested;
    }

    /** Leaves the run: it is no longer the thread's open run, and its outcome is persisted. */
    @Override
    public void close() {
        AiAuditContext.removeRun(this);
        if (sink != null) {
            try {
                sink.runFinished(this);
            } catch (RuntimeException e) {
                log.warn("Failed to persist the end of workflow run {}: {}", runId, e.getMessage());
            }
        }
    }
}
