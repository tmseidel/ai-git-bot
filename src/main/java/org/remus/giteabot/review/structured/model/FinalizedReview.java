package org.remus.giteabot.review.structured.model;

import java.util.List;

/**
 * Immutable read model of a finalized review: everything the renderer, the formal
 * decision and later feedback/evaluation see, and nothing the model can rewrite.
 * Findings are ordered by ordinal (their stable identity); display order is the
 * renderer's decision.
 *
 * @param followUp what a follow-up review did with the previous review's findings, {@code null}
 *                 for the first review of a pull request
 */
public record FinalizedReview(
        String reference,
        String assessmentReference,
        ReviewConclusion conclusion,
        String summary,
        String reviewedAreas,
        String limitations,
        String coverageNote,
        SeverityCounts counts,
        List<Finding> findings,
        String contentHash,
        FollowUp followUp) {

    /** A first review (no previous review to account for). */
    public FinalizedReview(String reference, String assessmentReference, ReviewConclusion conclusion,
                           String summary, String reviewedAreas, String limitations, String coverageNote,
                           SeverityCounts counts, List<Finding> findings, String contentHash) {
        this(reference, assessmentReference, conclusion, summary, reviewedAreas, limitations, coverageNote,
                counts, findings, contentHash, null);
    }

    /**
     * How a follow-up review accounted for the previous review's findings: the ones it resolved
     * (with the agent's reason); the carried-over ones are the findings with
     * {@link Finding#carriedOver()} set.
     *
     * @param previousReference the previous review, e.g. {@code O41}
     */
    public record FollowUp(String previousReference, List<Resolved> resolved) {

        public FollowUp {
            resolved = resolved == null ? List.of() : List.copyOf(resolved);
        }
    }

    /** A previous finding the follow-up found fixed at the reviewed head. */
    public record Resolved(String reference, ReviewSeverity severity, String title, String reason) {
    }

    /** Severity totals computed from the persisted findings. */
    public record SeverityCounts(int blocker, int medium, int low) {

        public static SeverityCounts of(List<Finding> findings) {
            int blocker = 0;
            int medium = 0;
            int low = 0;
            for (Finding finding : findings) {
                switch (finding.severity()) {
                    case BLOCKER -> blocker++;
                    case MEDIUM -> medium++;
                    case LOW -> low++;
                }
            }
            return new SeverityCounts(blocker, medium, low);
        }
    }

    /**
     * @param reference   the reference the finding was first published with; a re-review that carries it
     *                    over keeps it
     * @param carriedOver whether the previous review already reported the finding
     * @param suggestion  an exact change that fixes the finding, or {@code null}
     */
    public record Finding(
            String reference,
            ReviewSeverity severity,
            String category,
            String title,
            String explanation,
            String impact,
            String recommendation,
            List<Location> locations,
            boolean carriedOver,
            CodeSuggestion suggestion) {

        /** A new finding (it carries over nothing) without a suggested change. */
        public Finding(String reference, ReviewSeverity severity, String category, String title,
                       String explanation, String impact, String recommendation, List<Location> locations) {
            this(reference, severity, category, title, explanation, impact, recommendation, locations, false, null);
        }
    }

    public record Location(
            String path,
            ReviewSide side,
            Integer startLine,
            Integer endLine,
            String description) {
    }
}
