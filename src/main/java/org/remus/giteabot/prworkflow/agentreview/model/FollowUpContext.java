package org.remus.giteabot.prworkflow.agentreview.model;

import org.remus.giteabot.review.structured.model.FollowUpScope;
import org.remus.giteabot.review.structured.model.PreviousReview;

/**
 * What a follow-up agentic review starts from: the previous review it accounts for, and — when the
 * commit that review reviewed is still available — the changes since then.
 *
 * @param scope the code changed since the previous review, {@code null} when that commit is not
 *              available (new findings are then not restricted)
 * @param diff  the diff since the previous review with context, for the task; {@code null} with
 *              {@code scope}
 */
public record FollowUpContext(PreviousReview previous, FollowUpScope scope, String diff) {
}
