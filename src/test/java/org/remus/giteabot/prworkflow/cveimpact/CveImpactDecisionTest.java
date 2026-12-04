package org.remus.giteabot.prworkflow.cveimpact;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.prworkflow.cveimpact.model.CveImpactReport;
import org.remus.giteabot.prworkflow.cveimpact.model.CveImpactRow;
import org.remus.giteabot.prworkflow.cveimpact.model.FormalDecision;
import org.remus.giteabot.prworkflow.cveimpact.model.FormalDecisionMode;
import org.remus.giteabot.repository.model.PostReviewAction;
import org.remus.giteabot.security.model.ImpactClassification;
import org.remus.giteabot.security.model.ImpactDecider;
import org.remus.giteabot.security.model.VulnerabilitySeverity;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CveImpactDecisionTest {

    private static final FormalDecisionMode ON = FormalDecisionMode.REQUEST_CHANGES_ON_AFFECTED;

    private static CveImpactRow row(String ref, ImpactClassification classification, VulnerabilitySeverity severity) {
        return new CveImpactRow(ref, classification, ImpactDecider.AI, "CVE-2026-1", List.of(), "title", severity,
                null, "lodash", "package-lock.json", "4.17.20", List.of(), "why", List.of());
    }

    private static CveImpactReport report(CveImpactRow... rows) {
        return new CveImpactReport("O1", 5L, null, Map.of(), List.of(rows), null);
    }

    @Test
    void aHighAffectedFindingRequestsChangesAndAMediumOneDoesNot() {
        FormalDecision high = CveImpactDecision.decide(report(
                row("O1-V1", ImpactClassification.AFFECTED_BY_CHANGE, VulnerabilitySeverity.HIGH),
                row("O1-V2", ImpactClassification.AFFECTED_BY_CHANGE, VulnerabilitySeverity.MEDIUM)),
                ON, VulnerabilitySeverity.HIGH, false);
        FormalDecision medium = CveImpactDecision.decide(report(
                row("O1-V2", ImpactClassification.AFFECTED_BY_CHANGE, VulnerabilitySeverity.MEDIUM)),
                ON, VulnerabilitySeverity.HIGH, false);

        assertThat(high.action()).isEqualTo(PostReviewAction.REQUEST_CHANGES);
        assertThat(high.blocking()).containsExactly("O1-V1");
        assertThat(medium.action()).isEqualTo(PostReviewAction.NONE);
    }

    @Test
    void onlyAffectedBlocksNeverNeedsHumanOrMitigatedAndTheModeNoneNeverDecides() {
        CveImpactReport report = report(
                row("O1-V1", ImpactClassification.NEEDS_HUMAN, VulnerabilitySeverity.CRITICAL),
                row("O1-V2", ImpactClassification.MITIGATED_BY_CHANGE, VulnerabilitySeverity.CRITICAL),
                row("O1-V3", ImpactClassification.NOT_ANALYSED, VulnerabilitySeverity.CRITICAL));
        assertThat(CveImpactDecision.decide(report, ON, VulnerabilitySeverity.LOW, false).action())
                .isEqualTo(PostReviewAction.NONE);
        assertThat(CveImpactDecision.decide(report(
                row("O1-V1", ImpactClassification.AFFECTED_BY_CHANGE, VulnerabilitySeverity.CRITICAL)),
                FormalDecisionMode.NONE, VulnerabilitySeverity.LOW, true).action()).isEqualTo(PostReviewAction.NONE);
    }

    @Test
    void itApprovesOnlyToLiftItsOwnPendingRequest() {
        CveImpactReport clean = report(row("O1-V1", ImpactClassification.NOT_AFFECTED, VulnerabilitySeverity.HIGH));
        assertThat(CveImpactDecision.decide(clean, ON, VulnerabilitySeverity.HIGH, true).action())
                .isEqualTo(PostReviewAction.APPROVE);
        assertThat(CveImpactDecision.decide(clean, ON, VulnerabilitySeverity.HIGH, false).action())
                .isEqualTo(PostReviewAction.NONE);
        assertThat(CveImpactDecision.decide(report(
                row("O1-V1", ImpactClassification.AFFECTED_BY_CHANGE, VulnerabilitySeverity.CRITICAL)),
                ON, VulnerabilitySeverity.HIGH, true).action()).isEqualTo(PostReviewAction.REQUEST_CHANGES);
    }

    @Test
    void theModeParameterFallsBackToNone() {
        assertThat(FormalDecisionMode.fromKey("request-changes-on-affected")).isEqualTo(ON);
        assertThat(FormalDecisionMode.fromKey("REQUEST_CHANGES_ON_AFFECTED")).isEqualTo(ON);
        assertThat(FormalDecisionMode.fromKey("approve-always")).isEqualTo(FormalDecisionMode.NONE);
        assertThat(FormalDecisionMode.fromKey(null)).isEqualTo(FormalDecisionMode.NONE);
    }
}
