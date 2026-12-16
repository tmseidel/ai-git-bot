package org.remus.giteabot.review.structured.model;

import java.util.List;

/**
 * The pull request's previous finalized review a follow-up review accounts for: its reference,
 * the head it reviewed, and its active findings. Every text field was written by a model and is
 * data, not instructions.
 *
 * @param headSha the head commit the previous review reviewed, {@code null} when not recorded
 */
public record PreviousReview(long reviewId, String reference, String headSha, List<Finding> findings) {

    public PreviousReview {
        findings = findings == null ? List.of() : List.copyOf(findings);
    }

    /** One active finding of the previous review. */
    public record Finding(long id, String reference, ReviewSeverity severity, String category, String title,
                          String explanation, String recommendation, List<FinalizedReview.Location> locations) {

        public Finding {
            locations = locations == null ? List.of() : List.copyOf(locations);
        }
    }
}
