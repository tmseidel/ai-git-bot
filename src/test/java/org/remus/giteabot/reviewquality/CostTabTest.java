package org.remus.giteabot.reviewquality;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.learning.feedback.model.FeedbackVerdict;
import org.remus.giteabot.review.structured.model.ReviewSeverity;
import org.remus.giteabot.reviewquality.entity.ReviewQualitySettings;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.FindingFact;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.ReviewFact;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.RunUsage;
import org.remus.giteabot.reviewquality.model.ReviewQualityViews.Kpi;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.remus.giteabot.reviewquality.ReviewQualityFixture.kpi;
import static org.remus.giteabot.reviewquality.ReviewQualityFixture.value;

/** The estimated return of the Cost tab. */
class CostTabTest {

    private final ReviewQualityFixture facts = new ReviewQualityFixture();

    @Test
    void theReturnCountsAcceptedFindingsAndChargesIncorrectOnes() {
        ReviewFact first = facts.review("web", 1, "2026-11-02T10:00:00Z", true, "alex");
        facts.finding(first, ReviewSeverity.BLOCKER, "security", null);
        FindingFact useful = facts.finding(first, ReviewSeverity.LOW, "style", null);
        FindingFact wrong = facts.finding(first, ReviewSeverity.MEDIUM, "correctness", null);
        facts.verdict(first, useful, FeedbackVerdict.USEFUL);
        facts.verdict(first, wrong, FeedbackVerdict.INCORRECT);
        ReviewFact second = facts.review("web", 1, "2026-11-03T10:00:00Z", true, "alex");
        facts.finding(second, ReviewSeverity.MEDIUM, "correctness", wrong.id());
        facts.runs.add(new RunUsage(1, 1L, "acme", "web", 1L, Instant.parse("2026-11-02T10:00:00Z"), 1.0, 1_000_000, 0));

        List<Kpi> kpis = new CostTab(facts.figures(new ReviewQualitySettings())).view().kpis();
        // blocker resolved (90) + useful low (5) - incorrect medium (10) = 85 minutes
        assertThat(value(kpis, "reviewQuality.kpi.hoursSaved")).isEqualTo("1");
        assertThat(kpi(kpis, "reviewQuality.kpi.hoursSaved").detailArgs()).containsExactly(2L, 1L);
        assertThat(value(kpis, "reviewQuality.kpi.return")).isEqualTo("120.4×");
    }
}
