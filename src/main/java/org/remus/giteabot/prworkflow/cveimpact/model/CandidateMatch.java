package org.remus.giteabot.prworkflow.cveimpact.model;

import java.util.List;

/**
 * A candidate with the changed diff lines that name its package.
 *
 * @param candidate        the finding
 * @param referencingLines changed import lines and manifest lines that name the package, as
 *                         {@code +path:line: text} / {@code -path:line: text} (capped; hints only)
 */
public record CandidateMatch(ImpactCandidate candidate, List<String> referencingLines) {

    public CandidateMatch {
        referencingLines = referencingLines == null ? List.of() : List.copyOf(referencingLines);
    }
}
