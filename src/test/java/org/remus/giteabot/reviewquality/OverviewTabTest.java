package org.remus.giteabot.reviewquality;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.review.structured.model.ReviewSeverity;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.ReviewFact;
import org.remus.giteabot.reviewquality.model.ReviewQualityViews.Kpi;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.remus.giteabot.reviewquality.ReviewQualityFixture.kpi;
import static org.remus.giteabot.reviewquality.ReviewQualityFixture.value;

/** The headline figures of the Overview tab: first review per pull request, against the comparison period. */
class OverviewTabTest {

    private final ReviewQualityFixture facts = new ReviewQualityFixture();

    @Test
    void aPullRequestCountsOnceWithItsFirstReviewInThePeriodOfThatReview() {
        ReviewFact first = facts.review("web", 1, "2026-11-02T10:00:00Z", true, "alex");
        facts.finding(first, ReviewSeverity.BLOCKER, "security", null);
        facts.finding(first, ReviewSeverity.MEDIUM, "correctness", null);
        ReviewFact second = facts.review("web", 1, "2026-11-03T10:00:00Z", true, "alex");
        facts.finding(second, ReviewSeverity.LOW, "style", null);
        ReviewFact other = facts.review("web", 2, "2026-11-04T10:00:00Z", true, "kim");
        facts.finding(other, ReviewSeverity.LOW, "testing", null);
        facts.review("web", 3, "2026-11-05T10:00:00Z", false, "kim");
        ReviewFact earlier = facts.review("api", 9, "2026-08-01T10:00:00Z", true, "alex");
        facts.finding(earlier, ReviewSeverity.BLOCKER, "security", null);
        facts.review("api", 9, "2026-11-10T10:00:00Z", true, "alex");

        List<Kpi> kpis = new OverviewTab(facts.figures()).view().kpis();
        assertThat(value(kpis, "reviewQuality.kpi.prs")).as("PR 9 started before the period").isEqualTo("2");
        assertThat(value(kpis, "reviewQuality.kpi.findings")).as("(2 + 1) / 2 on first reviews").isEqualTo("1.5");
        assertThat(value(kpis, "reviewQuality.kpi.blockers")).isEqualTo("0.50");
        assertThat(kpi(kpis, "reviewQuality.kpi.findings").delta()).as("previous period: 1 finding on 1 PR")
                .isEqualTo("reviewQuality.delta.up[0.5]");
    }
}
