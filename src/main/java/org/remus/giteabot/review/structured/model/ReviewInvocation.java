package org.remus.giteabot.review.structured.model;

import java.util.function.BooleanSupplier;

/**
 * Trusted scope of one agentic-review invocation: the draft the review tools may write, the
 * bot/repository/run the caller was dispatched for, and whether the run was cancelled.
 *
 * <p>Constructed only by the review service from the run context — never from tool arguments.
 * A tool call can therefore name neither the review it writes nor the repository it belongs to.</p>
 *
 * @param followUpScope for a follow-up review, the code changed since the previous review that new
 *                      findings below blocker must point into; {@code null} when unrestricted (a
 *                      first review, or the previously reviewed head is not available)
 */
public record ReviewInvocation(
        long reviewId,
        Long botId,
        Long gitIntegrationId,
        String repoOwner,
        String repoName,
        Long prNumber,
        Long prWorkflowRunId,
        BooleanSupplier cancelled,
        FollowUpScope followUpScope) {

    /** An invocation without a follow-up scope restriction. */
    public ReviewInvocation(long reviewId, Long botId, Long gitIntegrationId, String repoOwner, String repoName,
                            Long prNumber, Long prWorkflowRunId, BooleanSupplier cancelled) {
        this(reviewId, botId, gitIntegrationId, repoOwner, repoName, prNumber, prWorkflowRunId, cancelled, null);
    }

    /** Whether the run was cancelled; a cancelled run applies no further mutations. */
    public boolean isCancelled() {
        return cancelled != null && cancelled.getAsBoolean();
    }
}
