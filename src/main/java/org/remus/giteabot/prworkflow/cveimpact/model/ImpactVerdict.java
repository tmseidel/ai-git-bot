package org.remus.giteabot.prworkflow.cveimpact.model;

import org.remus.giteabot.security.model.EvidenceLocation;
import org.remus.giteabot.security.model.ImpactClassification;
import org.remus.giteabot.security.model.ImpactDecider;

import java.util.List;

/**
 * The stored outcome of one candidate.
 *
 * @param classification the verdict
 * @param decidedBy      {@link ImpactDecider#AI} for a verdict, {@link ImpactDecider#SYSTEM} for a
 *                       candidate that was not assessed
 * @param reasoning      the explanation (model text for AI verdicts; at most 800 characters stored)
 * @param evidence       verified locations; empty for unassessed candidates
 */
public record ImpactVerdict(ImpactClassification classification,
                            ImpactDecider decidedBy,
                            String reasoning,
                            List<EvidenceLocation> evidence) {

    public ImpactVerdict {
        evidence = evidence == null ? List.of() : List.copyOf(evidence);
    }

    /** A candidate the AI was given but could not assess (failure, budget, no verdict). */
    public static ImpactVerdict notAssessed(String reason) {
        return new ImpactVerdict(ImpactClassification.NEEDS_HUMAN, ImpactDecider.SYSTEM, reason, List.of());
    }

    /** A candidate beyond the AI limit, never given to the AI. */
    public static ImpactVerdict overLimit(String reason) {
        return new ImpactVerdict(ImpactClassification.NOT_ANALYSED, ImpactDecider.SYSTEM, reason, List.of());
    }
}
