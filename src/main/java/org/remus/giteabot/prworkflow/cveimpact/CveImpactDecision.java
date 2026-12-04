package org.remus.giteabot.prworkflow.cveimpact;

import org.remus.giteabot.prworkflow.cveimpact.model.CveImpactReport;
import org.remus.giteabot.prworkflow.cveimpact.model.CveImpactRow;
import org.remus.giteabot.prworkflow.cveimpact.model.FormalDecision;
import org.remus.giteabot.prworkflow.cveimpact.model.FormalDecisionMode;
import org.remus.giteabot.repository.model.PostReviewAction;
import org.remus.giteabot.security.model.ImpactClassification;
import org.remus.giteabot.security.model.VulnerabilitySeverity;

import java.util.List;

/**
 * The formal decision of a cve-impact run (R4), from the stored verdicts only — never from model
 * output. Only {@code AFFECTED_BY_CHANGE} blocks; {@code NEEDS_HUMAN} and the rest never do. The
 * workflow approves only to lift its own pending change request, never otherwise.
 */
final class CveImpactDecision {

    private CveImpactDecision() {
    }

    /**
     * @param pendingRequest whether the latest review action the workflow posted on this pull request
     *                       was {@code REQUEST_CHANGES}
     */
    static FormalDecision decide(CveImpactReport report, FormalDecisionMode mode, VulnerabilitySeverity minSeverity,
                                 boolean pendingRequest) {
        if (mode != FormalDecisionMode.REQUEST_CHANGES_ON_AFFECTED) {
            return FormalDecision.none(minSeverity);
        }
        List<String> blocking = report.rows().stream()
                .filter(row -> row.classification() == ImpactClassification.AFFECTED_BY_CHANGE)
                .filter(row -> severityOf(row).isAtLeast(minSeverity))
                .map(CveImpactRow::reference).toList();
        if (!blocking.isEmpty()) {
            return new FormalDecision(PostReviewAction.REQUEST_CHANGES, blocking, minSeverity);
        }
        return pendingRequest ? new FormalDecision(PostReviewAction.APPROVE, List.of(), minSeverity)
                : FormalDecision.none(minSeverity);
    }

    private static VulnerabilitySeverity severityOf(CveImpactRow row) {
        return row.severity() == null ? VulnerabilitySeverity.UNKNOWN : row.severity();
    }
}
