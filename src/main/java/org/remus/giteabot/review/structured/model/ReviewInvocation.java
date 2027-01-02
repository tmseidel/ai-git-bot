package org.remus.giteabot.review.structured.model;

import org.remus.giteabot.review.structured.DiffLineLocator;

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
 * @param suggestions   locates suggested changes in the pull request's diff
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
        FollowUpScope followUpScope,
        DiffLineLocator suggestions) {

    /** An invocation without a follow-up scope restriction, for a pull request without a diff. */
    public ReviewInvocation(long reviewId, Long botId, Long gitIntegrationId, String repoOwner, String repoName,
                            Long prNumber, Long prWorkflowRunId, BooleanSupplier cancelled) {
        this(reviewId, botId, gitIntegrationId, repoOwner, repoName, prNumber, prWorkflowRunId, cancelled, null,
                DiffLineLocator.of(null));
    }

    /** Whether the run was cancelled; a cancelled run applies no further mutations. */
    public boolean isCancelled() {
        return cancelled != null && cancelled.getAsBoolean();
    }
}
