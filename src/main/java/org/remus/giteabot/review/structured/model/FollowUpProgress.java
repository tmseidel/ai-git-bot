package org.remus.giteabot.review.structured.model;

import java.util.List;

/**
 * Where a follow-up review's draft stands with the previous review's findings: each one is still
 * open (not yet accounted for), carried over by a finding of the draft, or resolved.
 *
 * @param previousReference the previous review, e.g. {@code O41}
 */
public record FollowUpProgress(String previousReference, List<Entry> entries) {

    public FollowUpProgress {
        entries = entries == null ? List.of() : List.copyOf(entries);
    }

    public enum Status { OPEN, CARRIED_OVER, RESOLVED }

    /**
     * @param carriedOverBy the reference of the draft's finding that carries it over, when
     *                      {@code status == CARRIED_OVER}
     */
    public record Entry(String reference, ReviewSeverity severity, String title, Status status,
                        String carriedOverBy) {
    }

    /** The previous findings not accounted for yet. */
    public List<String> open() {
        return entries.stream().filter(entry -> entry.status() == Status.OPEN).map(Entry::reference).toList();
    }
}
