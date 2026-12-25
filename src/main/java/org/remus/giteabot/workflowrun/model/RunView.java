package org.remus.giteabot.workflowrun.model;

import org.remus.giteabot.workflowrun.entity.WorkflowRun;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.function.ToLongFunction;

/**
 * One row of the Workflow runs list: the run, its attempts and the totals computed from them
 * ({@link #of}).
 *
 * @param rounds     distinct round numbers; a retried round counts once
 * @param modelTimeMs sum of the provider request durations
 * @param toolTimeMs sum of the tool call durations
 * @param durationMs end minus start; for a running run, the time so far; 0 while the run is queued
 * @param queuedMs   how long the run waited for a slot of its AI integration (parallel worker limit):
 *                   the time so far while it is queued; 0 if it never waited
 * @param triggerUrl the pull request or issue in the Git provider, or {@code null}
 */
public record RunView(WorkflowRun run,
                      List<AttemptView> attempts,
                      long rounds,
                      long inputTokens,
                      long outputTokens,
                      long cacheCreationInputTokens,
                      long cacheReadInputTokens,
                      long modelTimeMs,
                      long toolCalls,
                      long failedToolCalls,
                      long toolTimeMs,
                      long durationMs,
                      long queuedMs,
                      boolean outputTruncated,
                      String triggerUrl) {

    /** The run with its attempts (in round and attempt order) and the totals summed from them. */
    public static RunView of(WorkflowRun run, List<AttemptView> attempts, String triggerUrl, Instant now) {
        boolean queued = run.getState() == RunStatus.QUEUED;
        Instant end = run.getEndedAt() != null ? run.getEndedAt() : now;
        return new RunView(run, attempts,
                attempts.stream().map(attempt -> attempt.row().roundNumber()).distinct().count(),
                sum(attempts, attempt -> attempt.row().inputTokens()),
                sum(attempts, attempt -> attempt.row().outputTokens()),
                sum(attempts, attempt -> attempt.row().cacheCreationInputTokens()),
                sum(attempts, attempt -> attempt.row().cacheReadInputTokens()),
                sum(attempts, AttemptView::modelTimeMs),
                sum(attempts, AttemptView::toolCalls),
                sum(attempts, AttemptView::failedToolCalls),
                sum(attempts, AttemptView::toolTimeMs),
                queued ? 0 : elapsedMs(run.getStartedAt(), end),
                run.getQueuedAt() == null ? 0 : elapsedMs(run.getQueuedAt(), queued ? now : run.getStartedAt()),
                attempts.stream().anyMatch(AttemptView::isTruncated),
                triggerUrl);
    }

    private static long elapsedMs(Instant from, Instant to) {
        return Math.max(0, Duration.between(from, to).toMillis());
    }

    private static long sum(List<AttemptView> attempts, ToLongFunction<AttemptView> value) {
        return attempts.stream().mapToLong(value).sum();
    }

    /** Whether an operator can still cancel the run: it is queued or running (#764). */
    public boolean cancellable() {
        return RunStatus.ACTIVE.contains(run.getState());
    }

    public boolean hasWarnings() {
        return run.isRoundLimitReached() || outputTruncated;
    }

    /**
     * The estimated output tokens per second over the run's successful attempts ({@link OutputSpeed}),
     * or {@code null} without one. Failed and running attempts are left out: they produced no output
     * tokens, so their request time would only lower the figure.
     */
    public Double outputTokensPerSecond() {
        long outputTokens = 0;
        long modelTimeMs = 0;
        for (AttemptView attempt : attempts) {
            if (attempt.row().status() == RunStatus.SUCCEEDED) {
                outputTokens += attempt.row().outputTokens();
                modelTimeMs += attempt.modelTimeMs();
            }
        }
        return OutputSpeed.tokensPerSecond(outputTokens, modelTimeMs);
    }

    /**
     * Share of the input served from the provider's prompt cache, or {@code null} without input.
     * {@code inputTokens} already includes the cached prefix, so it is the denominator.
     */
    public Double cacheHitRate() {
        return inputTokens > 0 ? (double) cacheReadInputTokens / inputTokens : null;
    }
}
