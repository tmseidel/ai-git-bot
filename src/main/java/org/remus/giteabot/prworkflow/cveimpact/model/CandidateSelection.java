package org.remus.giteabot.prworkflow.cveimpact.model;

import java.util.List;

/**
 * The outcome of the candidate selection.
 *
 * @param selected  candidates the AI assesses, highest severity first
 * @param overLimit candidates beyond {@code maxAiFindings}; stored as "not analysed (limit)"
 */
public record CandidateSelection(List<CandidateMatch> selected, List<ImpactCandidate> overLimit) {

    public CandidateSelection {
        selected = selected == null ? List.of() : List.copyOf(selected);
        overLimit = overLimit == null ? List.of() : List.copyOf(overLimit);
    }

    public boolean isEmpty() {
        return selected.isEmpty() && overLimit.isEmpty();
    }
}
